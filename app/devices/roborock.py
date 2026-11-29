"""Roborock Q7 (B01 protocol) adapter built on `python-roborock`.

The Q7 L5 is cloud-only (MQTT via Roborock's servers), so this needs internet. Login is a
one-time step: run `python -m app.roborock_login` and enter the code Roborock emails you.
That saves a token to secrets/roborock.json, which this adapter reuses.
"""
from __future__ import annotations

import asyncio
import json
import logging
import time
from pathlib import Path
from typing import Optional

from roborock.data import UserData
from roborock.data.b01_q7.b01_q7_code_mappings import CleanTypeMapping, SCWindMapping, WaterLevelMapping
from roborock.devices.cache import InMemoryCache
from roborock.devices.device_manager import UserParams, create_device_manager
from roborock.roborock_message import RoborockB01Props

from app.maplayout import build_tiles, tiles_from_boxes

log = logging.getLogger(__name__)

MAP_TTL_SECONDS = 20  # the map is a heavier request, so reuse it briefly

# The app polls every few seconds, and the library only allows a few account lookups
# (5 an hour, 40 a day), so a failed connection must not be retried on every poll.
RETRY_DELAYS = (30, 120, 600, 900)  # seconds to wait after each failed connect in a row
MAX_FAILURES = 3  # failed requests in a row before the connection is rebuilt
MIN_REBUILD_SECONDS = 300  # and never rebuild a connection younger than this

# WorkStatusMapping member name -> the status the dashboard understands
_STATUS_MAP = {
    "SWEEP_MOPING": "cleaning",
    "SWEEP_MOPING_2": "cleaning",
    "MOPING": "cleaning",
    "MOP_CLEANING": "cleaning",
    "PAUSED": "paused",
    "DOCKING": "returning",
    "CHARGING": "docked",
    "MOP_AIRDRYING": "docked",
    "SLEEPING": "idle",
    "WAITING_FOR_ORDERS": "idle",
    "WORKING_SLEEP": "idle",
    "UPDATING": "idle",
}


def load_login(token_file: Path) -> tuple[str, UserData]:
    data = json.loads(token_file.read_text(encoding="utf-8"))
    return data["email"], UserData.from_dict(data["user_data"])


