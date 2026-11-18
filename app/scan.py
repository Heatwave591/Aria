"""Find Govee lights on your network: python -m app.scan

Prints each light's IP and model so you can paste them into config.json.
Lights must have "LAN Control" enabled in the Govee Home app.
"""
import asyncio

from app.devices.govee import GoveeLanHub


async def main() -> None:
    hub = GoveeLanHub()
    await hub.start()
    found = await hub.scan(wait=3.0)
    hub.stop()
    if not found:
        print("No Govee lights replied. Check: same Wi-Fi/subnet, LAN Control enabled in the app,")
        print("and that your model supports LAN control.")
        return
    for ip, data in found.items():
        print(f"{ip:16} model={data.get('sku', '?'):8} device={data.get('device', '?')}")


if __name__ == "__main__":
    asyncio.run(main())
