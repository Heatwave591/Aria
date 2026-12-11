"""Home dashboard backend. Run: python run.py   (or: uvicorn app.main:app --host 0.0.0.0 --port 8000)"""
from __future__ import annotations

import asyncio
import json
import logging
import os
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, HTTPException
from fastapi.responses import Response
from pydantic import BaseModel, Field

from app.devices.base import VACUUM_ACTIONS, CleanMode, Suction, Water
from app.devices.govee import GoveeLanHub, GoveeLight
from app.devices.mock import MockLight, MockVacuum
from app.devices.roborock import RoborockVacuum
from app.groups import GroupStore, group_id
from app.presets import PresetStore, _slug

ROOT = Path(__file__).resolve().parent.parent
CONFIG_PATH = Path(os.environ.get("HOME_CONFIG", ROOT / "config.json"))
PRESETS_PATH = Path(os.environ.get("HOME_PRESETS", ROOT / "data" / "presets.json"))
# Lights added from the app. Kept apart from config.json so a redeploy never loses them.
LIGHTS_PATH = Path(os.environ.get("HOME_LIGHTS", ROOT / "data" / "lights.json"))
GROUPS_PATH = Path(os.environ.get("HOME_GROUPS", ROOT / "data" / "groups.json"))

log = logging.getLogger("uvicorn.error")
_VACUUM_UNAVAILABLE = {"online": False, "status": "unavailable", "charging": False, "battery": 0, "settings": {}}


class Color(BaseModel):
    r: int = Field(ge=0, le=255)
    g: int = Field(ge=0, le=255)
    b: int = Field(ge=0, le=255)


class LightUpdate(BaseModel):
    on: Optional[bool] = None
    brightness: Optional[int] = Field(default=None, ge=1, le=100)
    color: Optional[Color] = None
    kelvin: Optional[int] = Field(default=None, ge=2000, le=9000)  # white mode; ignored if color is given


class VacuumSettings(BaseModel):
    suction: Optional[Suction] = None
    water: Optional[Water] = None
    mode: Optional[CleanMode] = None


class CleanRequest(VacuumSettings):
    """Clean these rooms; any settings given are applied first."""

    rooms: list[int] = Field(min_length=1, max_length=32)


class PresetIn(CleanRequest):
    name: str = Field(min_length=1, max_length=40)


