#!/usr/bin/env python3
"""PC Remote Control Windows server.

This server is intended for a trusted home LAN or a private VPN such as Tailscale.
It exposes a small allow-listed API. It does not execute arbitrary shell commands.
"""
from __future__ import annotations

import json
import mimetypes
import os
import re
import tempfile
import secrets
import socket
import subprocess
import sys
import threading
import time
from collections import defaultdict, deque
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, unquote, urlparse

try:
    import pyautogui
except ImportError as exc:  # pragma: no cover - clear startup error for Windows users
    raise SystemExit("Не найден pyautogui. Запустите INSTALL.bat и повторите запуск.") from exc

APP_NAME = "PC Remote Control"
VERSION = "2.0.0"
BIND = os.environ.get("PCREMOTE_BIND", "0.0.0.0")
PORT = int(os.environ.get("PCREMOTE_PORT", "8765"))
PIN = os.environ.get("PCREMOTE_PIN", "")
if not PIN:
    PIN = f"{secrets.randbelow(1_000_000):06d}"
if not PIN.isdigit() or not (6 <= len(PIN) <= 12):
    raise SystemExit("PCREMOTE_PIN должен содержать от 6 до 12 цифр.")

UPLOAD_DIR = Path(os.environ.get("PCREMOTE_UPLOAD_DIR", str(Path.home() / "Downloads" / "PCRemote"))).expanduser()
UPLOAD_DIR.mkdir(parents=True, exist_ok=True)
MAX_UPLOAD = max(1, int(os.environ.get("PCREMOTE_MAX_UPLOAD_MB", "512"))) * 1024 * 1024
SESSION_TTL = 12 * 60 * 60
MAX_SESSIONS = 5
pyautogui.PAUSE = 0.02

_sessions: dict[str, float] = {}
_failed: dict[str, deque[float]] = defaultdict(deque)
_lock = threading.Lock()

KEYS = {
    "enter", "esc", "tab", "backspace", "delete", "space", "home", "end", "pageup", "pagedown",
    "up", "down", "left", "right", "insert", "pause", "printscreen", "capslock", "numlock",
    "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12",
    "playpause", "nexttrack", "prevtrack", "volumeup", "volumedown", "volumemute",
}
COMBINATIONS = {
    "alt+tab": ("alt", "tab"), "alt+f4": ("alt", "f4"), "ctrl+c": ("ctrl", "c"),
    "ctrl+v": ("ctrl", "v"), "ctrl+z": ("ctrl", "z"), "ctrl+a": ("ctrl", "a"),
    "win+d": ("win", "d"), "win+e": ("win", "e"), "ctrl+shift+esc": ("ctrl", "shift", "esc"),
}


def now() -> float:
    return time.time()


def client_ip(handler: BaseHTTPRequestHandler) -> str:
    return handler.client_address[0] if handler.client_address else "unknown"


def purge_sessions() -> None:
    timestamp = now()
    for token, expires in list(_sessions.items()):
        if expires <= timestamp:
            _sessions.pop(token, None)


def check_pin(ip: str, supplied: str) -> bool:
    timestamp = now()
    with _lock:
        attempts = _failed[ip]
        while attempts and attempts[0] < timestamp - 60:
            attempts.popleft()
        if len(attempts) >= 10:
            return False
        if secrets.compare_digest(supplied, PIN):
            attempts.clear()
            purge_sessions()
            if len(_sessions) >= MAX_SESSIONS:
                oldest = min(_sessions, key=_sessions.get)
                _sessions.pop(oldest, None)
            _sessions[secrets.token_urlsafe(32)] = timestamp + SESSION_TTL
            return True
        attempts.append(timestamp)
        return False


