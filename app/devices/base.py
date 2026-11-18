"""Device interfaces. Every light/vacuum backend (mock, Govee, Roborock) implements these."""
from __future__ import annotations

from typing import Literal, Optional, Protocol

VACUUM_ACTIONS = ("start", "pause", "dock", "find")

# Values accepted by the API. They match the python-roborock Q7 enum values.
Suction = Literal["quiet", "balanced", "turbo", "max", "max_plus"]
Water = Literal["low", "medium", "high"]
CleanMode = Literal["vacuum", "vac_and_mop", "mop"]


class Light(Protocol):
    id: str
    name: str

    async def state(self) -> dict:
        """-> {id, name, online, on, brightness (0-100), color {r,g,b}}"""

    async def set(
        self,
        on: Optional[bool] = None,
        brightness: Optional[int] = None,
        color: Optional[dict] = None,
    ) -> None: ...


class Vacuum(Protocol):
    name: str

    async def state(self) -> dict:
        """-> {name, online, status, charging, battery (0-100), error, settings {suction, water, mode}}
        status is one of: docked, cleaning, paused, returning, idle, unavailable;
        charging is True while the battery is actively charging on the dock."""

    async def command(self, action: str) -> None: ...

    async def rooms(self) -> list[dict]:
        """-> [{id, name}] from the vacuum's current map."""

    async def clean_rooms(self, room_ids: list[int]) -> None: ...

    async def set_settings(
        self,
        suction: Optional[str] = None,
        water: Optional[str] = None,
        mode: Optional[str] = None,
    ) -> None: ...

    async def map_png(self) -> Optional[bytes]:
        """Rendered map image, or None if there isn't one."""

    async def layout(self) -> Optional[dict]:
        """Tidy tile layout of the rooms, for the app to draw:
        {width, height, rooms [{id, name, x0, y0, x1, y1}], robot {x, y} | None, dock {x, y} | None,
         no_go [[[x, y] * 4]]}. Coordinates are map-grid cells, y pointing down."""
