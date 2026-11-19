"""Saved cleaning presets (rooms + modes), stored in a small JSON file so they survive restarts."""
from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Optional


def _slug(name: str) -> str:
    return re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-") or "preset"


class PresetStore:
    def __init__(self, path: Path):
        self.path = path
        self._items: list[dict] = []
        if path.exists():
            try:
                data = json.loads(path.read_text(encoding="utf-8-sig"))
                self._items = [p for p in data if isinstance(p, dict) and "id" in p]
            except (ValueError, OSError):
                self._items = []  # a corrupt file shouldn't stop the bridge starting

    def all(self) -> list[dict]:
        return [dict(p) for p in self._items]

    def get(self, preset_id: str) -> Optional[dict]:
        return next((dict(p) for p in self._items if p["id"] == preset_id), None)

    def add(self, preset: dict) -> dict:
        base = _slug(preset["name"])
        ids = {p["id"] for p in self._items}
        pid, n = base, 2
        while pid in ids:
            pid, n = f"{base}-{n}", n + 1
        item = {**preset, "id": pid}
        self._items.append(item)
        self._save()
        return dict(item)

    def delete(self, preset_id: str) -> bool:
        before = len(self._items)
        self._items = [p for p in self._items if p["id"] != preset_id]
        if len(self._items) == before:
            return False
        self._save()
        return True

    def _save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps(self._items, indent=2), encoding="utf-8")
        tmp.replace(self.path)  # atomic, so a crash can't leave a half-written file
