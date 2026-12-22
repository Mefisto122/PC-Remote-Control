"""Tests for scenarios, memory, clipboard and window helper fixes.

Usage: python tests/features_test.py
"""
from __future__ import annotations

import json
import os
import ssl
import sys
import tempfile
import threading
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TMP = tempfile.mkdtemp(prefix="pcremote-features-")
os.environ["PCREMOTE_CONFIG_DIR"] = os.path.join(TMP, "cfg")
os.environ["PCREMOTE_UPLOAD_DIR"] = os.path.join(TMP, "up")
os.environ["PCREMOTE_PIN"] = "246813"
os.environ["PCREMOTE_BIND"] = "127.0.0.1"
os.environ["PCREMOTE_PORT"] = "0"
os.environ["PCREMOTE_TLS"] = "1"
sys.path.insert(0, str(ROOT / "windows"))

import server  # noqa: E402

real_jarvis = server.jarvis


class FakeJarvis:
    def __init__(self):
        self.calls = []

    def open_app(self, name):
        self.calls.append(("open_app", name))
        return {"detail": "Открыто: " + name}

    def set_volume(self, level):
        self.calls.append(("set_volume", int(level)))
        return {"detail": f"Громкость {int(level)}%"}

    def media_control(self, action):
        self.calls.append(("media", action))
        return {"detail": "Медиа: " + action}

    def minimize_all(self):
        self.calls.append(("minimize_all",))
        return {"ok": True, "detail": "Свернул окна", "count": 1}

    def get_brightness(self):
        return {"ok": True, "brightness": 50, "supported": True, "monitors": [{"index": 1, "supported": True, "brightness": 50}], "detail": "Яркость 50%"}

    def set_brightness(self, level, monitor_index=None):
        self.calls.append(("brightness", int(level), monitor_index))
        return {"ok": True, "brightness": int(level), "supported": True, "monitors": [{"index": 1, "supported": True, "brightness": int(level)}], "detail": f"Яркость установлена: {int(level)}%"}

    def adjust_brightness(self, delta, monitor_index=None):
        return self.set_brightness(max(0, min(100, 50 + int(delta))), monitor_index)


