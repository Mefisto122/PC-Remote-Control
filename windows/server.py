#!/usr/bin/env python3
"""PC Remote Control 3.0 - Windows server.

Server half of the PC Remote Control ecosystem (Android APK + Windows EXE).
Works over a home LAN directly and over the internet through the project's own
relay (relay/relay_server.py) using an outbound tunnel - no port forwarding and
no third-party remote-control apps are required. The API is allow-listed:
mouse, keyboard, media, power, files, clipboard, diagnostics. It never executes
arbitrary shell commands.

Security model:
  * HTTPS with a self-signed certificate generated on first start (TLS 1.2+).
  * PIN login -> short-lived session token (sliding TTL) + persistent device
    token (stored hashed) for automatic reconnection.
  * Brute-force protection per IP.
  * File access is limited to the upload/download folder.
"""
from __future__ import annotations

import argparse
import datetime
import hashlib
import hmac
import io
import ipaddress
import json
import mimetypes
import os
import re
import secrets
import select
import socket
import ssl
import subprocess
import sys
import tempfile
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

try:
    import pyperclip
except ImportError:  # pragma: no cover
    pyperclip = None

try:
    import psutil
except ImportError:  # pragma: no cover
    psutil = None

try:
    from PIL import Image, ImageGrab
except ImportError:  # pragma: no cover
    Image = None
    ImageGrab = None

APP_NAME = "PC Remote Control"
VERSION = "3.2.0"
SESSION_TTL = 12 * 60 * 60
MAX_SESSIONS = 8
PIN_MAX_ATTEMPTS = 10
PIN_WINDOW = 60.0

pyautogui.PAUSE = 0.0
pyautogui.FAILSAFE = False

# --------------------------------------------------------------------------
# Configuration
# --------------------------------------------------------------------------

DEFAULT_CONFIG = {
    "port": 8765,
    "bind": "0.0.0.0",
    "pin": "",
    "tls": True,
    "max_upload_mb": 512,
    "shutdown_delay": 15,
    "server_name": "",
    "relay_host": "",
    "relay_port": 9443,
    "relay_room": "",
    "relay_secret": "",
    "relay_local_host": "",
    "relay_insecure": False,
}


def config_dir() -> Path:
    override = os.environ.get("PCREMOTE_CONFIG_DIR")
    if override:
        return Path(override).expanduser()
    if os.name == "nt":
        return Path(os.environ.get("APPDATA") or str(Path.home())) / "PCRemote"
    return Path.home() / ".config" / "pcremote"


CONFIG_DIR = config_dir()
CONFIG_FILE = CONFIG_DIR / "config.json"
PAIRED_FILE = CONFIG_DIR / "paired.json"
CERT_FILE = CONFIG_DIR / "cert.pem"
KEY_FILE = CONFIG_DIR / "key.pem"
INFO_FILE = CONFIG_DIR / "server-info.txt"


def _atomic_write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(text, encoding="utf-8")
    os.replace(tmp, path)


def load_config() -> dict:
    cfg = dict(DEFAULT_CONFIG)
    try:
        if CONFIG_FILE.exists():
            stored = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
            if isinstance(stored, dict):
                cfg.update(stored)
    except Exception as exc:  # corrupted config must not brick the server
        print(f"Предупреждение: не удалось прочитать {CONFIG_FILE}: {exc}")
    if not cfg.get("pin"):
        cfg["pin"] = f"{secrets.randbelow(1_000_000):06d}"
    if not cfg.get("server_name"):
        cfg["server_name"] = socket.gethostname()
    return cfg


CFG = load_config()
PIN = str(os.environ.get("PCREMOTE_PIN", CFG.get("pin", ""))).strip()
if not PIN.isdigit() or not (6 <= len(PIN) <= 12):
    raise SystemExit("PIN должен содержать от 6 до 12 цифр.")
CFG["pin"] = PIN
BIND = os.environ.get("PCREMOTE_BIND", str(CFG.get("bind", "0.0.0.0")))
PORT = int(os.environ.get("PCREMOTE_PORT", str(CFG.get("port", 8765))))
USE_TLS = os.environ.get("PCREMOTE_TLS", "1" if CFG.get("tls", True) else "0").lower() not in ("0", "false", "no", "off")
UPLOAD_DIR = Path(
    os.environ.get("PCREMOTE_UPLOAD_DIR", str(Path.home() / "Downloads" / "PCRemote"))
).expanduser()
MAX_UPLOAD = max(1, int(os.environ.get("PCREMOTE_MAX_UPLOAD_MB", str(CFG.get("max_upload_mb", 512))))) * 1024 * 1024
SHUTDOWN_DELAY = max(0, int(CFG.get("shutdown_delay", 15)))
SERVER_NAME = str(CFG.get("server_name", socket.gethostname()))

