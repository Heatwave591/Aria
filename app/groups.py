"""Which group each light is in (Living room, Bar, ...), kept in a small JSON file so it survives restarts.

A light's group is looked up here first, then in its config.json entry ("group"), else it has none.
"""
from __future__ import annotations

import json
import re
from pathlib import Path


def group_id(name: str) -> str:
    """The URL-safe form of a group name, used to address a group."""
    return re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")


class GroupStore:
    def __init__(self, path: Path):
        self.path = path
        self._by_light: dict[str, str] = {}
        if path.exists():
            try:
                data = json.loads(path.read_text(encoding="utf-8-sig"))
                self._by_light = {k: v for k, v in data.items() if isinstance(v, str)}
            except (ValueError, OSError, AttributeError):
                self._by_light = {}  # a corrupt file shouldn't stop the bridge starting

    def get(self, light_id: str):
        return self._by_light.get(light_id)

    def set(self, light_id: str, group: str) -> None:
        """An empty group name means "no group" (it overrides a group set in config.json)."""
        self._by_light[light_id] = group.strip()
        self._save()

    def forget(self, light_id: str) -> None:
        if self._by_light.pop(light_id, None) is not None:
            self._save()

    def _save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps(self._by_light, indent=2), encoding="utf-8")
        tmp.replace(self.path)  # atomic, so a crash can't leave a half-written file