def create_session(ip: str, supplied: str) -> str | None:
    timestamp = now()
    with _lock:
        attempts = _failed[ip]
        while attempts and attempts[0] < timestamp - 60:
            attempts.popleft()
        if len(attempts) >= 10:
            return None
        if not secrets.compare_digest(supplied, PIN):
            attempts.append(timestamp)
            return None
        attempts.clear()
        purge_sessions()
        if len(_sessions) >= MAX_SESSIONS:
            oldest = min(_sessions, key=_sessions.get)
            _sessions.pop(oldest, None)
        token = secrets.token_urlsafe(32)
        _sessions[token] = timestamp + SESSION_TTL
        return token


def valid_session(token: str) -> bool:
    with _lock:
        purge_sessions()
        expires = _sessions.get(token)
        if expires is None:
            return False
        _sessions[token] = now() + SESSION_TTL
        return True


def safe_filename(raw: str) -> str:
    name = Path(unquote(raw or "")).name.replace("\x00", "").strip()
    if not name or name in {".", ".."}:
        raise ValueError("bad filename")
    return name[:180]


def safe_path(raw: str) -> Path:
    candidate = (UPLOAD_DIR / safe_filename(raw)).resolve()
    if candidate.parent != UPLOAD_DIR.resolve():
        raise ValueError("bad path")
    return candidate


def json_body(handler: BaseHTTPRequestHandler, max_bytes: int = 64 * 1024) -> dict:
    length = int(handler.headers.get("Content-Length", "0"))
    if length <= 0 or length > max_bytes:
        raise ValueError("bad body size")
    raw = handler.rfile.read(length)
    data = json.loads(raw.decode("utf-8"))
    if not isinstance(data, dict):
        raise ValueError("object expected")
    return data


def paste_text(text: str) -> None:
    """Paste Unicode text where possible, with an ASCII pyautogui fallback."""
    try:
        import pyperclip  # installed with the Windows requirements
        old = None
        try:
            old = pyperclip.paste()
        except Exception:
            pass
        pyperclip.copy(text)
        pyautogui.hotkey("ctrl", "v")
        if old is not None:
            # Keep the user's clipboard intact when pyperclip can read it.
            time.sleep(0.03)
            pyperclip.copy(old)
    except Exception:
        pyautogui.write(text, interval=0.005)


def perform_key(key: str) -> None:
    key = str(key).lower().strip()
    if key in COMBINATIONS:
        pyautogui.hotkey(*COMBINATIONS[key])
    elif key in KEYS:
        pyautogui.press(key)
    else:
        raise ValueError("key is not allowed")


def perform_action(action: str) -> None:
    if action == "click":
        pyautogui.click()
    elif action == "doubleclick":
        pyautogui.doubleClick()
    elif action == "rightclick":
        pyautogui.click(button="right")
    elif action == "middleclick":
        pyautogui.click(button="middle")
    elif action == "scrollup":
        pyautogui.scroll(5)
    elif action == "scrolldown":
        pyautogui.scroll(-5)
    elif action == "lock":
        if os.name != "nt":
            raise RuntimeError("действие доступно только в Windows")
        subprocess.Popen(["rundll32.exe", "user32.dll,LockWorkStation"], close_fds=True)
    elif action == "sleep":
        if os.name != "nt":
            raise RuntimeError("действие доступно только в Windows")
        subprocess.Popen(["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"], close_fds=True)
    elif action == "shutdown":
        if os.name != "nt":
            raise RuntimeError("действие доступно только в Windows")
        subprocess.Popen(["shutdown", "/s", "/t", "15"], close_fds=True)
    elif action == "restart":
        if os.name != "nt":
            raise RuntimeError("действие доступно только в Windows")
        subprocess.Popen(["shutdown", "/r", "/t", "15"], close_fds=True)
    elif action == "cancel_shutdown":
        if os.name != "nt":
            raise RuntimeError("действие доступно только в Windows")
        subprocess.Popen(["shutdown", "/a"], close_fds=True)
    else:
        raise ValueError("action is not allowed")