# Own relay tunnel (internet access without port forwarding).
RELAY_HOST = str(os.environ.get("PCREMOTE_RELAY_HOST", CFG.get("relay_host", ""))).strip()
RELAY_PORT = int(os.environ.get("PCREMOTE_RELAY_PORT", str(CFG.get("relay_port", 9443))))
RELAY_ROOM = str(os.environ.get("PCREMOTE_RELAY_ROOM", CFG.get("relay_room", ""))).strip()
RELAY_SECRET = str(os.environ.get("PCREMOTE_RELAY_SECRET", CFG.get("relay_secret", ""))).strip()
RELAY_LOCAL_HOST = str(os.environ.get("PCREMOTE_RELAY_LOCAL", CFG.get("relay_local_host", ""))).strip()
RELAY_INSECURE = str(os.environ.get("PCREMOTE_RELAY_INSECURE", "1" if CFG.get("relay_insecure", False) else "0")).lower() in ("1", "true", "yes")
_relay_env = os.environ.get("PCREMOTE_RELAY", "").strip()
if _relay_env:
    # Format: host:port:room:secret
    parts = _relay_env.split(":")
    if len(parts) >= 2:
        RELAY_HOST = parts[0]
        try:
            RELAY_PORT = int(parts[1])
        except ValueError:
            pass
        if len(parts) >= 3:
            RELAY_ROOM = parts[2]
        if len(parts) >= 4:
            RELAY_SECRET = ":".join(parts[3:])
if RELAY_HOST:
    if not RELAY_ROOM:
        RELAY_ROOM = secrets.token_hex(4).upper()
    if not RELAY_SECRET:
        RELAY_SECRET = secrets.token_urlsafe(18)
    CFG["relay_host"] = RELAY_HOST
    CFG["relay_port"] = RELAY_PORT
    CFG["relay_room"] = RELAY_ROOM
    CFG["relay_secret"] = RELAY_SECRET
    if not RELAY_LOCAL_HOST:
        RELAY_LOCAL_HOST = RELAY_HOST
    CFG["relay_local_host"] = RELAY_LOCAL_HOST

try:
    UPLOAD_DIR.mkdir(parents=True, exist_ok=True)
except OSError as exc:
    raise SystemExit(f"Не удалось создать папку файлов {UPLOAD_DIR}: {exc}")

# --------------------------------------------------------------------------
# State
# --------------------------------------------------------------------------

_sessions: dict[str, dict] = {}          # token -> {"expires": float, "device_id": str}
_paired: dict[str, dict] = {}            # device_id -> {"hash": str, "name": str, ...}
_failed: dict[str, deque[float]] = defaultdict(deque)
_lock = threading.RLock()
FINGERPRINT_SHORT = ""
FINGERPRINT_FULL = ""


def now() -> float:
    return time.time()


def _beep() -> None:
    try:
        import winsound
        winsound.MessageBeep()
    except Exception:
        pass


def purge_sessions() -> None:
    timestamp = now()
    for token, meta in list(_sessions.items()):
        if meta["expires"] <= timestamp:
            _sessions.pop(token, None)


def _load_paired() -> None:
    global _paired
    try:
        if PAIRED_FILE.exists():
            data = json.loads(PAIRED_FILE.read_text(encoding="utf-8"))
            devices = data.get("devices") if isinstance(data, dict) else None
            if isinstance(devices, dict):
                _paired = {str(k): dict(v) for k, v in devices.items() if isinstance(v, dict)}
    except Exception:
        _paired = {}


def _save_paired() -> None:
    _atomic_write(PAIRED_FILE, json.dumps({"devices": _paired}, ensure_ascii=False, indent=2))


def _hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _check_rate(ip: str) -> bool:
    """Returns False when the IP is temporarily blocked."""
    attempts = _failed[ip]
    cutoff = now() - PIN_WINDOW
    while attempts and attempts[0] < cutoff:
        attempts.popleft()
    return len(attempts) < PIN_MAX_ATTEMPTS


def _note_failure(ip: str) -> None:
    _failed[ip].append(now())


def create_session(ip: str, pin: str, device_id: str, device_name: str) -> tuple[str | None, str | None, str]:
    """Verify PIN and issue (session_token, device_token, device_id)."""
    with _lock:
        if not _check_rate(ip):
            return None, None, "rate"
        if not hmac.compare_digest(pin.encode("utf-8"), PIN.encode("utf-8")):
            _note_failure(ip)
            return None, None, "pin"
        _failed[ip].clear()
        purge_sessions()
        if len(_sessions) >= MAX_SESSIONS:
            oldest = min(_sessions, key=lambda t: _sessions[t]["expires"])
            _sessions.pop(oldest, None)
        session_token = secrets.token_urlsafe(32)
        device_token = secrets.token_urlsafe(32)
        _sessions[session_token] = {"expires": now() + SESSION_TTL, "device_id": device_id}
        _paired[device_id] = {
            "hash": _hash_token(device_token),
            "name": device_name[:64] or "Android",
            "created": int(now()),
            "last_seen": int(now()),
        }
        _save_paired()
        print(f"[{time.strftime('%H:%M:%S')}] Новое устройство подключено: {_paired[device_id]['name']} ({ip})")
        _beep()
        return session_token, device_token, device_id


