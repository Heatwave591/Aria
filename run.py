"""Start the bridge: python run.py   (HOST / PORT env vars override 0.0.0.0:8000)

On Windows, uvicorn defaults to an asyncio loop that Roborock's cloud (MQTT) connection
can't use, so we switch to the selector loop there. On Linux (the Pi) this is plain uvicorn.
"""
import asyncio
import os
import sys

import uvicorn

if __name__ == "__main__":
    kwargs = {}
    if sys.platform == "win32":
        asyncio.set_event_loop_policy(asyncio.WindowsSelectorEventLoopPolicy())
        kwargs["loop"] = "none"  # let asyncio.run use the policy set above
    uvicorn.run(
        "app.main:app",
        host=os.environ.get("HOST", "0.0.0.0"),
        port=int(os.environ.get("PORT", "8000")),
        **kwargs,
    )