def _build_layout(content, room_names: dict[str, str]) -> Optional[dict]:
    """Aligned room tiles + robot, dock and no-go zones, from the fetched map (see maplayout.py)."""
    map_data = getattr(content, "map_data", None)
    if map_data is None:
        return None
    lib_names = map_data.additional_parameters.get("room_names") or {}

    def name_of(rid: int) -> str:
        return room_names.get(str(rid)) or lib_names.get(rid) or f"Room {rid}"

    width = height = 0
    tiles: dict[int, tuple[int, int, int, int]] = {}
    try:
        # Tight room shapes need the per-cell room assignment, which the library computes
        # privately while rendering. It's an internal helper, so fall back if it ever changes.
        from roborock.map import b01_map_parser as parser

        parsed = parser._parse_scmap_payload(content.raw_api_response)
        width, height, grid = parser._extract_grid(parsed)
        assignment = parser._assign_room_pixels(parsed, grid, size_x=width, size_y=height)
        cells: dict[int, set[tuple[int, int]]] = {}
        for index, rid in enumerate(assignment):
            if rid:
                cells.setdefault(rid, set()).add((index % width, height - 1 - index // width))
        tiles = build_tiles(cells)
    except Exception:
        log.debug("cell-based room tiles unavailable, using the library's room boxes", exc_info=True)

    if not tiles and map_data.rooms:
        boxes = {
            rid: (int(r.x0), int(r.y0), int(r.x1) + 1, int(r.y1) + 1) for rid, r in map_data.rooms.items()
        }
        tiles = tiles_from_boxes(boxes)
    if not tiles:
        return None
    width = width or max(t[2] for t in tiles.values()) + 10
    height = height or max(t[3] for t in tiles.values()) + 10

    def point(p) -> Optional[dict]:
        return None if p is None else {"x": round(float(p.x), 2), "y": round(float(p.y), 2)}

    no_go = [
        [[round(a.x0, 2), round(a.y0, 2)], [round(a.x1, 2), round(a.y1, 2)],
         [round(a.x2, 2), round(a.y2, 2)], [round(a.x3, 2), round(a.y3, 2)]]
        for a in (getattr(map_data, "no_go_areas", None) or [])
    ]
    return {
        "width": width,
        "height": height,
        "rooms": [
            {"id": rid, "name": name_of(rid), "x0": x0, "y0": y0, "x1": x1, "y1": y1}
            for rid, (x0, y0, x1, y1) in sorted(tiles.items())
        ],
        "robot": point(getattr(map_data, "vacuum_position", None)),
        "dock": point(getattr(map_data, "charger", None)),
        "no_go": no_go,
    }


def _value(member) -> Optional[str]:
    """The API string for a library enum member (e.g. SCWindMapping.SILENCE -> 'quiet')."""
    return None if member is None else str(member.value)


class RoborockVacuum:
    def __init__(
        self,
        name: str,
        token_file: Path,
        device_name: Optional[str] = None,
        room_names: Optional[dict[str, str]] = None,
    ):
        self.name = name
        self._token_file = token_file
        self._device_name = device_name
        self._room_names = {str(k): v for k, v in (room_names or {}).items()}
        self._manager = None
        self._q7 = None
        # Kept across reconnects, so only the first successful connect looks up the account.
        self._cache = InMemoryCache()
        self._connected_at = 0.0
        self._failures = 0  # failed requests in a row
        self._connect_failures = 0  # failed connects in a row
        self._retry_at = 0.0
        self._connect_error = ""
        self._lock = asyncio.Lock()
        self._map_lock = asyncio.Lock()
        self._map_png: Optional[bytes] = None
        self._layout: Optional[dict] = None
        self._rooms: list[dict] = []
        self._map_at = 0.0

    async def _connect(self):
        """Connect once; reuse afterwards. Raises RuntimeError with a readable message."""
        async with self._lock:
            if self._q7 is not None:
                return self._q7
            if not self._token_file.exists():
                raise RuntimeError("Not logged in to Roborock. Run: python -m app.roborock_login")
            if time.monotonic() < self._retry_at:
                raise RuntimeError(self._connect_error)
            email, user_data = load_login(self._token_file)
            try:
                manager = await create_device_manager(
                    UserParams(username=email, user_data=user_data), cache=self._cache
                )
                devices = await manager.get_devices()
            except Exception as e:  # network/auth problems
                raise self._connect_failed(f"Roborock connection failed: {e}") from e
            for dev in devices:
                if dev.b01_q7_properties is None:
                    continue
                if self._device_name and getattr(dev, "name", None) != self._device_name:
                    continue
                self._manager, self._q7 = manager, dev.b01_q7_properties
                self._connected_at = time.monotonic()
                self._connect_failures = self._failures = 0
                return self._q7
            await manager.close()
            self._cache = InMemoryCache()  # look the account up again next time
            raise self._connect_failed("No Roborock Q7 device found on this account")

    def _connect_failed(self, message: str) -> RuntimeError:
        """Remember the failure and hold off the next attempt, longer each time."""
        delay = RETRY_DELAYS[min(self._connect_failures, len(RETRY_DELAYS) - 1)]
        self._connect_failures += 1
        self._retry_at = time.monotonic() + delay
        self._connect_error = message
        log.warning("%s (next attempt in %ss)", message, delay)
        return RuntimeError(message)

    async def _request_failed(self, error: BaseException) -> None:
        """One slow reply is normal. Rebuild only after several failures in a row."""
        self._failures += 1
        if self._failures <= MAX_FAILURES:
            log.warning("Roborock request failed (%s in a row): %r", self._failures, error)
        if self._failures >= MAX_FAILURES and time.monotonic() - self._connected_at >= MIN_REBUILD_SECONDS:
            log.warning("rebuilding the Roborock connection")
            self._failures = 0
            await self._reset()

    async def _reset(self) -> None:
        """Drop the connection so the next call reconnects (e.g. after a network blip)."""
        manager, self._manager, self._q7 = self._manager, None, None
        if manager is not None:
            try:
                await manager.close()
            except Exception:
                log.debug("error closing Roborock manager", exc_info=True)

    async def state(self) -> dict:
        base = {
            "name": self.name,
            "online": False,
            "status": "unavailable",
            "charging": False,
            "battery": 0,
            "settings": {},
        }
        try:
            q7 = await self._connect()
        except Exception as e:  # already logged, and retried later
            return {**base, "error": str(e) or type(e).__name__}
        try:
            props = await asyncio.wait_for(
                q7.query_values(
                    [
                        RoborockB01Props.STATUS,
                        RoborockB01Props.QUANTITY,
                        RoborockB01Props.WIND,
                        RoborockB01Props.WATER,
                        RoborockB01Props.MODE,
                    ]
                ),
                timeout=10,
            )
        except Exception as e:
            await self._request_failed(e)
            return {**base, "error": str(e) or type(e).__name__}
        self._failures = 0
        status = getattr(props.status, "name", None) if props else None
        settings = {
            "suction": _value(props.wind) if props else None,
            "water": _value(props.water) if props else None,
            "mode": _value(props.mode) if props else None,
        }
        return {
            "name": self.name,
            "online": True,
            "status": _STATUS_MAP.get(status, "idle"),
            # "docked" covers both charging and sitting full on the dock; this tells them apart.
            "charging": status == "CHARGING",
            "battery": int(props.quantity) if props and props.quantity is not None else 0,
            "error": None,
            "settings": {k: v for k, v in settings.items() if v is not None},
        }

    async def command(self, action: str) -> None:
        async def run(q7):
            method = {
                "start": q7.start_clean,
                "pause": q7.pause_clean,
                "dock": q7.return_to_dock,
                "find": q7.find_me,
            }.get(action)
            if method is None:
                raise RuntimeError(f"Unsupported action: {action}")
            await asyncio.wait_for(method(), timeout=10)

        await self._call(run)

    async def clean_rooms(self, room_ids: list[int]) -> None:
        if not room_ids:
            raise RuntimeError("Pick at least one room")
        known = {r["id"] for r in await self.rooms()}
        unknown = [i for i in room_ids if i not in known]
        if unknown:
            raise RuntimeError(f"Unknown room id(s): {unknown}")
        await self._call(lambda q7: asyncio.wait_for(q7.clean_segments(list(room_ids)), timeout=10))

    async def set_settings(
        self,
        suction: Optional[str] = None,
        water: Optional[str] = None,
        mode: Optional[str] = None,
    ) -> None:
        async def run(q7):
            # from_value raises ValueError for anything the model doesn't know
            if suction is not None:
                await asyncio.wait_for(q7.set_fan_speed(SCWindMapping.from_value(suction)), timeout=10)
            if water is not None:
                await asyncio.wait_for(q7.set_water_level(WaterLevelMapping.from_value(water)), timeout=10)
            if mode is not None:
                await asyncio.wait_for(q7.set_mode(CleanTypeMapping.from_value(mode)), timeout=10)

        await self._call(run)

    async def rooms(self) -> list[dict]:
        await self._refresh_map()
        return list(self._rooms)

    async def map_png(self) -> Optional[bytes]:
        await self._refresh_map()
        return self._map_png

    async def layout(self) -> Optional[dict]:
        await self._refresh_map()
        return self._layout

    async def _refresh_map(self) -> None:
        async with self._map_lock:
            if self._map_png is not None and time.monotonic() - self._map_at < MAP_TTL_SECONDS:
                return

            async def fetch(q7):
                await asyncio.wait_for(q7.map.refresh(), timeout=15)
                await asyncio.wait_for(q7.map_content.refresh(), timeout=30)

            await self._call(fetch)
            content = self._q7.map_content if self._q7 else None
            map_data = getattr(content, "map_data", None)
            self._map_png = getattr(content, "image_content", None)
            self._layout = _build_layout(content, self._room_names)
            names = (map_data.additional_parameters.get("room_names") or {}) if map_data else {}
            found = sorted((map_data.rooms or {}).keys()) if map_data else sorted(names)
            self._rooms = [
                {"id": rid, "name": self._room_names.get(str(rid)) or names.get(rid) or f"Room {rid}"}
                for rid in found
            ]
            self._map_at = time.monotonic()

    async def _call(self, fn) -> None:
        """Run fn(q7). Failures become RuntimeError with a readable message; repeated network-ish
        failures also drop the connection so a later call reconnects."""
        q7 = await self._connect()
        try:
            await fn(q7)
        except RuntimeError:
            raise
        except ValueError as e:  # bad value from the caller, the connection is fine
            raise RuntimeError(str(e)) from e
        except Exception as e:
            await self._request_failed(e)
            raise RuntimeError(f"Roborock request failed: {e}") from e

    async def close(self) -> None:
        await self._reset()
