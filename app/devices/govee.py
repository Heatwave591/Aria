"""Govee LAN API (UDP, local, no cloud).

Docs: https://app-h5.govee.com/user-manual/wlan-guide
  - Discovery: multicast 239.255.255.250:4001, devices reply (unicast) to port 4002
  - Control/status: unicast to <device ip>:4003, status replies arrive on port 4002
Each light needs "LAN Control" switched on in the Govee Home app.
"""
from __future__ import annotations

import asyncio
import json
import logging
import socket
import time
from typing import Optional

log = logging.getLogger("uvicorn.error")

MULTICAST_ADDR = ("239.255.255.250", 4001)
CONTROL_PORT = 4003
LISTEN_PORT = 4002


def _local_ipv4_addresses() -> list[str]:
    try:
        infos = socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)
    except socket.gaierror:
        return ["0.0.0.0"]
    ips = {i[4][0] for i in infos if not i[4][0].startswith("127.")}
    return sorted(ips) or ["0.0.0.0"]


class _Protocol(asyncio.DatagramProtocol):
    def __init__(self, hub: "GoveeLanHub"):
        self.hub = hub

    def datagram_received(self, data: bytes, addr) -> None:
        try:
            msg = json.loads(data.decode())["msg"]
        except (ValueError, KeyError):
            return
        self.hub.handle(addr[0], msg)


class GoveeLanHub:
    """One shared UDP socket on 4002 receiving replies from every Govee device."""

    def __init__(self) -> None:
        self._transport: Optional[asyncio.DatagramTransport] = None
        self._pending: dict[str, asyncio.Future] = {}
        self.found: dict[str, dict] = {}  # ip -> scan data (for discovery)
        self._scan_lock = asyncio.Lock()
        self._last_scan = float("-inf")

    async def start(self) -> None:
        if self._transport:
            return
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.bind(("0.0.0.0", LISTEN_PORT))
        sock.setblocking(False)
        loop = asyncio.get_running_loop()
        self._transport, _ = await loop.create_datagram_endpoint(
            lambda: _Protocol(self), sock=sock
        )

    def stop(self) -> None:
        if self._transport:
            self._transport.close()
            self._transport = None

    def handle(self, ip: str, msg: dict) -> None:
        cmd = msg.get("cmd")
        if cmd == "scan":
            self.found[ip] = msg.get("data", {})
        elif cmd == "devStatus":
            fut = self._pending.pop(ip, None)
            if fut and not fut.done():
                fut.set_result(msg.get("data", {}))

    def _send(self, payload: dict, addr: tuple) -> None:
        assert self._transport, "hub not started"
        self._transport.sendto(json.dumps({"msg": payload}).encode(), addr)

    async def scan(self, wait: float = 2.0) -> dict[str, dict]:
        """Multicast a scan out of every local IPv4 interface (PCs often have VPN/virtual
        adapters, and the OS would otherwise pick just one)."""
        assert self._transport, "hub not started"
        self.found.clear()
        payload = json.dumps(
            {"msg": {"cmd": "scan", "data": {"account_topic": "reserve"}}}
        ).encode()
        sock = self._transport.get_extra_info("socket")
        for ip in _local_ipv4_addresses():
            try:
                sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(ip))
                self._transport.sendto(payload, MULTICAST_ADDR)
            except OSError:
                continue  # interface can't multicast (e.g. down); try the others
        await asyncio.sleep(wait)
        return dict(self.found)

    async def rescan(self, wait: float = 2.0, min_interval: float = 20.0) -> dict[str, dict]:
        """Scan again, but at most once per min_interval seconds however many lights ask at once
        (when the router hands out new addresses, all the lights notice together)."""
        async with self._scan_lock:
            if time.monotonic() - self._last_scan >= min_interval:
                await self.scan(wait)
                self._last_scan = time.monotonic()
            return dict(self.found)

    async def discover(self, wait: float = 3.0) -> dict[str, dict]:
        """Scan now (ignoring the rescan throttle), for the "add a light" screen."""
        async with self._scan_lock:
            found = await self.scan(wait)
            self._last_scan = time.monotonic()
            return found

    async def blink(self, ip: str, times: int = 3) -> None:
        """Flash a bulb so you can see which one it is, then put it back as it was."""
        prev = await self.request_status(ip) or {}
        was_on = bool(prev.get("onOff"))
        self.send_command(ip, "turn", {"value": 1})
        self.send_command(ip, "brightness", {"value": 100})
        await asyncio.sleep(0.5)
        for _ in range(times):
            self.send_command(ip, "turn", {"value": 0})
            await asyncio.sleep(0.4)
            self.send_command(ip, "turn", {"value": 1})
            await asyncio.sleep(0.4)
        if prev:
            # Restore brightness and colour while it's on, then the on/off state last.
            self.send_command(ip, "brightness", {"value": max(1, int(prev.get("brightness", 100)))})
            kelvin = int(prev.get("colorTemInKelvin", 0))
            color = prev.get("color")
            if kelvin:
                self.send_command(ip, "colorwc", {"color": {"r": 0, "g": 0, "b": 0}, "colorTemInKelvin": kelvin})
            elif color:
                self.send_command(ip, "colorwc", {"color": color, "colorTemInKelvin": 0})
        if not was_on:
            self.send_command(ip, "turn", {"value": 0})

    def send_command(self, ip: str, cmd: str, data: dict) -> None:
        self._send({"cmd": cmd, "data": data}, (ip, CONTROL_PORT))

    async def request_status(self, ip: str, timeout: float = 1.0) -> Optional[dict]:
        fut = asyncio.get_running_loop().create_future()
        self._pending[ip] = fut
        self._send({"cmd": "devStatus", "data": {}}, (ip, CONTROL_PORT))
        try:
            return await asyncio.wait_for(fut, timeout)
        except asyncio.TimeoutError:
            self._pending.pop(ip, None)
            return None


