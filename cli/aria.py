#!/usr/bin/env python3
"""aria - control the home from any computer on the same Wi-Fi (or Tailscale).

    aria lights on|off [living|bar|1..7]       aria lights --1 40   (light 1 to 40%)
    aria lights mode [name]                    aria vac full|living|dining|bedroom|kitchen|hallway
    aria vac dock                              aria mop full|kitchen|...   (mops the kitchen only)
    aria map

Only needs Python 3.8+; nothing to install. Leading dashes on the first word are optional
(`aria -lights on` works too). Set ARIA_URL to point at the bridge yourself.
"""
from __future__ import annotations

import json
import os
import re
import sys
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor

# Where the bridge might be, in order: the home network by name, by address, then Tailscale's
# short name. ARIA_URL (e.g. http://100.x.y.z:8000) goes first if set.
PORT = 8000
CANDIDATES = [f"http://aria.local:{PORT}", f"http://192.168.1.44:{PORT}", f"http://aria:{PORT}"]

# The numbers used by `aria lights --N <brightness>` and shown on `aria map`.
LIGHT_NUMBERS = {
    1: "uplight",
    2: "lamp",
    3: "floor",
    4: "bar-1",
    5: "bar-2",
    6: "bar-3",
    7: "bar-4",
}

# `aria vac <word>`: the word -> a piece of the room's name on the vacuum's map.
ROOM_WORDS = {
    "living": "living",
    "dining": "dining",
    "bedroom": "bedroom",
    "kitchen": "kitchen",
    "hallway": "hallway",
}

WHITES = {2700: "warm white", 4000: "neutral white", 6500: "cool white"}


class AriaError(Exception):
    pass


# --- talking to the bridge ---------------------------------------------------------------------


def _probe(base: str) -> bool:
    try:
        with urllib.request.urlopen(base + "/api/health", timeout=2.5) as r:
            return r.status == 200
    except Exception:
        return False


def find_bridge() -> str:
    urls = ([os.environ["ARIA_URL"].rstrip("/")] if os.environ.get("ARIA_URL") else []) + CANDIDATES
    with ThreadPoolExecutor(len(urls)) as pool:
        alive = list(pool.map(_probe, urls))
    for url, ok in zip(urls, alive):
        if ok:
            return url
    raise AriaError(
        "Can't reach the home. Are you on the home Wi-Fi (or Tailscale)?\n"
        "Tried: " + ", ".join(urls) + "\nIf it has a different address, set ARIA_URL=http://<address>:8000"
    )