def refresh_session(device_id: str, device_token: str) -> tuple[str | None, str | None]:
    """Issue a new session token (and rotate the device token) without PIN."""
    with _lock:
        device = _paired.get(device_id)
        if not device or not device_token:
            return None, None
        if not hmac.compare_digest(_hash_token(device_token), str(device.get("hash", ""))):
            return None, None
        purge_sessions()
        if len(_sessions) >= MAX_SESSIONS:
            oldest = min(_sessions, key=lambda t: _sessions[t]["expires"])
            _sessions.pop(oldest, None)
        session_token = secrets.token_urlsafe(32)
        new_device_token = secrets.token_urlsafe(32)
        _sessions[session_token] = {"expires": now() + SESSION_TTL, "device_id": device_id}
        device["hash"] = _hash_token(new_device_token)
        device["last_seen"] = int(now())
        _save_paired()
        return session_token, new_device_token


def valid_session(token: str) -> bool:
    with _lock:
        purge_sessions()
        meta = _sessions.get(token)
        if meta is None:
            return False
        meta["expires"] = now() + SESSION_TTL
        device_id = meta.get("device_id")
        if device_id in _paired:
            _paired[device_id]["last_seen"] = int(now())
        return True


# --------------------------------------------------------------------------
# TLS certificate
# --------------------------------------------------------------------------


def local_addresses() -> list[str]:
    values: set[str] = set()
    try:
        for item in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            values.add(item[4][0])
    except OSError:
        pass
    try:
        # Address used for the default route (works even without DNS).
        probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            probe.connect(("10.255.255.255", 1))
            values.add(probe.getsockname()[0])
        finally:
            probe.close()
    except OSError:
        pass
    values.discard("0.0.0.0")
    values.discard("127.0.0.1")
    return sorted(values)


def cert_short_code(fingerprint_hex: str) -> str:
    raw = fingerprint_hex.upper()[:16]
    return "-".join(raw[i:i + 4] for i in range(0, len(raw), 4))


def ensure_certificate() -> bool:
    """Generate a self-signed certificate on first run. Returns True on success."""
    global FINGERPRINT_FULL, FINGERPRINT_SHORT
    cert_path = Path(os.environ.get("PCREMOTE_CERT", str(CERT_FILE)))
    key_path = Path(os.environ.get("PCREMOTE_KEY", str(KEY_FILE)))
    try:
        if not (cert_path.exists() and key_path.exists()):
            from cryptography import x509
            from cryptography.hazmat.primitives import hashes, serialization
            from cryptography.hazmat.primitives.asymmetric import rsa
            from cryptography.x509.oid import NameOID

            key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
            subject = issuer = x509.Name([
                x509.NameAttribute(NameOID.COMMON_NAME, "PC Remote Control"),
                x509.NameAttribute(NameOID.ORGANIZATION_NAME, "PC Remote Control"),
            ])
            san: list = [x509.DNSName(SERVER_NAME), x509.DNSName("localhost"), x509.IPAddress(ipaddress.ip_address("127.0.0.1"))]
            for address in local_addresses():
                try:
                    san.append(x509.IPAddress(ipaddress.ip_address(address)))
                except ValueError:
                    pass
            moment = datetime.datetime.now(datetime.timezone.utc)
            cert = (
                x509.CertificateBuilder()
                .subject_name(subject)
                .issuer_name(issuer)
                .public_key(key.public_key())
                .serial_number(x509.random_serial_number())
                .not_valid_before(moment - datetime.timedelta(days=1))
                .not_valid_after(moment + datetime.timedelta(days=3650))
                .add_extension(x509.SubjectAlternativeName(san), critical=False)
                .add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
                .sign(key, hashes.SHA256())
            )
            cert_path.parent.mkdir(parents=True, exist_ok=True)
            cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
            key_path.write_bytes(
                key.private_bytes(
                    serialization.Encoding.PEM,
                    serialization.PrivateFormat.TraditionalOpenSSL,
                    serialization.NoEncryption(),
                )
            )
            try:
                os.chmod(key_path, 0o600)
            except OSError:
                pass
        der = ssl.PEM_cert_to_DER_cert(cert_path.read_text(encoding="ascii"))
        FINGERPRINT_FULL = hashlib.sha256(der).hexdigest()
        FINGERPRINT_SHORT = cert_short_code(FINGERPRINT_FULL)
        return True
    except Exception as exc:
        print(f"Предупреждение: не удалось подготовить TLS-сертификат: {exc}")
        return False


def build_ssl_context() -> ssl.SSLContext | None:
    if not USE_TLS:
        return None
    if not ensure_certificate():
        return None
    cert_path = Path(os.environ.get("PCREMOTE_CERT", str(CERT_FILE)))
    key_path = Path(os.environ.get("PCREMOTE_KEY", str(KEY_FILE)))
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(certfile=str(cert_path), keyfile=str(key_path))
    return context


