"""Home dashboard backend. Run: python run.py   (or: uvicorn app.main:app --host 0.0.0.0 --port 8000)"""
from __future__ import annotations

import asyncio
import json
import logging
import os
from contextlib import asynccontextmanager
from datetime import datetime
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, HTTPException
from fastapi.responses import Response
from pydantic import BaseModel, Field, model_validator

from app.devices.base import VACUUM_ACTIONS, CleanMode, Suction, Water
from app.devices.govee import GoveeLanHub, GoveeLight
from app.devices.mock import MockLight, MockVacuum
from app.devices.roborock import RoborockVacuum
from app.groups import GroupStore, group_id
from app.presets import PresetStore, _slug
from app.routines import RoutineStore, due_stamp
from app.scenes import SceneStore

ROOT = Path(__file__).resolve().parent.parent
CONFIG_PATH = Path(os.environ.get("HOME_CONFIG", ROOT / "config.json"))
PRESETS_PATH = Path(os.environ.get("HOME_PRESETS", ROOT / "data" / "presets.json"))
# Lights added from the app. Kept apart from config.json so a redeploy never loses them.
LIGHTS_PATH = Path(os.environ.get("HOME_LIGHTS", ROOT / "data" / "lights.json"))
GROUPS_PATH = Path(os.environ.get("HOME_GROUPS", ROOT / "data" / "groups.json"))
SCENES_PATH = Path(os.environ.get("HOME_SCENES", ROOT / "data" / "scenes.json"))
ROUTINES_PATH = Path(os.environ.get("HOME_ROUTINES", ROOT / "data" / "routines.json"))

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


class SceneAction(BaseModel):
    """One step of a scene: set a light (or "all"), run a vacuum action, or run a saved clean preset."""

    light: Optional[str] = None
    on: Optional[bool] = None
    brightness: Optional[int] = Field(default=None, ge=1, le=100)
    color: Optional[Color] = None
    kelvin: Optional[int] = Field(default=None, ge=2000, le=9000)
    vacuum: Optional[str] = None
    preset: Optional[str] = None

    @model_validator(mode="after")
    def _one_target(self):
        if sum(x is not None for x in (self.light, self.vacuum, self.preset)) != 1:
            raise ValueError("Each step must set a light, a vacuum action or a clean preset")
        return self