def main() -> int:
    failures = []

    def check(name, cond, detail=""):
        print(("PASS " if cond else "FAIL ") + name + (f" -> {detail}" if detail and not cond else ""))
        if not cond:
            failures.append(name)

    fake = FakeJarvis()
    server.jarvis = fake
    clipboard = {"value": ""}
    server.read_clipboard = lambda: clipboard["value"]
    server.write_clipboard = lambda text: clipboard.__setitem__("value", text)

    context = server.build_ssl_context()
    httpd = server.Server(("127.0.0.1", 0), server.Handler, context)
    port = httpd.server_address[1]
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    base = f"https://127.0.0.1:{port}"
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE

    def call(method, path, body=None, token=""):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(base + path, data=data, method=method)
        if data is not None:
            req.add_header("Content-Type", "application/json")
        if token:
            req.add_header("Authorization", "Bearer " + token)
        try:
            with urllib.request.urlopen(req, context=ctx, timeout=15) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as err:
            payload = err.read().decode("utf-8", "replace")
            try:
                return err.code, json.loads(payload)
            except Exception:
                return err.code, payload

    try:
        status, login = call("POST", "/api/login", {"pin": "246813", "device_id": "features-test", "device_name": "Test"})
        token = login.get("token", "")
        check("login", status == 200 and bool(token), f"{status} {login}")

        try:
            with urllib.request.urlopen(base + "/web/app.css", context=ctx, timeout=15) as resp:
                web_css = resp.read().decode("utf-8")
            check(
                "mobile shell keeps the workspace inside the viewport",
                "grid-template-rows: minmax(0, 1fr)" in web_css
                and ".workspace { display: flex; flex-direction: column;" in web_css,
            )
            check(
                "mobile view scroll is a touch scroller",
                "flex: 1 1 0%; min-height: 0;" in web_css
                and "-webkit-overflow-scrolling: touch" in web_css
                and "overscroll-behavior-y: contain" in web_css,
            )
        except Exception as exc:
            check("mobile web scroll css", False, str(exc))

        try:
            with urllib.request.urlopen(base + "/sw.js", context=ctx, timeout=15) as resp:
                service_worker = resp.read().decode("utf-8")
            check("offline service worker is served", resp.status == 200 and "jarvis-shell-v" in service_worker)
        except Exception as exc:
            check("offline service worker", False, str(exc))

        steps = [
            {"action": "volume", "value": "35"},
            {"action": "media_playpause", "value": ""},
            {"action": "wait", "value": "0.05"},
        ]
        status, saved = call("POST", "/api/routines", {"name": "Тестовый вечер", "steps": steps}, token)
        routine = saved.get("routine", {}) if isinstance(saved, dict) else {}
        routine_id = routine.get("id", "")
        check("routine saved", status == 200 and bool(routine_id) and len(routine.get("steps", [])) == 3, f"{status} {saved}")

        status, listing = call("GET", "/api/routines", token=token)
        check("routine listed", status == 200 and any(r.get("id") == routine_id for r in listing.get("routines", [])), str(listing))

        status, ran = call("POST", "/api/routines/run", {"id": routine_id}, token)
        check("routine runs steps in order", status == 200 and ran.get("ok") is True and fake.calls[:2] == [("set_volume", 35), ("media", "playpause")], f"{status} {ran} {fake.calls}")

        status, ran_name = call("POST", "/api/routines/run", {"name": "тестовый вечер"}, token)
        check("routine runs by name case-insensitively", status == 200 and ran_name.get("ok") is True, f"{status} {ran_name}")

        status, ran_punctuation = call("POST", "/api/routines/run", {"name": "ТЕСТОВЫЙ, ВЕЧЕР!"}, token)
        check("routine runs by name with punctuation", status == 200 and ran_punctuation.get("ok") is True, f"{status} {ran_punctuation}")

        status, invalid = call("POST", "/api/routines", {"name": "Плохой", "steps": [{"action": "powershell", "value": "x"}]}, token)
        check("routine rejects unknown actions", status == 400, f"{status} {invalid}")

        status, bad_schedule = call("POST", "/api/routines", {"name": "Плохое время", "schedule": "25:99", "steps": [{"action": "minimize_all"}]}, token)
        check("routine rejects invalid schedule", status == 400, f"{status} {bad_schedule}")

        status, updated = call("POST", "/api/routines", {"id": routine_id, "name": "Тестовый вечер 2", "schedule": "07:30", "steps": [{"action": "minimize_all"}]}, token)
        check("routine updated with schedule", status == 200 and updated.get("routine", {}).get("name") == "Тестовый вечер 2" and updated.get("routine", {}).get("schedule") == "07:30", f"{status} {updated}")

        due = server._due_scheduled_routines(server.datetime.datetime(2026, 12, 23, 7, 30))
        check("scheduled routine becomes due at its minute", any(item.get("id") == routine_id for item in due), str(due))
        not_due = server._due_scheduled_routines(server.datetime.datetime(2026, 12, 23, 7, 31))
        check("scheduled routine waits for its time", all(item.get("id") != routine_id for item in not_due), str(not_due))
        server._mark_routine_scheduled(routine_id, "2026-12-23")
        repeated = server._due_scheduled_routines(server.datetime.datetime(2026, 12, 23, 7, 30))
        check("scheduled routine runs once per day", all(item.get("id") != routine_id for item in repeated), str(repeated))

        status, ran_min = call("POST", "/api/routines/run", {"id": routine_id}, token)
        check("minimize_all routine step works", status == 200 and ("minimize_all",) in fake.calls, f"{status} {ran_min}")

        status, deleted = call("DELETE", "/api/routines?id=" + routine_id, token=token)
        check("routine deleted", status == 200 and deleted.get("ok") is True, f"{status} {deleted}")

        status, memory = call("POST", "/api/memory", {"text": "Рабочий проект называется Atlas"}, token)
        note = memory.get("note", {}) if isinstance(memory, dict) else {}
        check("memory note saved", status == 200 and bool(note.get("id")), f"{status} {memory}")
        status, memory2 = call("POST", "/api/memory", {"text": "рабочий проект называется atlas"}, token)
        check("memory deduplicates case-insensitively", status == 200 and memory2.get("note", {}).get("id") == note.get("id"), f"{status} {memory2}")
        status, memory_list = call("GET", "/api/memory", token=token)
        check("memory listed", status == 200 and len(memory_list.get("notes", [])) == 1, str(memory_list))
        status, memory_deleted = call("DELETE", "/api/memory?id=" + note.get("id", ""), token=token)
        check("memory deleted", status == 200 and memory_deleted.get("ok") is True, f"{status} {memory_deleted}")

        status, sent = call("POST", "/api/clipboard", {"text": "Привет с телефона"}, token)
        status2, received = call("GET", "/api/clipboard", token=token)
        check("clipboard round trip", status == 200 and status2 == 200 and received.get("text") == "Привет с телефона", f"{status} {status2} {received}")
        status, history = call("GET", "/api/clipboard/history", token=token)
        items = history.get("items", []) if isinstance(history, dict) else []
        check("clipboard history remembers text", status == 200 and any(item.get("text") == "Привет с телефона" for item in items), f"{status} {history}")
        if items:
            status, removed = call("DELETE", "/api/clipboard/history?id=" + items[0].get("id", ""), token=token)
            check("clipboard history item deleted", status == 200 and removed.get("ok") is True, f"{status} {removed}")

        status, bright = call("GET", "/api/brightness", token=token)
        check("brightness read", status == 200 and bright.get("brightness") == 50, f"{status} {bright}")
        status, bright_set = call("POST", "/api/brightness", {"level": 65}, token)
        check("brightness set", status == 200 and ("brightness", 65, None) in fake.calls, f"{status} {bright_set} {fake.calls}")
        status, bright_delta = call("POST", "/api/brightness", {"delta": -10}, token)
        check("brightness delta", status == 200 and ("brightness", 40, None) in fake.calls, f"{status} {bright_delta} {fake.calls}")
    finally:
        httpd.shutdown()
        httpd.server_close()

    class RetryTunnel(server.WebRemoteAccess):
        def __init__(self):
            super().__init__()
            self.RETRY_INITIAL_SECONDS = 0.001
            self.RETRY_MAX_SECONDS = 0.004
            self.calls = []
            self.attempts = 0

        def _run_cloudflare(self):
            self.calls.append("cloudflare")
            self.attempts += 1
            if self.attempts == 1:
                raise RuntimeError("DNS SRV unavailable")
            if self.attempts == 2:
                self._set("online", "Внешний доступ работает", "https://retry.trycloudflare.com")
                return
            self._stopping = True
            raise RuntimeError("test stop")

        def _run_localhost_run(self):
            self.calls.append("localhost.run")
            raise RuntimeError("fallback unavailable")

    old_enabled = server.CFG.get("web_remote_enabled")
    tunnel = RetryTunnel()
    server.CFG["web_remote_enabled"] = True
    try:
        tunnel._run()
        check(
            "web tunnel retries automatically after failures",
            tunnel.calls.count("cloudflare") == 3
            and tunnel.calls.count("localhost.run") == 1
            and tunnel._state == "off",
            f"{tunnel.calls} {tunnel._state}",
        )
    finally:
        if old_enabled is None:
            server.CFG.pop("web_remote_enabled", None)
        else:
            server.CFG["web_remote_enabled"] = old_enabled

    if real_jarvis is not None and getattr(real_jarvis, "IS_WINDOWS", False):
        class FakeDxva2:
            @staticmethod
            def GetMonitorBrightness(handle, minimum, current, maximum):
                minimum._obj.value = 10
                current._obj.value = 60
                maximum._obj.value = 100
                return True

        ok, minimum, current, maximum = real_jarvis._read_brightness(FakeDxva2(), 1)
        check(
            "brightness read uses Windows min/current/max order",
            ok is True and (minimum, current, maximum) == (10, 60, 100),
            f"{(ok, minimum, current, maximum)}",
        )
        check(
            "brightness is normalized to percent",
            real_jarvis._brightness_percent(60, 10, 100) == 56,
        )

        shown = []
        positions = []
        topmost_state = {"value": False}

        class FakeWindowApi:
            @staticmethod
            def IsWindow(hwnd):
                return hwnd in (11, 22, 33)

            @staticmethod
            def ShowWindow(hwnd, command):
                shown.append((hwnd, command))
                return 1

            @staticmethod
            def IsIconic(hwnd):
                return False

            @staticmethod
            def IsZoomed(hwnd):
                return False

            @staticmethod
            def SetWindowPos(hwnd, insert_after, x, y, width, height, flags):
                positions.append(insert_after)
                topmost_state["value"] = insert_after == real_jarvis.HWND_TOPMOST
                return 1

            @staticmethod
            def GetWindowLongW(hwnd, index):
                return real_jarvis.WS_EX_TOPMOST if topmost_state["value"] else 0

        old_list = real_jarvis.list_windows
        old_user32 = real_jarvis.user32
        old_sleep = real_jarvis.time.sleep
        old_title = real_jarvis._window_title
        try:
            real_jarvis.list_windows = lambda: [
                {"hwnd": 11, "minimized": False},
                {"hwnd": 22, "minimized": True},
                {"hwnd": 33, "minimized": False},
            ]
            real_jarvis.user32 = FakeWindowApi()
            real_jarvis.time.sleep = lambda _seconds: None
            real_jarvis._window_title = lambda _hwnd: "Тестовое окно"
            result = real_jarvis.minimize_all()
            check("minimize_all minimizes each visible window directly", result.get("count") == 2 and shown == [(11, real_jarvis.SW_MINIMIZE), (33, real_jarvis.SW_MINIMIZE)], f"{result} {shown}")
            pinned = real_jarvis.window_action(11, "topmost")
            unpinned = real_jarvis.window_action(11, "not_topmost")
            check("window topmost toggle", positions[-2:] == [real_jarvis.HWND_TOPMOST, real_jarvis.HWND_NOTOPMOST] and pinned.get("topmost") is True and unpinned.get("topmost") is False, f"{positions} {pinned} {unpinned}")
        finally:
            real_jarvis.list_windows = old_list
            real_jarvis.user32 = old_user32
            real_jarvis.time.sleep = old_sleep
            real_jarvis._window_title = old_title

    print("\nRESULT:", "ALL PASSED" if not failures else f"{len(failures)} FAILED: {failures}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