class GoveeLight:
    def __init__(self, id: str, name: str, ip: str, hub: GoveeLanHub, device: Optional[str] = None):
        """ip is where the light was last seen. With device (the id `python -m app.scan` prints),
        the light is found again by rescanning whenever the router gives it a new address."""
        self.id, self.name, self.ip, self.hub, self.device = id, name, ip, hub, device
        self._cache = {"on": False, "brightness": 100, "color": {"r": 255, "g": 255, "b": 255}, "kelvin": 0}
        self._online = False

    async def _relocate(self) -> bool:
        """Look for this light on the network by its device id; True if it was found."""
        if not self.device:
            return False
        for ip, data in (await self.hub.rescan()).items():
            if data.get("device") == self.device:
                if ip != self.ip:
                    log.info("Govee %s moved from %s to %s", self.name, self.ip, ip)
                    self.ip = ip
                return True
        return False

    async def state(self) -> dict:
        data = await self.hub.request_status(self.ip)
        if data is None and await self._relocate():
            data = await self.hub.request_status(self.ip)
        if data is not None:
            self._online = True
            self._cache = {
                "on": bool(data.get("onOff")),
                "brightness": int(data.get("brightness", self._cache["brightness"])),
                "color": data.get("color", self._cache["color"]),
                # 0 means the light is in RGB colour mode; otherwise it is in white (colour temperature) mode
                "kelvin": int(data.get("colorTemInKelvin", 0)),
            }
        else:
            self._online = False
        return {"id": self.id, "name": self.name, "online": self._online, **self._cache}

    async def set(
        self,
        on: Optional[bool] = None,
        brightness: Optional[int] = None,
        color: Optional[dict] = None,
        kelvin: Optional[int] = None,
    ) -> None:
        if not self._online:
            await self._relocate()  # last poll failed (or none yet): the address may be stale
        if on is not None:
            self.hub.send_command(self.ip, "turn", {"value": 1 if on else 0})
            self._cache["on"] = on
        if brightness is not None:
            b = max(1, min(100, brightness))
            self.hub.send_command(self.ip, "brightness", {"value": b})
            self._cache["brightness"] = b
        if color is not None:
            c = {k: max(0, min(255, int(color[k]))) for k in "rgb"}
            self.hub.send_command(self.ip, "colorwc", {"color": c, "colorTemInKelvin": 0})
            self._cache["color"], self._cache["kelvin"] = c, 0
        elif kelvin is not None:
            # White mode: the bulb ignores the RGB value when a colour temperature is given.
            k = max(2000, min(9000, int(kelvin)))
            self.hub.send_command(self.ip, "colorwc", {"color": {"r": 0, "g": 0, "b": 0}, "colorTemInKelvin": k})
            self._cache["kelvin"] = k
