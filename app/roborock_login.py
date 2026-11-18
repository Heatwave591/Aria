"""One-time Roborock login: python -m app.roborock_login

Roborock emails you a verification code; type it in. The resulting token is saved to
secrets/roborock.json (git-ignored). Your password is never needed or stored.
"""
import asyncio
import json
from pathlib import Path

from roborock.web_api import RoborockApiClient

TOKEN_FILE = Path(__file__).resolve().parent.parent / "secrets" / "roborock.json"


async def main() -> None:
    email = input("Roborock account email: ").strip()
    client = RoborockApiClient(username=email)
    await client.request_code()
    code = input("Code from the email Roborock just sent: ").strip()
    user_data = await client.code_login(code)
    TOKEN_FILE.parent.mkdir(exist_ok=True)
    TOKEN_FILE.write_text(
        json.dumps({"email": email, "user_data": user_data.as_dict()}, indent=2), encoding="utf-8"
    )
    print(f"Logged in. Token saved to {TOKEN_FILE}")


if __name__ == "__main__":
    asyncio.run(main())
