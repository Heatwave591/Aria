# aria: control the home from a terminal

Works from any computer on the home Wi-Fi (or on Tailscale), so the home can still be controlled when the
tablet isn't. One file, Python 3.8+, nothing to install.

```
aria lights on | off [living|bar|1-7]    no place = all lights
aria lights mode [name]                  pick a mode (scene), e.g. golden hour
aria lights --1 40 [--3 10 ...]          light 1 to 40%; 0 turns it off
aria vac full|living|dining|bedroom|kitchen|hallway   (name several if you like)
aria vac dock
aria mop full|kitchen|...                vacuums, and mops the kitchen only
aria map                                 a sketch of the home with the lights numbered
```

Lights: 1 Uplight, 2 Lamp, 3 Floor, 4-7 Bar 1-4. A leading dash on the first word is optional (`aria -lights on`).

`aria mop` vacuums every room you name and mops only the kitchen. If you ask for more than the kitchen, the
other rooms are vacuumed first and the kitchen is vacuumed and mopped once the robot is back on its dock.
`aria vac dock` cancels a mop that is still waiting. Every `aria vac ...` run is vacuum-only.

## Set up on a computer

1. Install Python from python.org (on Windows tick "Add python.exe to PATH").
2. Copy this `cli` folder anywhere and add it to PATH:
   - Windows (PowerShell, once): `[Environment]::SetEnvironmentVariable("Path", $env:Path + ";C:\path\to\cli", "User")`, then open a new terminal.
   - macOS / Linux: `ln -s /path/to/cli/aria /usr/local/bin/aria`
3. Type `aria` to see the commands.

It looks for the home at `aria.local`, then `192.168.1.44`, then the Tailscale name `aria`. If yours is somewhere
else, set `ARIA_URL` (for example `http://100.x.y.z:8000`).