# --------------------------------------------------------------------------
# Input / actions
# --------------------------------------------------------------------------

KEYS = {
    "enter", "esc", "tab", "backspace", "delete", "space", "home", "end", "pageup", "pagedown",
    "up", "down", "left", "right", "insert", "pause", "printscreen", "capslock", "numlock",
    "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12",
    "playpause", "nexttrack", "prevtrack", "stop", "volumeup", "volumedown", "volumemute",
}
MODIFIERS = {"ctrl", "alt", "shift", "win"}
COMBINATIONS = {
    "alt+tab": ("alt", "tab"), "alt+f4": ("alt", "f4"), "ctrl+c": ("ctrl", "c"),
    "ctrl+v": ("ctrl", "v"), "ctrl+z": ("ctrl", "z"), "ctrl+a": ("ctrl", "a"),
    "ctrl+x": ("ctrl", "x"), "ctrl+s": ("ctrl", "s"), "win+d": ("win", "d"),
    "win+e": ("win", "e"), "ctrl+shift+esc": ("ctrl", "shift", "esc"),
}


def _parse_combo(raw: str) -> tuple[str, ...] | None:
    """Validate a key or combination against the allow-list."""
    value = str(raw).lower().strip()
    if value in COMBINATIONS:
        return COMBINATIONS[value]
    parts = [part.strip() for part in value.split("+") if part.strip()]
    if not parts or len(parts) > 5:
        return None
    if len(parts) == 1:
        key = parts[0]
        if key in KEYS or (len(key) == 1 and key.isalnum()):
            return (key,)
        return None
    *mods, key = parts
    if any(mod not in MODIFIERS for mod in mods):
        return None
    if len(set(mods)) != len(mods):
        return None
    if not (key in KEYS or (len(key) == 1 and key.isalnum())):
        return None
    return tuple(mods + [key])


def perform_key(raw: str) -> None:
    combo = _parse_combo(raw)
    if combo is None:
        raise ValueError("key is not allowed")
    if len(combo) == 1:
        pyautogui.press(combo[0])
    else:
        pyautogui.hotkey(*combo)


def paste_text(text: str) -> None:
    """Paste Unicode text (incl. Russian) via the clipboard, with an ASCII fallback."""
    if not text:
        return
    if pyperclip is not None:
        old = None
        try:
            old = pyperclip.paste()
        except Exception:
            old = None
        try:
            pyperclip.copy(text)
            time.sleep(0.03)
            pyautogui.hotkey("ctrl", "v")
            time.sleep(0.12)
            if isinstance(old, str):
                try:
                    if pyperclip.paste() == text:
                        pyperclip.copy(old)
                except Exception:
                    pass
            return
        except Exception:
            pass
    try:
        pyautogui.write(text, interval=0.005)
    except Exception as exc:
        raise ValueError("Не удалось ввести текст") from exc


def _require_windows() -> None:
    if os.name != "nt":
        raise RuntimeError("действие доступно только в Windows")


def perform_action(action: str) -> None:
    action = str(action).lower().strip()
    if action == "click":
        pyautogui.click()
    elif action == "doubleclick":
        pyautogui.doubleClick()
    elif action == "rightclick":
        pyautogui.click(button="right")
    elif action == "middleclick":
        pyautogui.click(button="middle")
    elif action == "mousedown":
        pyautogui.mouseDown()
    elif action == "mouseup":
        pyautogui.mouseUp()
    elif action == "scrollup":
        pyautogui.scroll(5)
    elif action == "scrolldown":
        pyautogui.scroll(-5)
    elif action in ("volumeup", "volumedown", "volumemute", "playpause", "nexttrack", "prevtrack", "stop"):
        pyautogui.press(action)
    elif action == "lock":
        _require_windows()
        subprocess.Popen(["rundll32.exe", "user32.dll,LockWorkStation"], close_fds=True)
    elif action == "sleep":
        _require_windows()
        subprocess.Popen(["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"], close_fds=True)
    elif action == "hibernate":
        _require_windows()
        subprocess.Popen(["shutdown", "/h"], close_fds=True)
    elif action == "shutdown":
        _require_windows()
        subprocess.Popen(["shutdown", "/s", "/t", str(SHUTDOWN_DELAY)], close_fds=True)
    elif action == "restart":
        _require_windows()
        subprocess.Popen(["shutdown", "/r", "/t", str(SHUTDOWN_DELAY)], close_fds=True)
    elif action == "cancel_shutdown":
        _require_windows()
        subprocess.Popen(["shutdown", "/a"], close_fds=True)
    else:
        raise ValueError("action is not allowed")


# --------------------------------------------------------------------------
# Files, clipboard, stats
# --------------------------------------------------------------------------

_WINDOWS_RESERVED = {"CON", "PRN", "AUX", "NUL", *(f"COM{i}" for i in range(1, 10)), *(f"LPT{i}" for i in range(1, 10))}