class SceneIn(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    icon: str = Field(default="", max_length=8)
    actions: list[SceneAction] = Field(min_length=1, max_length=60)


class RoutineIn(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    time: str = Field(pattern=r"^([01]\d|2[0-3]):[0-5]\d$")  # 24 h, the Pi's local time
    days: list[int] = Field(min_length=1, max_length=7)  # Monday = 0 ... Sunday = 6
    scene: str = Field(min_length=1, max_length=80)
    enabled: bool = True
    end: Optional[str] = Field(default=None, pattern=r"^([01]\d|2[0-3]):[0-5]\d$")  # optional: turn it off then

    @model_validator(mode="after")
    def _days_ok(self):
        if any(d < 0 or d > 6 for d in self.days):
            raise ValueError("Days are 0 (Monday) to 6 (Sunday)")
        if self.end == self.time:
            raise ValueError("The end time must be different from the start time")
        self.days = sorted(set(self.days))
        return self


class Home:
    def __init__(self, config: dict):
        self.config = config
        self.hub = GoveeLanHub()
        self.lights: dict = {}
        self.vacuum = None
        self.scene_store = SceneStore(SCENES_PATH, config.get("scenes", []))
        self.routines = RoutineStore(ROUTINES_PATH)
        self._routine_task: Optional[asyncio.Task] = None
        self._mop_task: Optional[asyncio.Task] = None  # the kitchen mop that follows a vacuum pass
        self.mop_poll_seconds = 20.0
        self.presets = PresetStore(PRESETS_PATH)
        self.added_lights = PresetStore(LIGHTS_PATH)
        self.groups = GroupStore(GROUPS_PATH)
        self._vac_state: Optional[dict] = None
        self._vac_task: Optional[asyncio.Task] = None

    @property
    def scenes(self) -> list:
        return self.scene_store.all()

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
        self._routine_task = asyncio.create_task(self._routine_loop())

    async def _routine_loop(self) -> None:
        """Every few seconds, run any routine whose time has come."""
        while True:
            try:
                now = datetime.now()
                for r in self.routines.all():
                    stamp = due_stamp(r, now)
                    if stamp:
                        # Mark it first, so a slow scene can't be started a second time.
                        self.routines.mark_run(r["id"], stamp)
                        asyncio.create_task(self._run_routine(r))
                    stamp = due_stamp(r, now, end=True)
                    if stamp:
                        self.routines.mark_run(r["id"], stamp, "last_end")
                        asyncio.create_task(self._end_routine(r))
            except Exception:
                log.exception("Routine check failed")
            await asyncio.sleep(15)

    async def _run_routine(self, routine: dict) -> None:
        scene = next((s for s in self.scenes if s["id"] == routine["scene"]), None)
        if scene is None:
            log.warning("Routine %r skipped: scene %r no longer exists", routine["name"], routine["scene"])
            return
        log.info("Running routine %r (scene %r)", routine["name"], scene["name"])
        try:
            await self.run_scene(scene)
        except Exception as e:  # one device failing shouldn't be fatal; it's logged for later
            log.warning("Routine %r: %s", routine["name"], getattr(e, "detail", e))

    async def _end_routine(self, routine: dict) -> None:
        """The end of a routine: turn off the lights its scene turned on, and send the vacuum home
        if the scene started it."""
        scene = next((s for s in self.scenes if s["id"] == routine["scene"]), None)
        if scene is None:
            log.warning("Routine %r end skipped: scene %r no longer exists", routine["name"], routine["scene"])
            return
        undo = [{"light": a["light"], "on": False} for a in scene["actions"] if a.get("light") and a.get("on") is not False]
        if any(a.get("preset") or a.get("vacuum") == "start" for a in scene["actions"]):
            undo.append({"vacuum": "dock"})
        if not undo:
            return
        log.info("Ending routine %r (undoing scene %r)", routine["name"], scene["name"])
        try:
            await self.run_scene({"actions": undo})
        except Exception as e:
            log.warning("Routine %r end: %s", routine["name"], getattr(e, "detail", e))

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
        for task in (self._vac_task, self._routine_task, self._mop_task):
            if task is not None:
                task.cancel()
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

    def cancel_pending_mop(self) -> bool:
        task, self._mop_task = self._mop_task, None
        if task is not None and not task.done():
            task.cancel()
            return True
        return False

    async def run_cleaning(self, rooms: Optional[list[int]], mop: bool) -> dict:
        """Vacuum the rooms (None = every room), or "vacuum and mop" them.

        Mopping only ever happens in the kitchen. When a mop run includes other rooms they are
        vacuumed first, and the kitchen is vacuumed and mopped after the robot is back on its dock
        (it can only hold one mode per run). Returns {"vacuuming": [...], "mopping": [...], "later": bool}.
        """
        known = {r["id"]: r["name"] for r in await self.vacuum.rooms()}
        ids = list(known) if rooms is None else rooms
        unknown = [i for i in ids if i not in known]
        if unknown:
            raise RuntimeError(f"Unknown room id(s): {unknown}")
        kitchen = next((i for i, n in known.items() if "kitchen" in n.lower()), None)
        wet = [i for i in ids if mop and i == kitchen]
        dry = [i for i in ids if i not in wet]
        self.cancel_pending_mop()  # a new run replaces the old plan
        if dry:
            await self.clean(CleanRequest(rooms=dry, mode="vacuum"))
            if wet:
                self._mop_task = asyncio.create_task(self._mop_when_done(wet))
        else:
            await self.clean(CleanRequest(rooms=wet, mode="vac_and_mop"))
        return {"vacuuming": [known[i] for i in dry], "mopping": [known[i] for i in wet], "later": bool(dry and wet)}

    async def _mop_when_done(self, rooms: list[int]) -> None:
        """Wait for the vacuum pass to start and finish (robot back on the dock), then mop."""
        try:
            loop = asyncio.get_running_loop()
            t0 = loop.time()
            started = False
            while loop.time() - t0 < 3 * 3600:
                await asyncio.sleep(self.mop_poll_seconds)
                status = (await self.vacuum.state()).get("status")
                if status in ("cleaning", "returning", "paused"):
                    started = True
                elif status == "docked" and started:
                    await self.clean(CleanRequest(rooms=rooms, mode="vac_and_mop"))
                    return
                elif not started and loop.time() - t0 > 300:
                    log.warning("Mop run cancelled: the vacuum pass never started")
                    return
        except asyncio.CancelledError:
            raise
        except Exception:
            log.exception("Kitchen mop after the vacuum pass failed")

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


class RunIn(BaseModel):
    rooms: Optional[list[int]] = Field(default=None, max_length=32)  # omitted = every room
    mop: bool = False


@app.post("/api/vacuum/run")
async def vacuum_run(body: RunIn):
    """Vacuum rooms (or mop: kitchen only, see Home.run_cleaning). Used by the command-line client."""
    if body.rooms is not None and not body.rooms:
        raise HTTPException(422, "Pick at least one room")
    plan = await _vacuum(home.run_cleaning(body.rooms, body.mop))
    return {**plan, "state": await home.vacuum.state()}


@app.post("/api/vacuum/{action}")
async def vacuum_command(action: str):
    if action not in VACUUM_ACTIONS:
        raise HTTPException(400, f"Action must be one of {VACUUM_ACTIONS}")
    if action in ("dock", "pause"):
        home.cancel_pending_mop()  # don't start a mop after the user stopped the robot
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


# --- scenes -------------------------------------------------------------------------------------


def _scene_from(body: SceneIn) -> dict:
    """Turn the request into a stored scene, rejecting lights, vacuum actions or presets that don't exist."""
    name = body.name.strip()
    if not name:
        raise HTTPException(422, "Give the scene a name")
    for a in body.actions:
        if a.light is not None and a.light != "all" and a.light not in home.lights:
            raise HTTPException(422, f"Unknown light {a.light!r}")
        if a.vacuum is not None and a.vacuum not in VACUUM_ACTIONS:
            raise HTTPException(422, f"Unknown vacuum action {a.vacuum!r}")
        if a.preset is not None and home.presets.get(a.preset) is None:
            raise HTTPException(422, f"Unknown clean preset {a.preset!r}")
    return {"name": name, "icon": body.icon.strip(), "actions": [a.model_dump(exclude_none=True) for a in body.actions]}


@app.get("/api/scenes")
async def list_scenes():
    """Every scene with its steps (the dashboard's /api/state only carries names and icons)."""
    return home.scenes


@app.get("/api/scenes/capture")
async def capture_scene():
    """The lights exactly as they are right now, as scene steps: the start of "save this look"."""
    states = await asyncio.gather(*(l.state() for l in home.lights.values()))
    actions = []
    for s in states:
        if not s.get("online", True):
            continue  # its state isn't known
        step = {"light": s["id"], "on": s["on"]}
        if s["on"]:
            step["brightness"] = s["brightness"]
            if s.get("kelvin"):
                step["kelvin"] = s["kelvin"]
            else:
                step["color"] = s["color"]
        actions.append(step)
    return actions


@app.post("/api/scenes", status_code=201)
async def create_scene(body: SceneIn):
    return home.scene_store.add(_scene_from(body))


@app.put("/api/scenes/{scene_id}")
async def update_scene(scene_id: str, body: SceneIn):
    scene = home.scene_store.replace(scene_id, _scene_from(body))
    if scene is None:
        raise HTTPException(404, "Unknown scene")
    return scene


@app.delete("/api/scenes/{scene_id}", status_code=204)
async def delete_scene(scene_id: str):
    users = [r["name"] for r in home.routines.all() if r.get("scene") == scene_id]
    if users:
        raise HTTPException(409, f"Used by the routine {users[0]!r}; delete or change that first")
    if not home.scene_store.delete(scene_id):
        raise HTTPException(404, "Unknown scene")


@app.post("/api/scenes/{scene_id}")
async def run_scene(scene_id: str):
    scene = next((s for s in home.scenes if s["id"] == scene_id), None)
    if not scene:
        raise HTTPException(404, "Unknown scene")
    await home.run_scene(scene)
    return {"ok": True}


# --- routines -----------------------------------------------------------------------------------


def _routine_from(body: RoutineIn) -> dict:
    name = body.name.strip()
    if not name:
        raise HTTPException(422, "Give the routine a name")
    if not any(s["id"] == body.scene for s in home.scenes):
        raise HTTPException(422, "That scene doesn't exist")
    routine = {"name": name, "enabled": body.enabled, "time": body.time, "days": body.days, "scene": body.scene}
    if body.end:
        routine["end"] = body.end
    return routine


@app.get("/api/routines")
async def list_routines():
    return home.routines.all()


@app.post("/api/routines", status_code=201)
async def create_routine(body: RoutineIn):
    return home.routines.add(_routine_from(body))


@app.put("/api/routines/{routine_id}")
async def update_routine(routine_id: str, body: RoutineIn):
    routine = home.routines.replace(routine_id, _routine_from(body))
    if routine is None:
        raise HTTPException(404, "Unknown routine")
    return routine


@app.delete("/api/routines/{routine_id}", status_code=204)
async def delete_routine(routine_id: str):
    if not home.routines.delete(routine_id):
        raise HTTPException(404, "Unknown routine")


# --- health -------------------------------------------------------------------------------------


@app.get("/api/health")
async def health():
    return {"ok": True, "lights": len(home.lights), "scenes": len(home.scenes)}
