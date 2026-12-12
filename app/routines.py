"""Routines: run a scene at a set time on chosen days, kept in data/routines.json.

A routine looks like {"id", "name", "enabled", "time": "07:30", "days": [0..6] (Monday = 0), "scene": scene_id}
and may have an "end": "23:00" (the Pi turns off what the scene turned on). An end earlier than the start
means the next day, so 22:00 to 06:00 runs overnight, and the days are the days it starts.
Times are the Pi's local time. The bridge checks every few seconds; "last_run" and "last_end" are saved so a
restart doesn't run the same thing twice.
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
                # Keep last_run unless the time or days changed, which makes it a fresh schedule
                # (and last_end likewise unless the end time changed too).
                keep = {}
                same_start = r.get("time") == routine.get("time") and r.get("days") == routine.get("days")
                if same_start and "last_run" in r:
                    keep["last_run"] = r["last_run"]
                if same_start and r.get("end") == routine.get("end") and "last_end" in r:
                    keep["last_end"] = r["last_end"]
                self._items[i] = {**routine, **keep, "id": routine_id}
                self._save()
                return dict(self._items[i])
        return None

    def mark_run(self, routine_id: str, stamp: str, key: str = "last_run") -> None:
        for r in self._items:
            if r["id"] == routine_id:
                r[key] = stamp
                self._save()
                return


def due_stamp(
    routine: dict, now: datetime, grace_minutes: int = GRACE_MINUTES, end: bool = False
) -> Optional[str]:
    """The "YYYY-MM-DD HH:MM" of the start (or, with end=True, the end) that is due now, or None."""
    if not routine.get("enabled", True):
        return None
    try:
        hour, minute = (int(p) for p in routine["time"].split(":"))
        end_hour, end_minute = (int(p) for p in routine["end"].split(":")) if end else (hour, minute)
    except (KeyError, ValueError, AttributeError):
        return None  # a routine with no end time simply never ends
    # An end at or before the start is on the next day.
    overnight = end and (end_hour, end_minute) <= (hour, minute)
    for back in (0, 1):  # today's slot, and yesterday's in case it was just before midnight
        slot = (now - timedelta(days=back)).replace(hour=end_hour, minute=end_minute, second=0, microsecond=0)
        late = (now - slot).total_seconds()
        start_day = slot - timedelta(days=1) if overnight else slot
        if 0 <= late < grace_minutes * 60 and start_day.weekday() in routine.get("days", []):
            stamp = slot.strftime("%Y-%m-%d %H:%M")
            return None if routine.get("last_end" if end else "last_run") == stamp else stamp
    return None