def safe_filename(raw: str) -> str:
    text = unquote(raw or "")
    name = re.split(r"[\\/]", text)[-1]
    name = re.sub(r"[\x00-\x1f\x7f]", "", name).strip().strip(".")
    name = re.sub(r'[<>:"|?*]', "_", name)
    if not name or name in {".", ".."}:
        raise ValueError("bad filename")
    if Path(name).stem.upper() in _WINDOWS_RESERVED:
        name = "_" + name
    return name[:180]


def safe_path(raw: str) -> Path:
    base = UPLOAD_DIR.resolve()
    candidate = (UPLOAD_DIR / safe_filename(raw)).resolve()
    if candidate.parent != base:
        raise ValueError("bad path")
    return candidate


def json_body(handler: BaseHTTPRequestHandler, max_bytes: int = 64 * 1024) -> dict:
    try:
        length = int(handler.headers.get("Content-Length", "0"))
    except ValueError as exc:
        raise ValueError("bad body size") from exc
    if length <= 0 or length > max_bytes:
        raise ValueError("bad body size")
    raw = handler.rfile.read(length)
    data = json.loads(raw.decode("utf-8"))
    if not isinstance(data, dict):
        raise ValueError("object expected")
    return data


def read_clipboard() -> str:
    if pyperclip is None:
        raise RuntimeError("pyperclip не установлен")
    try:
        value = pyperclip.paste()
    except Exception as exc:
        raise RuntimeError("Буфер обмена недоступен") from exc
    return value if isinstance(value, str) else ""


def write_clipboard(text: str) -> None:
    if pyperclip is None:
        raise RuntimeError("pyperclip не установлен")
    try:
        pyperclip.copy(text)
    except Exception as exc:
        raise RuntimeError("Буфер обмена недоступен") from exc


def system_stats() -> dict:
    result: dict = {
        "hostname": SERVER_NAME,
        "os": f"{sys.platform} {os.environ.get('OS', '')}".strip(),
        "cpu_count": os.cpu_count(),
        "cpu_percent": None,
        "mem_total": None,
        "mem_used": None,
        "mem_percent": None,
        "uptime": None,
        "battery_percent": None,
        "battery_plugged": None,
        "cpu_temp": None,
        "disk_total": None,
        "disk_free": None,
    }
    if psutil is not None:
        try:
            result["cpu_percent"] = round(psutil.cpu_percent(interval=None), 1)
            mem = psutil.virtual_memory()
            result["mem_total"] = int(mem.total)
            result["mem_used"] = int(mem.total - mem.available)
            result["mem_percent"] = round(mem.percent, 1)
            result["uptime"] = int(max(0, now() - psutil.boot_time()))
            try:
                battery = psutil.sensors_battery()
                if battery is not None:
                    result["battery_percent"] = round(float(battery.percent), 0)
                    result["battery_plugged"] = bool(battery.power_plugged)
            except Exception:
                pass
            try:
                temps = psutil.sensors_temperatures() if hasattr(psutil, "sensors_temperatures") else {}
                for entries in (temps or {}).values():
                    for entry in entries:
                        if getattr(entry, "current", None):
                            result["cpu_temp"] = round(float(entry.current), 1)
                            break
                    if result["cpu_temp"] is not None:
                        break
            except Exception:
                pass
            try:
                root = os.environ.get("SystemDrive", "C:") + os.sep
                usage = psutil.disk_usage(root)
                result["disk_total"] = int(usage.total)
                result["disk_free"] = int(usage.free)
            except Exception:
                pass
        except Exception:
            pass
    return result


# --------------------------------------------------------------------------
# HTTP handler
# --------------------------------------------------------------------------


