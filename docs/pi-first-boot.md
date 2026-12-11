# Aria Pi 3B: first boot

The SD card already has Raspberry Pi OS Lite 64-bit with these settings:

| Setting | Value |
|---|---|
| Hostname | `aria` |
| User | `aria` (in the `sudo` group) |
| Password | the one you set in Raspberry Pi Imager |
| SSH key | `pi-dock`, installed. It only lives on the home PC |
| Wi-Fi | home network `8====D` (2.4 GHz). It only works at home |
| Ethernet | automatic (DHCP) |

Nothing has been installed on it yet: no bridge, no Python environment, no service.

## What you need

- Raspberry Pi 3B with the SD card in it
- USB-A to micro-USB cable and a charger that gives **2 A or more** (5 V / 2.5 A is ideal). A weak charger or a thin cable causes odd boot problems.
- An Ethernet cable to a switch or wall port on the **same network as the PC you will log in from**

## Boot it

1. Plug the Ethernet cable into the Pi and the switch.
2. Plug in the power.
3. Wait **3 to 4 minutes**. The first boot expands the card and applies the settings.
4. Watch the green LED. It should flicker and then settle mostly dark. A very fast steady flash means a boot problem.

## Log in

In PowerShell on the PC:

```powershell
ssh aria@aria.local
```

- The first time it asks `Are you sure you want to continue connecting?`, type `yes`.
- It will ask for the password you set in Imager, because this PC does not have the SSH key.
- A prompt like `aria@aria:~ $` means you are in.

If `aria.local` is not found, find `aria` in the router's or switch's device list and use its IP address:

```powershell
ssh aria@<ip-address>
```

## Check that it worked

Run these on the Pi:

```bash
hostname           # should print: aria
uname -m           # should print: aarch64
python3 --version  # the bridge needs 3.11 or newer
df -h /            # the card should show about 29 GB total
```

If `hostname` says `aria`, the settings were applied.

## Troubleshooting

| Problem | What to try |
|---|---|
| `aria.local` is not found | Use the IP from the switch's or router's device list |
| Still no address after 10 minutes | The switch port may not give out addresses, or it only accepts registered devices. Ask whoever runs the network |
| You can ping it but SSH is refused | Wait a few more minutes. SSH starts late on the first boot |
| `Permission denied` | Use the Imager password. The key only works from the home PC |
| The PC and the Pi can't see each other | They may be on different networks (guest or separate VLAN). Try another port |
| Green LED flashes very fast | Try another charger or cable first. If it keeps flashing, the SD card or the board is the problem. Tell me what it is doing |
| Warning `REMOTE HOST IDENTIFICATION HAS CHANGED` | Run `ssh-keygen -R aria.local` and then try again |

## Do not do this at the office

- Do not copy `secrets/roborock.json` or `config.json` to the office PC. They hold your Roborock login token.
- Do not enter your home Wi-Fi password anywhere on the office PC.
- The Pi has to live at home. When you are back, boot it there and it joins the home Wi-Fi by itself. You can unplug the Ethernet cable then.

## After that: at home

Tell Claude the Pi is working. The next steps are:

1. Copy the project to the Pi (without `.venv`) and create a Python environment.
2. Install the requirements and start the bridge.
3. Set up the `home-dashboard` systemd service so it starts at boot and restarts if it crashes.
4. Find the Govee bulb's IP with `python -m app.scan` and put it in `config.json`.
5. Point the Aria app on the tablet at `http://<pi-ip>:8000`.
6. Install Tailscale so you can reach it when you are away from home.