class Handler(BaseHTTPRequestHandler):
    server_version = "PCRemote/2.0"

    def log_message(self, fmt: str, *args: object) -> None:
        # Never log PINs, bearer tokens or uploaded filenames.
        sys.stdout.write(f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {self.client_address[0]} {fmt % args}\n")

    def send_json(self, status: int, payload: dict, extra: dict[str, str] | None = None) -> None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        if extra:
            for key, value in extra.items():
                self.send_header(key, value)
        self.end_headers()
        self.wfile.write(data)

    def fail(self, status: int, message: str) -> None:
        self.send_json(status, {"ok": False, "error": message})

    def require_session(self) -> bool:
        raw = self.headers.get("Authorization", "")
        token = raw[7:].strip() if raw.lower().startswith("bearer ") else ""
        if not token or not valid_session(token):
            self.fail(HTTPStatus.UNAUTHORIZED, "Сначала подключитесь по PIN")
            return False
        return True

    def do_OPTIONS(self) -> None:
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.end_headers()

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        if parsed.path == "/health":
            return self.send_json(200, {"ok": True, "name": APP_NAME, "version": VERSION})
        if parsed.path == "/":
            return self.send_json(200, {"ok": True, "name": APP_NAME, "version": VERSION, "message": "Откройте приложение PC Remote Control на телефоне."})
        if not self.require_session():
            return
        if parsed.path == "/api/files":
            files = []
            for item in sorted(UPLOAD_DIR.iterdir(), key=lambda p: p.stat().st_mtime, reverse=True):
                if item.is_file():
                    stat = item.stat()
                    files.append({"name": item.name, "size": stat.st_size, "modified": int(stat.st_mtime)})
            return self.send_json(200, {"ok": True, "files": files})
        if parsed.path == "/api/download":
            try:
                path = safe_path(parse_qs(parsed.query).get("name", [""])[0])
            except ValueError:
                return self.fail(400, "Недопустимое имя файла")
            if not path.is_file():
                return self.fail(404, "Файл не найден")
            size = path.stat().st_size
            if size > MAX_UPLOAD:
                return self.fail(413, "Файл слишком большой")
            self.send_response(200)
            self.send_header("Content-Type", mimetypes.guess_type(path.name)[0] or "application/octet-stream")
            self.send_header("Content-Length", str(size))
            self.send_header("Content-Disposition", f"attachment; filename*=UTF-8''{quote(path.name)}")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            with path.open("rb") as source:
                while chunk := source.read(1024 * 1024):
                    self.wfile.write(chunk)
            return
        self.fail(404, "Маршрут не найден")

    def do_POST(self) -> None:
        parsed = urlparse(self.path)
        try:
            if parsed.path == "/api/login":
                body = json_body(self)
                token = create_session(client_ip(self), str(body.get("pin", "")))
                if token is None:
                    return self.fail(429 if len(_failed[client_ip(self)]) >= 10 else 401, "Неверный PIN или слишком много попыток")
                return self.send_json(200, {"ok": True, "token": token, "expires_in": SESSION_TTL})
            if not self.require_session():
                return
            if parsed.path == "/api/move":
                body = json_body(self)
                dx = max(-300, min(300, int(body.get("dx", 0))))
                dy = max(-300, min(300, int(body.get("dy", 0))))
                pyautogui.moveRel(dx, dy, duration=0)
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/type":
                body = json_body(self, 128 * 1024)
                text = str(body.get("text", ""))
                if len(text) > 4000:
                    return self.fail(413, "Текст слишком длинный")
                paste_text(text)
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/key":
                body = json_body(self)
                perform_key(str(body.get("key", "")))
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/action":
                body = json_body(self)
                perform_action(str(body.get("action", "")))
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/upload":
                return self.receive_upload()
            self.fail(404, "Маршрут не найден")
        except (ValueError, KeyError, TypeError) as exc:
            self.fail(400, str(exc) or "Некорректный запрос")
        except Exception as exc:
            self.fail(500, str(exc) or "Операция не выполнена")

    def receive_upload(self) -> None:
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0 or length > MAX_UPLOAD + 4 * 1024 * 1024:
            return self.fail(413, "Размер файла превышает лимит")
        content_type = self.headers.get("Content-Type", "")
        match = re.search(r"(?:^|;)\s*boundary=(?:\"([^\"]+)\"|([^;]+))", content_type, re.I)
        if not content_type.lower().startswith("multipart/form-data") or not match:
            return self.fail(400, "Ожидается multipart/form-data")
        boundary = (match.group(1) or match.group(2)).strip().encode("latin-1")
        marker = b"\r\n--" + boundary
        remaining = length

        def take(size: int) -> bytes:
            nonlocal remaining
            if remaining <= 0:
                return b""
            data = self.rfile.read(min(size, remaining))
            remaining -= len(data)
            return data

        # Read only the multipart headers, keeping any already-read file bytes.
        prefix = b""
        while b"\r\n\r\n" not in prefix and len(prefix) <= 64 * 1024:
            chunk = take(8192)
            if not chunk:
                break
            prefix += chunk
        header_end = prefix.find(b"\r\n\r\n")
        if header_end < 0:
            return self.fail(400, "Некорректная multipart-форма")
        header_text = prefix[:header_end].decode("latin-1", errors="replace")
        filename_match = re.search(r"filename=(?:\"([^\"]*)\"|([^;\\r\\n]+))", header_text, re.I)
        if not filename_match:
            return self.fail(400, "Файл не выбран")
        try:
            original_name = filename_match.group(1) or filename_match.group(2).strip()
            name = safe_filename(original_name)
        except ValueError:
            return self.fail(400, "Недопустимое имя файла")
        target = UPLOAD_DIR / name
        if target.exists():
            stem, suffix = target.stem, target.suffix
            index = 2
            while target.exists():
                target = UPLOAD_DIR / f"{stem} ({index}){suffix}"
                index += 1

        temp_path = None
        written = 0
        pending = prefix[header_end + 4:]
        try:
            with tempfile.NamedTemporaryFile(prefix=".upload-", dir=UPLOAD_DIR, delete=False) as temp:
                temp_path = Path(temp.name)
                found_end = False
                while True:
                    if remaining:
                        pending += take(1024 * 1024)
                    boundary_at = pending.find(marker)
                    if boundary_at >= 0:
                        chunk = pending[:boundary_at]
                        if chunk:
                            temp.write(chunk)
                            written += len(chunk)
                        found_end = True
                        break
                    keep = len(marker) + 4
                    if len(pending) > keep:
                        chunk, pending = pending[:-keep], pending[-keep:]
                        temp.write(chunk)
                        written += len(chunk)
                        if written > MAX_UPLOAD:
                            return self.fail(413, "Размер файла превышает лимит")
                    if not remaining:
                        break
                if not found_end:
                    return self.fail(400, "Некорректное завершение загрузки")
                if written > MAX_UPLOAD:
                    return self.fail(413, "Размер файла превышает лимит")
            os.replace(temp_path, target)
            temp_path = None
            return self.send_json(200, {"ok": True, "name": target.name, "size": written})
        finally:
            if temp_path is not None:
                try:
                    temp_path.unlink(missing_ok=True)
                except OSError:
                    pass



class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def local_addresses() -> list[str]:
    values: set[str] = set()
    try:
        for item in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            values.add(item[4][0])
    except OSError:
        pass
    return sorted(values)


def main() -> None:
    server = Server((BIND, PORT), Handler)
    print(f"\n{APP_NAME} {VERSION}")
    print(f"PIN: {PIN}")
    print(f"Папка файлов: {UPLOAD_DIR}")
    print(f"Сервер: http://{BIND}:{PORT}")
    if BIND == "0.0.0.0":
        for address in local_addresses():
            print(f"Откройте в приложении: http://{address}:{PORT}")
    print("Не открывайте этот порт в интернет. Для доступа извне используйте VPN.\n")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nОстановка сервера")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