class Handler(BaseHTTPRequestHandler):
    server_version = "PCRemote/3.0"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args: object) -> None:
        # Never log PINs, bearer tokens or uploaded filenames.
        sys.stdout.write(f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {self.client_address[0]} {fmt % args}\n")
        sys.stdout.flush()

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
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
            self.close_connection = True

    def fail(self, status: int, message: str) -> None:
        # Error responses may be sent before the request body was consumed.
        self.close_connection = True
        self.send_json(status, {"ok": False, "error": message})

    def bearer_token(self) -> str:
        raw = self.headers.get("Authorization", "")
        return raw[7:].strip() if raw.lower().startswith("bearer ") else ""

    def require_session(self) -> bool:
        token = self.bearer_token()
        if not token or not valid_session(token):
            self.fail(HTTPStatus.UNAUTHORIZED, "Сначала подключитесь по PIN")
            return False
        return True

    def client_ip(self) -> str:
        return self.client_address[0] if self.client_address else "unknown"

    # -- GET ---------------------------------------------------------------

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        try:
            if parsed.path == "/health":
                return self.send_json(200, {
                    "ok": True,
                    "name": APP_NAME,
                    "version": VERSION,
                    "tls": bool(USE_TLS and FINGERPRINT_SHORT),
                    "hostname": SERVER_NAME,
                    "fingerprint": FINGERPRINT_SHORT,
                    "time": int(now()),
                })
            if parsed.path == "/":
                return self.send_json(200, {
                    "ok": True, "name": APP_NAME, "version": VERSION,
                    "message": "Откройте приложение PC Remote Control на телефоне.",
                })
            if not self.require_session():
                return
            if parsed.path == "/api/info":
                return self.send_json(200, {
                    "ok": True, "name": APP_NAME, "version": VERSION, "hostname": SERVER_NAME,
                    "tls": bool(USE_TLS and FINGERPRINT_SHORT), "fingerprint": FINGERPRINT_SHORT,
                    "upload_dir": str(UPLOAD_DIR), "max_upload_mb": MAX_UPLOAD // (1024 * 1024),
                    "shutdown_delay": SHUTDOWN_DELAY,
                })
            if parsed.path == "/api/stats":
                return self.send_json(200, {"ok": True, "stats": system_stats()})
            if parsed.path == "/api/clipboard":
                return self.send_json(200, {"ok": True, "text": read_clipboard()[:100_000]})
            if parsed.path == "/api/files":
                files = []
                for item in sorted(UPLOAD_DIR.iterdir(), key=lambda p: p.stat().st_mtime, reverse=True):
                    if item.is_file() and not item.name.startswith(".upload-"):
                        stat = item.stat()
                        files.append({"name": item.name, "size": stat.st_size, "modified": int(stat.st_mtime)})
                return self.send_json(200, {"ok": True, "files": files})
            if parsed.path == "/api/screen":
                return self.send_screen(parsed)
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
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                try:
                    with path.open("rb") as source:
                        while chunk := source.read(1024 * 1024):
                            self.wfile.write(chunk)
                except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
                    self.close_connection = True
                return
            self.fail(404, "Маршрут не найден")
        except (ValueError, KeyError, TypeError) as exc:
            self.fail(400, str(exc) or "Некорректный запрос")
        except Exception as exc:
            self.fail(500, str(exc) or "Операция не выполнена")

    # -- POST --------------------------------------------------------------

    def do_POST(self) -> None:
        parsed = urlparse(self.path)
        try:
            if parsed.path == "/api/login":
                body = json_body(self)
                device_id = re.sub(r"[^A-Za-z0-9_-]", "", str(body.get("device_id", "")))[:64] or secrets.token_hex(8)
                device_name = re.sub(r"[\x00-\x1f\x7f]", "", str(body.get("device_name", "")))[:64]
                token, device_token, status = create_session(
                    self.client_ip(), str(body.get("pin", "")), device_id, device_name
                )
                if token is None:
                    code = 429 if status == "rate" else 401
                    return self.fail(code, "Слишком много попыток. Повторите через минуту." if status == "rate" else "Неверный PIN")
                return self.send_json(200, {
                    "ok": True, "token": token, "device_token": device_token, "device_id": device_id,
                    "expires_in": SESSION_TTL, "server_name": SERVER_NAME, "fingerprint": FINGERPRINT_SHORT,
                    "version": VERSION, "tls": bool(USE_TLS and FINGERPRINT_SHORT),
                })
            if parsed.path == "/api/refresh":
                body = json_body(self)
                token, device_token = refresh_session(str(body.get("device_id", "")), str(body.get("device_token", "")))
                if token is None:
                    return self.fail(401, "Устройство не авторизовано. Введите PIN.")
                return self.send_json(200, {"ok": True, "token": token, "device_token": device_token, "expires_in": SESSION_TTL})
            if not self.require_session():
                return
            if parsed.path == "/api/logout":
                with _lock:
                    _sessions.pop(self.bearer_token(), None)
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/move":
                body = json_body(self)
                dx = max(-300, min(300, int(body.get("dx", 0))))
                dy = max(-300, min(300, int(body.get("dy", 0))))
                pyautogui.moveRel(dx, dy, duration=0)
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/scroll":
                body = json_body(self)
                dy = max(-50, min(50, int(body.get("dy", 0))))
                if dy:
                    pyautogui.scroll(dy)
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/click_at":
                body = json_body(self)
                nx = max(0.0, min(1.0, float(body.get("x", 0.5))))
                ny = max(0.0, min(1.0, float(body.get("y", 0.5))))
                button = str(body.get("button", "left")).lower()
                if button not in ("left", "right", "middle"):
                    raise ValueError("bad button")
                count = 2 if int(body.get("count", 1)) >= 2 else 1
                width, height = pyautogui.size()
                x = int(nx * (width - 1))
                y = int(ny * (height - 1))
                pyautogui.click(x, y, button=button, clicks=count, interval=0.06 if count > 1 else 0)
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
            if parsed.path == "/api/clipboard":
                body = json_body(self, 256 * 1024)
                text = str(body.get("text", ""))
                if len(text) > 100_000:
                    return self.fail(413, "Текст слишком длинный")
                write_clipboard(text)
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/upload":
                return self.receive_upload()
            self.fail(404, "Маршрут не найден")
        except (ValueError, KeyError, TypeError) as exc:
            self.fail(400, str(exc) or "Некорректный запрос")
        except Exception as exc:
            self.fail(500, str(exc) or "Операция не выполнена")

    # -- DELETE ------------------------------------------------------------

    def do_DELETE(self) -> None:
        parsed = urlparse(self.path)
        try:
            if not self.require_session():
                return
            if parsed.path == "/api/files":
                try:
                    path = safe_path(parse_qs(parsed.query).get("name", [""])[0])
                except ValueError:
                    return self.fail(400, "Недопустимое имя файла")
                if not path.is_file():
                    return self.fail(404, "Файл не найден")
                path.unlink()
                return self.send_json(200, {"ok": True})
            self.fail(404, "Маршрут не найден")
        except (ValueError, KeyError, TypeError) as exc:
            self.fail(400, str(exc) or "Некорректный запрос")
        except Exception as exc:
            self.fail(500, str(exc) or "Операция не выполнена")

    # -- screen capture ------------------------------------------------------

    def send_screen(self, parsed) -> None:
        """Return the current desktop as a JPEG frame (for the Android screen tab)."""
        if ImageGrab is None or Image is None:
            return self.fail(500, "Захват экрана недоступен: не установлен Pillow")
        try:
            qs = parse_qs(parsed.query)
            quality = max(20, min(90, int(qs.get("quality", ["55"])[0])))
            max_width = max(320, min(2560, int(qs.get("max_width", ["1280"])[0])))
        except ValueError:
            quality, max_width = 55, 1280
        try:
            image = ImageGrab.grab()
            if image.width > max_width:
                ratio = max_width / float(image.width)
                image = image.resize((max_width, max(1, int(image.height * ratio))), Image.BILINEAR)
            buffer = io.BytesIO()
            image.save(buffer, "JPEG", quality=quality)
            data = buffer.getvalue()
        except Exception as exc:
            return self.fail(500, "Не удалось захватить экран: " + str(exc))
        self.send_response(200)
        self.send_header("Content-Type", "image/jpeg")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
            self.close_connection = True

    # -- upload ------------------------------------------------------------

    def receive_upload(self) -> None:
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return self.fail(400, "Некорректный Content-Length")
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
        filename_match = re.search(r"filename=(?:\"([^\"]*)\"|([^;\r\n]+))", header_text, re.I)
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


# --------------------------------------------------------------------------
# Server
# --------------------------------------------------------------------------


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, address, handler, ssl_context: ssl.SSLContext | None = None):
        self.ssl_context = ssl_context
        super().__init__(address, handler)

    def process_request_thread(self, request, client_address) -> None:
        if self.ssl_context is not None:
            try:
                request.settimeout(20)
                request = self.ssl_context.wrap_socket(request, server_side=True)
            except (ssl.SSLError, OSError):
                try:
                    request.close()
                except OSError:
                    pass
                return
        try:
            request.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass
        super().process_request_thread(request, client_address)

    def handle_error(self, request, client_address) -> None:
        exc = sys.exc_info()[1]
        if isinstance(exc, (ssl.SSLError, ConnectionResetError, BrokenPipeError, TimeoutError, OSError)):
            return
        super().handle_error(request, client_address)


