"""Fake devices so the dashboard works before any real hardware is connected."""
from __future__ import annotations

import io
import time
from typing import Optional


class MockLight:
    def __init__(self, id: str, name: str):
        self.id = id
        self.name = name
        self._on = False
        self._brightness = 80
        self._color = {"r": 255, "g": 244, "b": 229}
        self._kelvin = 0

    async def state(self) -> dict:
        return {
            "id": self.id,
            "name": self.name,
            "online": True,
            "on": self._on,
            "brightness": self._brightness,
            "color": self._color,
            "kelvin": self._kelvin,
        }

    async def set(
        self,
        on: Optional[bool] = None,
        brightness: Optional[int] = None,
        color: Optional[dict] = None,
        kelvin: Optional[int] = None,
    ) -> None:
        if on is not None:
            self._on = on
        if brightness is not None:
            self._brightness = max(1, min(100, brightness))
        if color is not None:
            self._color = {k: max(0, min(255, int(color[k]))) for k in "rgb"}
            self._kelvin = 0
        elif kelvin is not None:
            self._kelvin = max(2000, min(9000, int(kelvin)))


class MockVacuum:
    """Tiny time-based simulation: drains while cleaning, charges while docked."""

    DRAIN_PER_SEC = 0.5
    CHARGE_PER_SEC = 0.8
    RETURN_SECONDS = 6
    ROOMS = [
        {"id": 10, "name": "Living room"},
        {"id": 11, "name": "Bedroom"},
        {"id": 12, "name": "Hallway"},
        {"id": 13, "name": "Kitchen"},
        {"id": 14, "name": "Bathroom"},
    ]

    def __init__(self, name: str = "Roborock"):
        self.name = name
        self._status = "docked"
        self._battery = 72.0
        self._t = time.monotonic()
        self._return_left = 0.0
        self._settings = {"suction": "balanced", "water": "medium", "mode": "vac_and_mop"}
        self.last_clean_rooms: list[int] = []  # lets tests see what was requested

    def _tick(self) -> None:
        now = time.monotonic()
        dt, self._t = now - self._t, now
        if self._status == "cleaning":
            self._battery = max(0.0, self._battery - dt * self.DRAIN_PER_SEC)
            if self._battery <= 0:
                self._status, self._return_left = "returning", self.RETURN_SECONDS
        elif self._status == "returning":
            self._return_left -= dt
            if self._return_left <= 0:
                self._status = "docked"
        elif self._status == "docked":
            self._battery = min(100.0, self._battery + dt * self.CHARGE_PER_SEC)

    async def state(self) -> dict:
        self._tick()
        return {
            "name": self.name,
            "online": True,
            "status": self._status,
            "charging": self._status == "docked" and self._battery < 100,
            "battery": int(self._battery),
            "error": None,
            "settings": dict(self._settings),
        }

    async def command(self, action: str) -> None:
        self._tick()
        if action == "start":
            self._status = "cleaning"
        elif action == "pause" and self._status == "cleaning":
            self._status = "paused"
        elif action == "dock" and self._status in ("cleaning", "paused", "idle"):
            self._status, self._return_left = "returning", self.RETURN_SECONDS
        # "find" has no state change; a real vacuum would play a sound

    async def rooms(self) -> list[dict]:
        return [dict(r) for r in self.ROOMS]

    async def clean_rooms(self, room_ids: list[int]) -> None:
        self._tick()
        valid = {r["id"] for r in self.ROOMS}
        unknown = [i for i in room_ids if i not in valid]
        if unknown:
            raise RuntimeError(f"Unknown room id(s): {unknown}")
        self.last_clean_rooms = list(room_ids)
        self._status = "cleaning"

    async def set_settings(
        self,
        suction: Optional[str] = None,
        water: Optional[str] = None,
        mode: Optional[str] = None,
    ) -> None:
        for key, val in (("suction", suction), ("water", water), ("mode", mode)):
            if val is not None:
                self._settings[key] = val

    async def layout(self) -> Optional[dict]:
        boxes = {10: (5, 5, 60, 42), 11: (5, 42, 60, 75), 12: (60, 5, 83, 75), 13: (83, 5, 115, 38), 14: (83, 38, 115, 75)}
        names = {r["id"]: r["name"] for r in self.ROOMS}
        return {
            "width": 120,
            "height": 80,
            "rooms": [
                {"id": rid, "name": names[rid], "x0": x0, "y0": y0, "x1": x1, "y1": y1}
                for rid, (x0, y0, x1, y1) in boxes.items()
            ],
            "robot": {"x": 71, "y": 60},
            "dock": {"x": 71, "y": 71},
            "no_go": [[[12, 55], [12, 70], [26, 70], [26, 55]]],
        }

    async def map_png(self) -> Optional[bytes]:
        try:
            from PIL import Image, ImageDraw
        except ImportError:
            return None
        img = Image.new("RGB", (480, 320), (14, 17, 22))
        d = ImageDraw.Draw(img)
        boxes = [(20, 20, 240, 170), (20, 180, 240, 300), (250, 20, 330, 300), (340, 20, 460, 150), (340, 160, 460, 300)]
        colors = [(60, 180, 160), (90, 150, 220), (170, 200, 240), (240, 170, 70), (80, 190, 120)]
        for (box, color, room) in zip(boxes, colors, self.ROOMS):
            d.rectangle(box, fill=color)
            d.text((box[0] + 8, box[1] + 8), room["name"], fill=(10, 10, 10))
        buf = io.BytesIO()
        img.save(buf, "PNG")
        return buf.getvalue()