class Bridge:
    def __init__(self) -> None:
        self.base = find_bridge()

    def call(self, method: str, path: str, body: dict | None = None, timeout: float = 60):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(
            self.base + path, data=data, method=method, headers={"Content-Type": "application/json"}
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                raw = r.read()
        except urllib.error.HTTPError as e:
            detail = ""
            try:
                detail = json.loads(e.read()).get("detail", "")
            except Exception:
                pass
            raise AriaError(f"{detail or e.reason} (error {e.code})")
        except Exception as e:
            raise AriaError(f"Lost contact with the home: {e}")
        return json.loads(raw) if raw else None

    def get(self, path: str, timeout: float = 60):
        return self.call("GET", path, timeout=timeout)

    def post(self, path: str, body: dict | None = None, timeout: float = 60):
        return self.call("POST", path, body if body is not None else {}, timeout)


def slug(name: str) -> str:
    return re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")


# --- lights ------------------------------------------------------------------------------------


def _resolve_light_targets(words: list[str], lights: list[dict]):
    """-> ("all", None) | list of ("group", name) / ("light", id) for the words given."""
    if not words:
        return [("all", None)]
    groups = sorted({l["group"] for l in lights if l.get("group")})
    out = []
    for w in words:
        wl = w.lower()
        if wl in ("all", "everything"):
            return [("all", None)]
        if wl.isdigit() and int(wl) in LIGHT_NUMBERS:
            out.append(("light", LIGHT_NUMBERS[int(wl)]))
            continue
        match = [g for g in groups if g.lower().startswith(wl) or wl in g.lower().split()]
        if match:
            out.append(("group", match[0]))
            continue
        ids = [l["id"] for l in lights if wl in (l["id"], l["name"].lower())]
        if ids:
            out.append(("light", ids[0]))
            continue
        names = ", ".join(groups + [str(n) for n in LIGHT_NUMBERS])
        raise AriaError(f"Don't know '{w}'. Try: {names}")
    return out


def cmd_lights_power(b: Bridge, on: bool, words: list[str]) -> None:
    lights = b.get("/api/state")["lights"]
    targets = _resolve_light_targets(words, lights)
    names = []
    for kind, val in targets:
        if kind == "all":
            b.post("/api/lights-all", {"on": on})
            names.append("all lights")
        elif kind == "group":
            b.post(f"/api/groups/{slug(val)}", {"on": on})
            names.append(val)
        else:
            b.post(f"/api/lights/{val}", {"on": on})
            names.append(next((l["name"] for l in lights if l["id"] == val), val))
    print(f"{', '.join(names)}: {'on' if on else 'off'}")


def cmd_lights_brightness(b: Bridge, pairs: list[tuple[int, int]]) -> None:
    for num, level in pairs:
        light_id = LIGHT_NUMBERS[num]
        if level <= 0:
            b.post(f"/api/lights/{light_id}", {"on": False})
            print(f"light {num} ({light_id}): off")
        else:
            b.post(f"/api/lights/{light_id}", {"on": True, "brightness": min(level, 100)})
            print(f"light {num} ({light_id}): {min(level, 100)}%")


def describe_scene(scene: dict, light_names: dict[str, str]) -> str:
    """One line saying what a scene does."""
    steps = scene.get("actions", [])
    parts = []
    lit = [s for s in steps if s.get("light") and s.get("on") is not False]
    off = [s for s in steps if s.get("light") and s.get("on") is False]
    if lit:
        who = (
            "All lights"
            if any(s["light"] == "all" for s in lit)
            else ", ".join(light_names.get(s["light"], s["light"]) for s in lit[:3])
            + (f" +{len(lit) - 3} more" if len(lit) > 3 else "")
        )
        levels = sorted({s["brightness"] for s in lit if s.get("brightness")})
        look = ""
        first = lit[0]
        if first.get("kelvin"):
            look = WHITES.get(first["kelvin"], f"{first['kelvin']}K")
        elif first.get("color"):
            look = "coloured"
        bits = [who]
        if levels:
            bits.append(f"{levels[0]}%" if len(levels) == 1 else f"{levels[0]}-{levels[-1]}%")
        if look:
            bits.append(look)
        parts.append(bits[0] + (": " + ", ".join(bits[1:]) if len(bits) > 1 else ""))
    if off:
        parts.append("turns off " + ("all lights" if any(s["light"] == "all" for s in off) else f"{len(off)} light(s)"))
    for s in steps:
        if s.get("vacuum"):
            parts.append(f"vacuum: {s['vacuum']}")
        if s.get("preset"):
            parts.append("runs a clean preset")
    return "; ".join(parts) or "does nothing"


def cmd_lights_mode(b: Bridge, words: list[str]) -> None:
    scenes = b.get("/api/scenes")
    if not scenes:
        raise AriaError("There are no modes yet. Make one in the app (+ New scene).")
    state = b.get("/api/state")
    names = {l["id"]: l["name"] for l in state["lights"]}
    lines = [(s, describe_scene(s, names)) for s in scenes]

    choice = None
    if words:
        q = " ".join(words).lower()
        exact = [s for s, _ in lines if q in (s["id"], s["name"].lower())]
        part = [s for s, _ in lines if q in s["id"] or q in s["name"].lower()]
        found = exact or part
        if not found:
            raise AriaError(f"No mode called '{' '.join(words)}'. Run `aria lights mode` to see them.")
        if len(found) > 1:
            raise AriaError("That matches several modes: " + ", ".join(s["name"] for s in found))
        choice = found[0]
    else:
        width = max(len(s["name"]) for s, _ in lines)
        print("Pick a mode:\n")
        for i, (s, desc) in enumerate(lines, 1):
            print(f"  {i}. {s['name']:<{width}}  {desc}")
        if not sys.stdin.isatty():
            return
        print()
        try:
            raw = input("Number (or Enter to cancel): ").strip()
        except (EOFError, KeyboardInterrupt):
            print()
            return
        if not raw:
            return
        if not raw.isdigit() or not 1 <= int(raw) <= len(lines):
            raise AriaError("That isn't one of the numbers.")
        choice = lines[int(raw) - 1][0]
    b.post(f"/api/scenes/{choice['id']}")
    print(f"Mode: {choice['name']}")


# --- vacuum ------------------------------------------------------------------------------------


def _room_ids(b: Bridge, words: list[str]):
    """-> None for "full" (every room), else a list of room ids."""
    if any(w.lower() == "full" for w in words):
        return None
    rooms = b.get("/api/vacuum/rooms")
    ids = []
    for w in words:
        key = ROOM_WORDS.get(w.lower())
        if key is None:
            raise AriaError(f"Don't know '{w}'. Try: full, {', '.join(ROOM_WORDS)}")
        found = [r["id"] for r in rooms if key in r["name"].lower()]
        if not found:
            raise AriaError(f"The vacuum's map has no room called '{w}'.")
        ids.append(found[0])
    return ids


def cmd_vac(b: Bridge, words: list[str], mop: bool) -> None:
    verb = "mop" if mop else "vac"
    if not words:
        raise AriaError(f"Say where: aria {verb} full | " + " | ".join(ROOM_WORDS) + ("" if mop else " | dock"))
    if words[0].lower() == "dock" and not mop:
        b.post("/api/vacuum/dock")
        print("Vacuum: heading back to the dock")
        return
    rooms = _room_ids(b, words)
    result = b.post("/api/vacuum/run", {"rooms": rooms, "mop": mop})
    dry, wet = result["vacuuming"], result["mopping"]
    if dry:
        print("Vacuuming: " + ", ".join(dry))
    if wet:
        print("Vacuuming and mopping: " + ", ".join(wet) + (" (after the vacuuming, once it is back on the dock)" if result["later"] else ""))
    if mop and not wet:
        print("Note: mopping is only done in the kitchen, so those rooms were vacuumed only.")


# --- map ---------------------------------------------------------------------------------------

# A small sketch of the home (not to scale). The numbers are the lights. The living and dining
# rooms are one open space; the thin strip down from it is the hallway.
MAP = r"""
  +-----------------------------------+
  |1                     |            |
  |                                   |
  |        LIVING            DINING   |
  |                                   |
  |          3          2|            |
  +----------------------+    +--  ---+
  |                      |   4|KITCHEN|
  |                      |   5|       |
  |       BEDROOM        |   6|       |
  |                      |   7|       |
  |                           +-------+
  |                      |    |
  +----------------------+----+

  1 Uplight   2 Lamp   3 Floor   4-7 Bar 1-4, down the hallway (4 at the top)
"""


def cmd_map() -> None:
    print(MAP)


# --- command line ------------------------------------------------------------------------------

HELP = """aria - control the home

  aria lights on|off [living|bar|1-7]     turn lights on or off (no place = all lights)
  aria lights mode [name]                 pick a mode, e.g. golden hour
  aria lights --1 40 [--3 10 ...]         set light 1 (and others) to a brightness, 0 = off
  aria vac full|living|dining|bedroom|kitchen|hallway   vacuum (name more than one if you like)
  aria vac dock                           send the vacuum home
  aria mop full|kitchen|...               vacuum, and mop the kitchen (mops nowhere else)
  aria map                                a sketch of the home, with the lights numbered

Lights: 1 Uplight, 2 Lamp, 3 Floor, 4-7 Bar 1-4.
Not on the home Wi-Fi? Install Tailscale, or set ARIA_URL=http://<address>:8000"""


def parse_levels(args: list[str]) -> list[tuple[int, int]]:
    pairs = []
    i = 0
    while i < len(args):
        m = re.fullmatch(r"-{1,2}(\d+)", args[i])
        if not m or i + 1 >= len(args) or not re.fullmatch(r"\d+", args[i + 1]):
            raise AriaError("Use it like: aria lights --1 40   (light 1 to 40%)")
        num = int(m.group(1))
        if num not in LIGHT_NUMBERS:
            raise AriaError(f"There is no light {num}. Lights are 1 to {max(LIGHT_NUMBERS)}.")
        pairs.append((num, int(args[i + 1])))
        i += 2
    return pairs


def main(argv: list[str]) -> int:
    if not argv or argv[0].lower().lstrip("-") in ("help", "h", "?"):
        print(HELP)
        return 0
    cmd = argv[0].lower().lstrip("-")
    args = argv[1:]
    if cmd not in ("lights", "light", "vac", "mop", "map"):
        print(f"Don't know '{argv[0]}'.\n\n{HELP}")
        return 2
    if cmd == "map":
        cmd_map()  # a fixed sketch: no need to reach the home, so it's instant
        return 0
    try:
        b = Bridge()
        if cmd in ("lights", "light"):
            if not args:
                print(HELP)
                return 2
            sub = args[0].lower()
            if sub in ("on", "off"):
                cmd_lights_power(b, sub == "on", args[1:])
            elif sub in ("mode", "modes"):
                cmd_lights_mode(b, args[1:])
            elif re.fullmatch(r"-{1,2}\d+", args[0]):
                cmd_lights_brightness(b, parse_levels(args))
            else:
                raise AriaError("Try: aria lights on | off | mode | --1 40")
        elif cmd == "vac":
            cmd_vac(b, args, mop=False)
        else:
            cmd_vac(b, args, mop=True)
    except AriaError as e:
        print(f"aria: {e}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