def _pipe_sockets(a: socket.socket, b: socket.socket) -> None:
    """Copy bytes in both directions until one side closes."""
    def copy(src: socket.socket, dst: socket.socket) -> None:
        try:
            while True:
                data = src.recv(65536)
                if not data:
                    break
                dst.sendall(data)
        except OSError:
            pass
        finally:
            try:
                dst.shutdown(socket.SHUT_WR)
            except OSError:
                pass
    worker = threading.Thread(target=copy, args=(a, b), daemon=True)
    worker.start()
    copy(b, a)
    worker.join(timeout=3)
    for sock in (a, b):
        try:
            sock.close()
        except OSError:
            pass


class RelayTunnel:
    """Outbound tunnel pool to our own relay server (no port forwarding needed).

    Each worker keeps a TLS connection to the relay registered under the room
    code. When the Android app connects to the relay, the relay pairs it with
    one idle worker, which pipes the bytes to the local HTTPS server. The
    Android<->Windows TLS session stays end-to-end; the relay only sees
    encrypted traffic.
    """

    def __init__(self, host: str, port: int, room: str, secret: str, local_port: int,
                 insecure: bool = False, workers: int = 8):
        self.host = host
        self.port = port
        self.room = room
        self.secret = secret
        self.local_port = local_port
        self.insecure = insecure
        self.workers = workers
        self.stop_event = threading.Event()

    def start(self) -> None:
        for index in range(self.workers):
            threading.Thread(target=self._worker, name=f"relay-{index}", daemon=True).start()

    def stop(self) -> None:
        self.stop_event.set()

    def _connect_relay(self) -> ssl.SSLSocket:
        context = ssl._create_unverified_context() if self.insecure else ssl.create_default_context()
        raw = socket.create_connection((self.host, self.port), timeout=15)
        try:
            return context.wrap_socket(raw, server_hostname=self.host)
        except ssl.SSLCertVerificationError:
            # The tunnel payload is already end-to-end encrypted and pinned by
            # the Android app, so an unverified relay certificate is acceptable.
            raw.close()
            raw = socket.create_connection((self.host, self.port), timeout=15)
            return ssl._create_unverified_context().wrap_socket(raw, server_hostname=self.host)

    def _worker(self) -> None:
        while not self.stop_event.is_set():
            relay = None
            local = None
            try:
                relay = self._connect_relay()
                relay.sendall(f"PCREMOTE-RELAY 1 host {self.room} {self.secret}\n".encode("utf-8"))
                relay.settimeout(None)
                line = b""
                while not line.endswith(b"\n") and len(line) < 256:
                    chunk = relay.recv(1)
                    if not chunk:
                        break
                    line += chunk
                if line.strip() != b"OK":
                    raise RuntimeError("relay rejected the host connection")
                local = socket.create_connection(("127.0.0.1", self.local_port), timeout=15)
                local.settimeout(None)
                _pipe_sockets(relay, local)
                relay = None
                local = None
            except Exception:
                pass
            finally:
                for sock in (relay, local):
                    if sock is not None:
                        try:
                            sock.close()
                        except OSError:
                            pass
            if not self.stop_event.is_set():
                time.sleep(1.0)


