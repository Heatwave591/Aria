<p align="center"><img src="docs/banner.png" alt="Aria: one screen for the whole home" width="720"></p>

# Aria

One screen for your Govee lights and Roborock. Architecture:

```
Galaxy Tab S9 FE (Android app, coming next)  --HTTP/JSON-->  Pi 4B (this Python bridge)
                                                               |-- Govee LAN (UDP) --> H6006
                                                               '-- Roborock cloud  --> Q7 L5
```

This repo currently contains the **bridge** (`app/`). It ships with mock devices, so it runs
with no hardware connected.

## Android app (`Home/`)

Kotlin + Jetpack Compose dashboard: clock, scenes, light cards (toggle, brightness, color),
vacuum card. Open `Home/` in Android Studio, or build from the command line:

```powershell
cd Home
$env:JAVA_HOME = "A:\Android Studio\jbr"
.\gradlew.bat assembleDebug      # APK: Home/app/build/outputs/apk/debug/app-debug.apk
```

The app talks to the bridge at the address in its **Settings** button (default
`http://localhost:8000`). To test against the bridge on this PC over USB:

```powershell
adb reverse tcp:8000 tcp:8000
adb install -r Home\app\build\outputs\apk\debug\app-debug.apk
```

On the real setup, set the address to the Pi, e.g. `http://192.168.1.50:8000`.

### Dock mode

After a few minutes without a touch the dashboard gives way to a big, dimmed clock on black
(the backlight drops to about 3%). It also shows what the vacuum is doing while it's cleaning,
and what's playing, but only when there is something to say. Touch anywhere to wake it; that
touch only wakes the screen and doesn't press whatever is underneath.

- **Settings -> Dock mode after** sets the delay (Off / 1 / 2 / 5 / 10 min; default 5).
- **Dock mode** in the header starts it right away.
- Rooms & modes counts as activity, so it won't start while you're using that screen; if it does
  start, that screen is closed first.
- The tablet's own screen timeout is overridden while the app is open (it keeps the screen on),
  so for a permanent dock also enable *Stay awake while charging* and the battery protection
  limit in Android settings.

### Rooms, modes and presets (Roborock)

The vacuum card has a **Rooms & modes** button. It opens a tidy tile map of your rooms (aligned
rectangles with names; tap a room to select it, pinch to zoom, drag to pan, double-tap to reset;
the white dot is the robot, the small amber square its dock) next to controls for:
rooms (**Clean N rooms**), suction (quiet to max+), water (low/medium/high)
and mode (vacuum / vacuum + mop / mop). Suction, water and mode apply to the vacuum immediately,
like in the Roborock app. **Save current as preset** stores the selected rooms plus the current
settings; presets appear as one-tap chips on the vacuum card (tapping one starts a clean).

- Rooms come from the vacuum's current map. The Q7 L5 calls them `room1`...`room5` until you name
  them in the Roborock app, so this repo's `config.json` names them under the `vacuum` entry:
  `"room_names": {"10": "Living room", "11": "Bedroom", ...}` (keys are the room IDs). Restart the
  bridge after changing names.
- The tiles are drawn from room geometry, not the vacuum's raw map picture: each room is reduced
  to a rectangle, nearby edges are snapped together and overlaps are resolved (`app/maplayout.py`).
  An L-shaped room therefore shows as its bounding rectangle.
- Presets are saved on the bridge in `data/presets.json` (git-ignored), so every device that
  uses the bridge sees them.
- Scenes can start a preset: `{"preset": "kitchen-quick"}` in a scene's `actions`.
- API: `GET /api/vacuum/rooms`, `GET /api/vacuum/layout` (tile geometry the app draws),
  `GET /api/vacuum/map.png` (the vacuum's own picture), `POST /api/vacuum/settings`
  (`{"suction","water","mode"}`), `POST /api/vacuum/clean` (`{"rooms":[10,11]}`),
  `GET/POST /api/presets`, `DELETE /api/presets/{id}`, `POST /api/presets/{id}/run`.

### Apple Music card

The **Music** card shows what's playing (title, artist, artwork) and has previous / play-pause /
next. It works for any media app, including the Apple Music Android app, via Android media
sessions. No Apple developer account is needed, and the bridge isn't involved.

One-time setup on the tablet: tap **Enable access** on the card and switch on **Home** under
*Notification read, reply & control*. The card updates by itself when you return. If Android
says "Restricted setting" for a sideloaded app, open the app's info page (long-press the app ->
App info -> three-dot menu -> *Allow restricted settings*) and try again.

## Run the bridge (PC or Pi)

```bash
python -m venv .venv
.venv/Scripts/activate        # Windows. On the Pi: source .venv/bin/activate
pip install -r requirements.txt
python run.py                 # serves on 0.0.0.0:8000 (HOST / PORT env vars override)
```

Use `run.py` rather than calling uvicorn directly: on Windows it switches to the asyncio loop
that Roborock's cloud connection needs. On the Pi it is plain uvicorn.

Check it: <http://localhost:8000/api/health> and <http://localhost:8000/api/state>.

## API

| Method | Path | Body |
|---|---|---|
| GET | `/api/state` | |
| POST | `/api/lights/{id}` | `{"on": true, "brightness": 1-100, "color": {"r":0-255,"g":0-255,"b":0-255}}` (all optional) |
| POST | `/api/vacuum/{start\|pause\|dock\|find}` | |
| POST | `/api/scenes/{id}` | |

Lights, vacuum and scenes are defined in `config.json`.

## Connect the Govee H6006 (do this on the Pi)

1. Govee Home app -> the bulb -> settings -> turn on **LAN Control**.
2. On the Pi: `python -m app.scan` prints the bulb's IP.
3. In `config.json`, change the light to
   `{"id": "bulb", "name": "Bulb", "type": "govee", "ip": "<ip from scan>", "device": "<device id from scan>"}`.
   The `device` id lets the bridge find the bulb again if the router gives it a new address
   (it rescans when the bulb stops answering), so no fixed IP or DHCP reservation is needed.

Run the scan on the Pi rather than on Windows: the Windows firewall blocks the Store Python's
UDP on "Public" Wi-Fi networks, so the bulb's replies never arrive. Giving the Pi a fixed IP
(router DHCP reservation) and the bulb one too keeps this stable.

## Connect the Roborock Q7 L5

1. `python -m app.roborock_login` -> enter your Roborock email, then the code Roborock emails you.
   This saves a token to `secrets/roborock.json` (git-ignored). No password is stored.
2. In `config.json`, set `"vacuum": {"type": "roborock", "name": "Roborock"}`.

The Q7 L5 is cloud-only, so the Pi needs internet access for the vacuum.

## Run on the Pi at boot

```bash
sudo cp deploy/home-dashboard.service /etc/systemd/system/   # edit User/paths first
sudo systemctl enable --now home-dashboard
journalctl -u home-dashboard -f                               # logs
```
