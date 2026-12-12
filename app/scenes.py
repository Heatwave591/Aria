"""Scenes you can create, edit and delete from the app, kept in data/scenes.json.

The scenes in config.json are only the starting set: the first time the bridge runs it copies them
into the file, and from then on the file is the one that counts (so every scene can be edited).
"""
from __future__ import annotations

from pathlib import Path
from typing import Optional

from app.presets import PresetStore


class SceneStore(PresetStore):
    def __init__(self, path: Path, defaults: list[dict]):
        existed = path.exists()
        super().__init__(path)
        if not existed:
            self._items = [dict(s) for s in defaults if isinstance(s, dict) and "id" in s]
            if self._items:
                self._save()

    def replace(self, scene_id: str, scene: dict) -> Optional[dict]:
        for i, s in enumerate(self._items):
            if s["id"] == scene_id:
                self._items[i] = {**scene, "id": scene_id}
                self._save()
                return dict(self._items[i])
        return None