def write_info_file(scheme: str) -> str:
    addresses = local_addresses()
    lines = [
        f"{APP_NAME} {VERSION}",
        f"Имя компьютера: {SERVER_NAME}",
        f"PIN: {PIN}",
        f"Код безопасности (отпечаток сертификата): {FINGERPRINT_SHORT or 'нет (HTTP)'}",
        "Адреса для приложения (локальная сеть):",
    ]
    for address in addresses:
        lines.append(f"  {scheme}://{address}:{PORT}")
    lines.append(f"  {scheme}://{SERVER_NAME}:{PORT} (если имя компьютера разрешается в сети)")
    if RELAY_HOST:
        lines.append("")
        lines.append("Доступ через интернет (встроенный релей PC Remote Control):")
        lines.append(f"  Код подключения: PCR1|{RELAY_HOST}|{RELAY_PORT}|{RELAY_ROOM}|{RELAY_SECRET}")
        lines.append(f"  Релей: {RELAY_HOST}:{RELAY_PORT}")
    lines.append(f"Папка файлов: {UPLOAD_DIR}")
    lines.append("")
    lines.append("Для доступа через интернет введите код подключения в приложении — порт наружу открывать не нужно.")
    text = "\n".join(lines) + "\n"
    try:
        _atomic_write(INFO_FILE, text)
    except OSError:
        pass
    return text


def main() -> None:
    global CFG, PIN
    parser = argparse.ArgumentParser(description=f"{APP_NAME} server {VERSION}")
    parser.add_argument("--reset-pairings", action="store_true", help="Забыть все сопряжённые устройства")
    parser.add_argument("--new-pin", action="store_true", help="Сгенерировать новый PIN")
    parser.add_argument("--no-tls", action="store_true", help="Запустить без HTTPS (не рекомендуется)")
    args = parser.parse_args()

    if args.new_pin:
        CFG["pin"] = PIN = f"{secrets.randbelow(1_000_000):06d}"
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
        print(f"Новый PIN: {PIN}")
    if args.reset_pairings:
        with _lock:
            _paired.clear()
            _save_paired()
        print("Все сопряжённые устройства забыты.")
    if args.new_pin or args.reset_pairings:
        return

    CFG["pin"] = PIN
    if not CONFIG_FILE.exists() or args.new_pin:
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
    _load_paired()

    ssl_context = None if args.no_tls else build_ssl_context()
    scheme = "https" if ssl_context is not None else "http"
    if ssl_context is None and USE_TLS and not args.no_tls:
        print("ВНИМАНИЕ: HTTPS недоступен, сервер работает по незашифрованному HTTP.")
        print("Установите зависимости: INSTALL.bat (нужен пакет cryptography).")

    server = Server((BIND, PORT), Handler, ssl_context)
    if RELAY_HOST:
        RelayTunnel(RELAY_LOCAL_HOST or RELAY_HOST, RELAY_PORT, RELAY_ROOM, RELAY_SECRET, PORT, RELAY_INSECURE).start()
        print(f"Встроенный туннель: релей {RELAY_HOST}:{RELAY_PORT}, комната {RELAY_ROOM}", flush=True)
    try:
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
    except OSError:
        pass
    if psutil is not None:
        try:
            psutil.cpu_percent(interval=None)  # prime the counter
        except Exception:
            pass
    text = write_info_file(scheme)
    print("\n" + text)
    print(f"Подробности также сохранены в: {INFO_FILE}\n")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nОстановка сервера")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
