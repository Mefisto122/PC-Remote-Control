"""Tests for the screen endpoints with a fake screen grabber (no real screen capture).

Usage: python tests/screen_test.py
"""
from __future__ import annotations

import json
import os
import ssl
import sys
import tempfile
import threading
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TMP = tempfile.mkdtemp(prefix="pcremote-screen-")
os.environ["PCREMOTE_CONFIG_DIR"] = os.path.join(TMP, "cfg")
os.environ["PCREMOTE_UPLOAD_DIR"] = os.path.join(TMP, "up")
os.environ["PCREMOTE_PIN"] = "135790"
os.environ["PCREMOTE_BIND"] = "127.0.0.1"
os.environ["PCREMOTE_PORT"] = "0"
os.environ["PCREMOTE_TLS"] = "1"
sys.path.insert(0, str(ROOT / "windows"))

import server  # noqa: E402

clicks = []


class FakeImageGrab:
    @staticmethod
    def grab():
        return server.Image.new("RGB", (1600, 900), (30, 60, 120))


server.ImageGrab = FakeImageGrab
server.pyautogui.size = lambda: (1920, 1080)
server.pyautogui.click = lambda *args, **kwargs: clicks.append((args, kwargs))


def main() -> int:
    failures = []

    def check(name, cond, detail=""):
        print(("PASS " if cond else "FAIL ") + name + (f" -> {detail}" if detail and not cond else ""))
        if not cond:
            failures.append(name)

    context = server.build_ssl_context()
    httpd = server.Server(("127.0.0.1", 0), server.Handler, context)
    port = httpd.server_address[1]
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    base = f"https://127.0.0.1:{port}"
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE

    def call(method, path, body=None, token=""):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(base + path, data=data, method=method)
        if data is not None:
            req.add_header("Content-Type", "application/json")
        if token:
            req.add_header("Authorization", "Bearer " + token)
        with urllib.request.urlopen(req, context=ctx, timeout=15) as resp:
            return resp.status, resp.headers.get("Content-Type"), resp.read()

    try:
        status, _, raw = call("POST", "/api/login", {"pin": "135790", "device_id": "screen-test", "device_name": "Test"})
        token = json.loads(raw)["token"]

        status, ctype, jpg = call("GET", "/api/screen?quality=50&max_width=800", token=token)
        check("screen returns jpeg", status == 200 and ctype == "image/jpeg" and jpg[:3] == b"\xff\xd8\xff", f"{status} {ctype}")
        from PIL import Image
        import io as _io
        image = Image.open(_io.BytesIO(jpg))
        check("screen resized to 800x450", image.size == (800, 450), str(image.size))

        status, _, raw = call("POST", "/api/click_at", {"x": 0.5, "y": 0.25, "button": "right", "count": 2}, token=token)
        ok = status == 200 and len(clicks) == 1
        if ok:
            args, kwargs = clicks[0]
            ok = args[0] == 959 and args[1] == 269 and kwargs.get("button") == "right" and kwargs.get("clicks") == 2
        check("click_at maps normalized coordinates", ok, f"{status} {clicks}")

        try:
            call("GET", "/api/screen", token="bad-token")
            check("screen requires auth", False, "no error")
        except urllib.error.HTTPError as err:
            check("screen requires auth", err.code == 401, str(err.code))
    finally:
        httpd.shutdown()
        httpd.server_close()

    print("\nRESULT:", "ALL PASSED" if not failures else f"{len(failures)} FAILED: {failures}")
    return 1 if failures else 0


if __name__ == "__main__":
    import urllib.error  # noqa: F401
    sys.exit(main())