class LightIn(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    device: str = Field(min_length=1, max_length=64)  # the id the scan reports
    ip: str = Field(min_length=7, max_length=15)
    group: str = Field(default="", max_length=40)


class GroupIn(BaseModel):
    group: str = Field(default="", max_length=40)  # empty = no group


class IdentifyIn(BaseModel):
    ip: str = Field(min_length=7, max_length=15)


class Home:
    def __init__(self, config: dict):
        self.config = config
        self.hub = GoveeLanHub()
        self.lights: dict = {}
        self.vacuum = None
        self.scenes: list = config.get("scenes", [])
        self.presets = PresetStore(PRESETS_PATH)
        self.added_lights = PresetStore(LIGHTS_PATH)
        self.groups = GroupStore(GROUPS_PATH)
        self._vac_state: Optional[dict] = None
        self._vac_task: Optional[asyncio.Task] = None

    def group_of(self, light_id: str) -> str:
        """The group a light is in: the one set from the app, else the one in config.json, else none."""
        saved = self.groups.get(light_id)
        if saved is not None:
            return saved
        cfg = next((c for c in self.config.get("lights", []) if c.get("id") == light_id), {})
        return cfg.get("group", "")

    def lights_in_group(self, gid: str) -> list:
        return [l for lid, l in self.lights.items() if group_id(self.group_of(lid)) == gid]

    async def _make_light(self, cfg: dict):
        kind = cfg.get("type", "mock")
        if kind == "mock":
            return MockLight(cfg["id"], cfg["name"])
        if kind == "govee":
            await self.hub.start()
            return GoveeLight(cfg["id"], cfg["name"], cfg["ip"], self.hub, cfg.get("device"))
        raise ValueError(f"Unknown light type: {kind!r}")

    async def start(self) -> None:
        for cfg in self.config.get("lights", []):
            self.lights[cfg["id"]] = await self._make_light(cfg)
        for cfg in self.added_lights.all():
            if cfg["id"] in self.lights:
                continue  # an id in config.json wins
            try:
                self.lights[cfg["id"]] = await self._make_light(cfg)
            except (KeyError, ValueError):
                continue  # a bad entry shouldn't stop the bridge starting
        vcfg = self.config.get("vacuum", {"type": "mock"})
        name = vcfg.get("name", "Vacuum")
        if vcfg["type"] == "mock":
            self.vacuum = MockVacuum(name)
        elif vcfg["type"] == "roborock":
            token = ROOT / vcfg.get("token_file", "secrets/roborock.json")
            self.vacuum = RoborockVacuum(name, token, vcfg.get("device_name"), vcfg.get("room_names"))
        else:
            raise ValueError(f"Unknown vacuum type: {vcfg['type']!r}")

    async def _refresh_vacuum(self) -> None:
        try:
            self._vac_state = await self.vacuum.state()
        except Exception as e:  # state() reports its own problems, this is just a safety net
            log.warning("Vacuum status refresh failed: %r", e)
            self._vac_state = {**_VACUUM_UNAVAILABLE, "name": self.vacuum.name, "error": str(e) or type(e).__name__}

    async def vacuum_state(self) -> dict:
        """The vacuum's last known status, straight away.

        The vacuum is reached through Roborock's cloud and can take ~10 s to answer (or time out when
        it's offline or flat). Waiting for that on every refresh froze the lights too, so the status is
        refreshed in the background and callers get the most recent one. Only the very first call waits
        (briefly) so the app doesn't start with an empty vacuum card.
        """
        if self._vac_task is None or self._vac_task.done():
            self._vac_task = asyncio.create_task(self._refresh_vacuum())
        if self._vac_state is None:
            try:
                await asyncio.wait_for(asyncio.shield(self._vac_task), 4)
            except asyncio.TimeoutError:
                pass
        return self._vac_state or {
            **_VACUUM_UNAVAILABLE,
            "name": self.vacuum.name,
            "error": "Still connecting to the vacuum",
        }

    async def stop(self) -> None:
        if self._vac_task is not None:
            self._vac_task.cancel()
        self.hub.stop()
        close = getattr(self.vacuum, "close", None)
        if close:
            await close()

    async def clean(self, req: CleanRequest | dict) -> None:
        """Apply any settings, then start cleaning the rooms."""
        r = req if isinstance(req, CleanRequest) else CleanRequest(**req)
        if r.suction or r.water or r.mode:
            await self.vacuum.set_settings(r.suction, r.water, r.mode)
        await self.vacuum.clean_rooms(r.rooms)

    async def run_scene(self, scene: dict) -> None:
        jobs = []
        for act in scene["actions"]:
            if "light" in act:
                targets = self.lights.values() if act["light"] == "all" else [self.lights[act["light"]]]
                for light in targets:
                    jobs.append(
                        light.set(act.get("on"), act.get("brightness"), act.get("color"), act.get("kelvin"))
                    )
            if "vacuum" in act:
                jobs.append(self.vacuum.command(act["vacuum"]))
            if "preset" in act:
                preset = self.presets.get(act["preset"])
                if preset is None:
                    raise HTTPException(404, f"Scene uses unknown preset {act['preset']!r}")
                jobs.append(self.clean(preset))
        # One failing device shouldn't stop the rest of the scene.
        results = await asyncio.gather(*jobs, return_exceptions=True)
        errors = [str(r) for r in results if isinstance(r, Exception)]
        if errors:
            raise HTTPException(502, "; ".join(errors))


home: Home


@asynccontextmanager
async def lifespan(_: FastAPI):
    global home
    home = Home(json.loads(CONFIG_PATH.read_text(encoding="utf-8-sig")))
    await home.start()
    yield
    await home.stop()


app = FastAPI(title="Aria", lifespan=lifespan)


async def _vacuum(call):
    """Run a vacuum call; device problems (offline, not logged in, bad room) become a readable 503."""
    try:
        return await call
    except RuntimeError as e:
        raise HTTPException(503, str(e))


@app.get("/api/state")
async def get_state():
    lights = await asyncio.gather(*(l.state() for l in home.lights.values()))
    return {
        "lights": [{**l, "group": home.group_of(l["id"])} for l in lights],
        "vacuum": await home.vacuum_state(),
        "scenes": [{k: s[k] for k in ("id", "name", "icon") if k in s} for s in home.scenes],
        "presets": home.presets.all(),
    }


# --- adding and removing lights, and groups (before the generic /api/lights/{light_id} below) ------


@app.get("/api/lights/discover")
async def discover_lights():
    """Govee lights on the network that aren't in the dashboard yet."""
    found = await home.hub.discover()
    known = {getattr(l, "device", None) for l in home.lights.values()}
    return [
        {"device": d["device"], "ip": ip, "model": d.get("sku", "?")}
        for ip, d in sorted(found.items())
        if d.get("device") and d["device"] not in known
    ]


@app.post("/api/lights/identify", status_code=204)
async def identify_light(body: IdentifyIn):
    """Flash the bulb at this address, so you can tell which one it is before naming it."""
    await home.hub.blink(body.ip)


@app.post("/api/lights", status_code=201)
async def add_light(body: LightIn):
    name = body.name.strip()
    if not name:
        raise HTTPException(422, "Give the light a name")
    if any(getattr(l, "device", None) == body.device for l in home.lights.values()):
        raise HTTPException(409, "That light is already added")
    if _slug(name) in home.lights:
        raise HTTPException(409, "A light with that name already exists")
    cfg = home.added_lights.add({"name": name, "type": "govee", "ip": body.ip, "device": body.device})
    light = await home._make_light(cfg)
    home.lights[cfg["id"]] = light
    if body.group.strip():
        home.groups.set(cfg["id"], body.group)
    return {**await light.state(), "group": home.group_of(cfg["id"])}


@app.delete("/api/lights/{light_id}", status_code=204)
async def remove_light(light_id: str):
    """Remove a light that was added from the app (the ones in config.json stay)."""
    if not home.added_lights.delete(light_id):
        raise HTTPException(404, "Not a light added from the app")
    home.lights.pop(light_id, None)
    home.groups.forget(light_id)


@app.post("/api/lights/{light_id}/group", status_code=204)
async def set_light_group(light_id: str, body: GroupIn):
    """Move a light to a group (a new name makes a new group; empty takes it out of its group)."""
    if light_id not in home.lights:
        raise HTTPException(404, "Unknown light")
    home.groups.set(light_id, body.group)


@app.post("/api/lights-all")
async def update_all_lights(body: LightUpdate):
    """Set every light at once (the "All" tab)."""
    color = body.color.model_dump() if body.color else None
    await asyncio.gather(
        *(l.set(body.on, body.brightness, color, body.kelvin) for l in home.lights.values()),
        return_exceptions=True,
    )


@app.post("/api/groups/{gid}")
async def update_group(gid: str, body: LightUpdate):
    """Set every light in a group at once. gid is the group name in lower case with dashes."""
    lights = home.lights_in_group(gid)
    if not lights:
        raise HTTPException(404, "Unknown group")
    color = body.color.model_dump() if body.color else None
    # One light being offline shouldn't stop the others.
    await asyncio.gather(
        *(l.set(body.on, body.brightness, color, body.kelvin) for l in lights), return_exceptions=True
    )


@app.post("/api/lights/{light_id}")
async def update_light(light_id: str, body: LightUpdate):
    light = home.lights.get(light_id)
    if not light:
        raise HTTPException(404, "Unknown light")
    await light.set(
        body.on, body.brightness, body.color.model_dump() if body.color else None, body.kelvin
    )
    return await light.state()


# --- vacuum: rooms, modes, map (declared before the generic /api/vacuum/{action}) ---------------


@app.get("/api/vacuum/rooms")
async def vacuum_rooms():
    return await _vacuum(home.vacuum.rooms())


@app.get("/api/vacuum/layout")
async def vacuum_layout():
    layout = await _vacuum(home.vacuum.layout())
    if not layout:
        raise HTTPException(404, "No map available")
    return layout


@app.get("/api/vacuum/map.png")
async def vacuum_map():
    png = await _vacuum(home.vacuum.map_png())
    if not png:
        raise HTTPException(404, "No map available")
    return Response(content=png, media_type="image/png", headers={"Cache-Control": "no-store"})


@app.post("/api/vacuum/settings")
async def vacuum_settings(body: VacuumSettings):
    await _vacuum(home.vacuum.set_settings(body.suction, body.water, body.mode))
    return await home.vacuum.state()


@app.post("/api/vacuum/clean")
async def vacuum_clean(body: CleanRequest):
    await _vacuum(home.clean(body))
    return await home.vacuum.state()


@app.post("/api/vacuum/{action}")
async def vacuum_command(action: str):
    if action not in VACUUM_ACTIONS:
        raise HTTPException(400, f"Action must be one of {VACUUM_ACTIONS}")
    await _vacuum(home.vacuum.command(action))
    return await home.vacuum.state()


# --- presets ------------------------------------------------------------------------------------


@app.get("/api/presets")
async def list_presets():
    return home.presets.all()


@app.post("/api/presets", status_code=201)
async def create_preset(body: PresetIn):
    return home.presets.add(body.model_dump(exclude_none=True))


@app.delete("/api/presets/{preset_id}")
async def delete_preset(preset_id: str):
    if not home.presets.delete(preset_id):
        raise HTTPException(404, "Unknown preset")
    return {"ok": True}


@app.post("/api/presets/{preset_id}/run")
async def run_preset(preset_id: str):
    preset = home.presets.get(preset_id)
    if preset is None:
        raise HTTPException(404, "Unknown preset")
    await _vacuum(home.clean(preset))
    return await home.vacuum.state()


# --- scenes / health ----------------------------------------------------------------------------


@app.post("/api/scenes/{scene_id}")
async def run_scene(scene_id: str):
    scene = next((s for s in home.scenes if s["id"] == scene_id), None)
    if not scene:
        raise HTTPException(404, "Unknown scene")
    await home.run_scene(scene)
    return {"ok": True}


@app.get("/api/health")
async def health():
    return {"ok": True, "lights": len(home.lights), "scenes": len(home.scenes)}
