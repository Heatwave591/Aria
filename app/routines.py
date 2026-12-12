"""Routines: run a scene at a set time on chosen days, kept in data/routines.json.

A routine looks like {"id", "name", "enabled", "time": "07:30", "days": [0..6] (Monday = 0), "scene": scene_id}.
Times are the Pi's local time. The bridge checks every few seconds; "last_run" is saved so a restart
doesn't run the same routine twice.
"""
from __future__ import annotations

from datetime import datetime, timedelta
from pathlib import Path
from typing import Optional

from app.presets import PresetStore

# If the bridge was down at the exact minute (a reboot, a redeploy), still run a routine that is
# at most this late. Past that it is skipped rather than surprising anyone.
GRACE_MINUTES = 3


class RoutineStore(PresetStore):
    def __init__(self, path: Path):
        super().__init__(path)

    def replace(self, routine_id: str, routine: dict) -> Optional[dict]:
        for i, r in enumerate(self._items):
            if r["id"] == routine_id:
                # Keep last_run unless the time or days changed, which makes it a fresh schedule.
                keep = {}
                if r.get("time") == routine.get("time") and r.get("days") == routine.get("days"):
                    keep = {"last_run": r["last_run"]} if "last_run" in r else {}
                self._items[i] = {**routine, **keep, "id": routine_id}
                self._save()
                return dict(self._items[i])
        return None

    def mark_run(self, routine_id: str, stamp: str) -> None:
        for r in self._items:
            if r["id"] == routine_id:
                r["last_run"] = stamp
                self._save()
                return


def due_stamp(routine: dict, now: datetime, grace_minutes: int = GRACE_MINUTES) -> Optional[str]:
    """The "YYYY-MM-DD HH:MM" of the run that is due now, or None if the routine shouldn't run."""
    if not routine.get("enabled", True):
        return None
    try:
        hour, minute = (int(p) for p in routine["time"].split(":"))
    except (KeyError, ValueError):
        return None
    for back in (0, 1):  # today's slot, and yesterday's in case it was just before midnight
        slot = (now - timedelta(days=back)).replace(hour=hour, minute=minute, second=0, microsecond=0)
        late = (now - slot).total_seconds()
        if 0 <= late < grace_minutes * 60 and slot.weekday() in routine.get("days", []):
            stamp = slot.strftime("%Y-%m-%d %H:%M")
            return None if routine.get("last_run") == stamp else stamp
    return None
