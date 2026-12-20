"""Smoke test for the PC Remote Control Windows server.

Usage: python tests/smoke_test.py https://127.0.0.1:18765 123456
Only safe endpoints are exercised (no real shutdown / input injection is skipped).
"""
from __future__ import annotations

import json
import ssl
import sys
import urllib.error
import urllib.parse
import urllib.request


def call(base, method, path, body=None, token=None, raw=False):
    url = base + path
    data = None
    headers = {}
    if body is not None:
        if isinstance(body, (bytes, bytearray)):
            data = bytes(body)
        else:
            data = json.dumps(body).encode("utf-8")
            headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    try:
        with urllib.request.urlopen(req, context=ctx, timeout=15) as resp:
            payload = resp.read()
            return resp.status, payload if raw else json.loads(payload.decode("utf-8"))
    except urllib.error.HTTPError as err:
        payload = err.read()
        try:
            return err.code, json.loads(payload.decode("utf-8"))
        except Exception:
            return err.code, payload.decode("utf-8", "replace")


def main() -> int:
    base = sys.argv[1].rstrip("/")
    pin = sys.argv[2]
    failures = []

    def check(name, cond, detail=""):
        print(("PASS " if cond else "FAIL ") + name + (f" -> {detail}" if detail and not cond else ""))
        if not cond:
            failures.append(name)

    status, health = call(base, "GET", "/health")
    check("health", status == 200 and health.get("ok") is True, str(health))
    print("   version:", health.get("version"), "tls:", health.get("tls"), "fingerprint:", health.get("fingerprint"))

    status, bad = call(base, "POST", "/api/login", {"pin": "999999" if pin != "999999" else "000000"})
    check("bad pin rejected", status == 401, f"{status} {bad}")

    status, login = call(base, "POST", "/api/login", {"pin": pin, "device_id": "smoke-test", "device_name": "Smoke Test"})
    check("login", status == 200 and "token" in login and "device_token" in login, f"{status} {login}")
    token = login.get("token", "")
    device_token = login.get("device_token", "")

    status, files = call(base, "GET", "/api/files", token=None)
    check("no auth rejected", status == 401, str(status))

    status, info = call(base, "GET", "/api/info", token=token)
    check("info", status == 200 and info.get("ok") is True, f"{status} {info}")

    status, stats = call(base, "GET", "/api/stats", token=token)
    check("stats", status == 200 and "stats" in stats, f"{status} {stats}")
    print("   stats:", json.dumps(stats.get("stats", {}), ensure_ascii=False)[:200])

    status, live = call(base, "GET", "/api/status", token=token)
    st = live.get("status", {}) if isinstance(live, dict) else {}
    check("status", status == 200 and live.get("ok") is True and "locked" in st and isinstance(live.get("activity"), list),
          f"{status} {live}")
    print("   status:", json.dumps(st, ensure_ascii=False)[:200])

    status, power = call(base, "GET", "/api/power", token=token)
    pw = power.get("power", {}) if isinstance(power, dict) else {}
    check("power", status == 200 and power.get("ok") is True and "screensaver_enabled" in pw and "keep_awake" in pw,
          f"{status} {power}")

    status, awake = call(base, "POST", "/api/action", {"action": "keep_awake_on"}, token=token)
    check("keep_awake_on", status == 200 and awake.get("ok") is True and "detail" in awake, f"{status} {awake}")
    status, awake = call(base, "POST", "/api/action", {"action": "keep_awake_off"}, token=token)
    check("keep_awake_off", status == 200 and awake.get("ok") is True, f"{status} {awake}")

    # Destructive for the real unlock agent: only run on a throwaway server/config.
    import os
    if os.environ.get("PCREMOTE_SMOKE_PASSWORD") == "1":
        status, pwd = call(base, "POST", "/api/windows_password", {"password": ""}, token=token)
        check("windows_password clear", status == 200 and pwd.get("ok") is True and pwd.get("win_password_set") is False,
              f"{status} {pwd}")
    else:
        print("SKIP windows_password clear (set PCREMOTE_SMOKE_PASSWORD=1 to enable)")

    status, auto = call(base, "POST", "/api/autologon", {"enabled": False}, token=token)
    check("autologon needs agent", (status == 400 and auto.get("ok") is False) or (status == 200 and auto.get("ok") is True),
          f"{status} {auto}")

    status, live2 = call(base, "GET", "/api/status", token=token)
    check("activity recorded", status == 200 and len(live2.get("activity", [])) > 0, str(live2)[:200])

    status, clip = call(base, "GET", "/api/clipboard", token=token)
    check("clipboard get", status == 200 and "text" in clip, f"{status} {clip}")

    # upload via multipart
    boundary = "----smokeBoundary123"
    content = "Привет, PC Remote Control!".encode("utf-8")
    body = (
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"тест файл.txt\"\r\n"
        "Content-Type: application/octet-stream\r\n\r\n"
    ).encode("utf-8") + content + f"\r\n--{boundary}--\r\n".encode("utf-8")
    req = urllib.request.Request(base + "/api/upload", data=body, method="POST", headers={
        "Authorization": "Bearer " + token,
        "Content-Type": "multipart/form-data; boundary=" + boundary,
    })
    ctx = ssl.create_default_context(); ctx.check_hostname = False; ctx.verify_mode = ssl.CERT_NONE
    try:
        with urllib.request.urlopen(req, context=ctx, timeout=20) as resp:
            up = json.loads(resp.read().decode("utf-8"))
        check("upload", up.get("ok") is True and up.get("size") == len(content), str(up))
        name = up.get("name", "")
        status, raw = call(base, "GET", "/api/download?name=" + urllib.parse.quote(name), token=token, raw=True)
        check("download", status == 200 and raw == content, f"{status} len={len(raw) if isinstance(raw, bytes) else raw}")
        status, lst = call(base, "GET", "/api/files", token=token)
        check("files list", status == 200 and any(f["name"] == name for f in lst.get("files", [])), str(lst))
        status, deleted = call(base, "DELETE", "/api/files?name=" + urllib.parse.quote(name), token=token)
        check("delete", status == 200 and deleted.get("ok") is True, f"{status} {deleted}")
    except Exception as exc:
        check("upload flow", False, repr(exc))

    status, moved = call(base, "POST", "/api/move", {"dx": 1, "dy": 1}, token=token)
    check("move", status == 200 and moved.get("ok") is True, f"{status} {moved}")

    status, rejected = call(base, "POST", "/api/key", {"key": "bogus-key"}, token=token)
    check("disallowed key rejected", status == 400 and rejected.get("ok") is False, f"{status} {rejected}")

    status, rejected = call(base, "POST", "/api/action", {"action": "exec"}, token=token)
    check("disallowed action rejected", status == 400 and rejected.get("ok") is False, f"{status} {rejected}")

    status, rejected = call(base, "POST", "/api/open", {"app": "cmd.exe"}, token=token)
    check("disallowed app rejected", status == 400 and rejected.get("ok") is False, f"{status} {rejected}")

    status, refreshed = call(base, "POST", "/api/refresh", {"device_id": "smoke-test", "device_token": device_token})
    check("refresh", status == 200 and "token" in refreshed and "device_token" in refreshed, f"{status} {refreshed}")

    status, logout = call(base, "POST", "/api/logout", {}, token=refreshed.get("token", ""))
    check("logout", status == 200 and logout.get("ok") is True, f"{status} {logout}")

    print("\nRESULT:", "ALL PASSED" if not failures else f"{len(failures)} FAILED: {failures}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
