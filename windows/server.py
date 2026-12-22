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
import base64
import ctypes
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
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import webbrowser
import zipfile
from collections import defaultdict, deque
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, quote_plus, unquote, urlparse

try:
    import ctypes.wintypes as wintypes
except Exception:  # pragma: no cover - non-Windows
    wintypes = None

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

try:
    import jarvis  # JARVIS 4.0: apps / monitors / windows / audio / media / files / system
except Exception:  # pragma: no cover
    jarvis = None

APP_NAME = "PC Remote Control"
VERSION = "9.3.1"
SESSION_TTL = 12 * 60 * 60
MAX_SESSIONS = 8
PIN_MAX_ATTEMPTS = 10
PIN_WINDOW = 60.0
AGENT_PORT = 8766
WEB_CLOUDFLARED_VERSION = "2026.12.2"
WEB_CLOUDFLARED_SHA256 = "6957105acaf646bd45a85f651057bde93738a7124dc41d6324f8abfe530a7264"
WEB_CLOUDFLARED_URL = (
    "https://github.com/cloudflare/cloudflared/releases/download/"
    f"{WEB_CLOUDFLARED_VERSION}/cloudflared-windows-amd64.exe"
)


def _arg_value(name: str) -> str:
    try:
        index = sys.argv.index(name)
        return sys.argv[index + 1] if index + 1 < len(sys.argv) else ""
    except ValueError:
        return ""


def _discover_user_config_dir() -> str:
    """Find the interactive user's config folder (used when running as SYSTEM on the logon screen)."""
    if os.name == "nt":
        candidates = []
        users_dir = Path(os.environ.get("SystemDrive", "C:") + "\\Users")
        try:
            for profile in users_dir.iterdir():
                cfg = profile / "AppData" / "Roaming" / "PCRemote" / "config.json"
                if cfg.is_file():
                    candidates.append(cfg)
        except OSError:
            pass
        if candidates:
            try:
                return str(max(candidates, key=lambda p: p.stat().st_mtime).parent)
            except OSError:
                return str(candidates[0].parent)
    return str(Path(os.environ.get("ProgramData", str(Path.home()))) / "PCRemote")


BOOT_SERVER = "--boot-server" in sys.argv
AGENT_MODE = "--unlock-agent" in sys.argv
TYPE_PASSWORD_MODE = "--type-password" in sys.argv
_early_config_dir = _arg_value("--config-dir")
if _early_config_dir:
    os.environ["PCREMOTE_CONFIG_DIR"] = _early_config_dir
elif BOOT_SERVER and not os.environ.get("PCREMOTE_CONFIG_DIR"):
    os.environ["PCREMOTE_CONFIG_DIR"] = _discover_user_config_dir()
PROGRAM_DATA_DIR = Path(
    os.environ.get("PCREMOTE_PROGRAM_DATA")
    or (Path(os.environ.get("ProgramData", str(Path.home()))) / "PCRemote")
)
AGENT_INFO_FILE = PROGRAM_DATA_DIR / "agent.json"
UNLOCK_FILE = PROGRAM_DATA_DIR / "unlock.dat"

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
    "auto_update": True,
    "update_interval_hours": 6,
    "update_repo": "Mefisto122/PC-Remote-Control",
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
if BOOT_SERVER and not os.environ.get("PCREMOTE_UPLOAD_DIR"):
    # Running as SYSTEM on the logon screen: use the real user's Downloads folder.
    try:
        if CONFIG_DIR.parent.name == "Roaming" and CONFIG_DIR.parent.parent.name == "AppData":
            UPLOAD_DIR = CONFIG_DIR.parent.parent.parent / "Downloads" / "PCRemote"
    except Exception:
        pass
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


def create_session(ip: str, pin: str, device_id: str, device_name: str,
                   remember_device: bool = True) -> tuple[str | None, str | None, str]:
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
        _sessions[session_token] = {
            "expires": now() + SESSION_TTL,
            "device_id": device_id if remember_device else "",
        }
        if remember_device:
            _paired[device_id] = {
                "hash": _hash_token(device_token),
                "name": device_name[:64] or "Android",
                "created": int(now()),
                "last_seen": int(now()),
            }
            _save_paired()
            print(f"[{time.strftime('%H:%M:%S')}] Новое устройство подключено: {_paired[device_id]['name']} ({ip})")
        else:
            device_token = ""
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
# Windows helpers: status, power, screensaver, DPAPI, Winlogon unlock
# --------------------------------------------------------------------------

_activity: deque[dict] = deque(maxlen=60)
_activity_lock = threading.Lock()
_ACTIVITY_FILE = CONFIG_DIR / "activity.jsonl"
_ACTIVITY_MAX_BYTES = 192 * 1024
_keep_awake_thread: threading.Thread | None = None
_keep_awake_stop: threading.Event | None = None


def _load_activity() -> None:
    """Restores the activity journal after a server restart (newest entries last in the file)."""
    try:
        if not _ACTIVITY_FILE.exists():
            return
        entries: list[dict] = []
        with _ACTIVITY_FILE.open("r", encoding="utf-8") as handle:
            for line in handle:
                line = line.strip()
                if not line:
                    continue
                try:
                    item = json.loads(line)
                except Exception:
                    continue
                if isinstance(item, dict) and item.get("text"):
                    entries.append({"time": int(item.get("time", 0)), "text": str(item.get("text", ""))[:1500],
                                    "ok": bool(item.get("ok", True))})
        with _activity_lock:
            _activity.clear()
            for item in reversed(entries[-_activity.maxlen:]):
                _activity.append(item)
    except Exception:
        pass


def _save_activity_entry(entry: dict) -> None:
    try:
        CONFIG_DIR.mkdir(parents=True, exist_ok=True)
        line = json.dumps(entry, ensure_ascii=False) + "\n"
        with _ACTIVITY_FILE.open("a", encoding="utf-8") as handle:
            handle.write(line)
        try:
            if _ACTIVITY_FILE.stat().st_size > _ACTIVITY_MAX_BYTES:
                with _activity_lock:
                    recent = list(_activity)
                tmp = _ACTIVITY_FILE.with_suffix(".jsonl.tmp")
                with tmp.open("w", encoding="utf-8") as handle:
                    for item in reversed(recent):
                        handle.write(json.dumps(item, ensure_ascii=False) + "\n")
                os.replace(tmp, _ACTIVITY_FILE)
        except OSError:
            pass
    except Exception:
        pass


def note_activity(text: str, ok: bool = True) -> None:
    """Remembers the last operations (in memory + on disk) so the phone can show what the PC is doing."""
    try:
        entry = {"time": int(now()), "text": str(text)[:1500], "ok": bool(ok)}
        with _activity_lock:
            _activity.appendleft(entry)
        _save_activity_entry(entry)
    except Exception:
        pass


def recent_activity(limit: int = 20) -> list[dict]:
    with _activity_lock:
        return list(_activity)[:limit]


_load_activity()


# --------------------------------------------------------------------------
# Auto-update (like an app store): checks GitHub Releases, downloads the
# Windows archive, verifies its SHA-256 digest and replaces the server files.
# --------------------------------------------------------------------------

UPDATE_REPO = os.environ.get("PCREMOTE_UPDATE_REPO", str(CFG.get("update_repo", "Mefisto122/PC-Remote-Control"))).strip()
AUTO_UPDATE = str(os.environ.get("PCREMOTE_AUTO_UPDATE", "1" if CFG.get("auto_update", True) else "0")).lower() not in ("0", "false", "no", "off")
UPDATE_INTERVAL_HOURS = max(1, int(CFG.get("update_interval_hours", 6)))
UPDATE_ASSET = "PC-Remote-Control-Windows.zip"
_update_lock = threading.Lock()


def _version_tuple(text: str) -> tuple:
    parts = []
    for piece in re.split(r"[.\-+]", str(text).lstrip("vV")):
        m = re.match(r"\d+", piece)
        parts.append(int(m.group()) if m else 0)
    while len(parts) < 3:
        parts.append(0)
    return tuple(parts)


def _github_token() -> str:
    """Token for reading a private repository's releases: config (DPAPI), env or local gh CLI."""
    blob = str(CFG.get("update_token_dpapi", "") or "")
    if blob:
        try:
            token = unprotect_secret(blob).strip()
            if token:
                return token
        except Exception:
            pass
    env = os.environ.get("PCREMOTE_UPDATE_TOKEN", "").strip()
    if env:
        return env
    candidates = []
    found = shutil.which("gh")
    if found:
        candidates.append(found)
    local = os.environ.get("LOCALAPPDATA", "")
    if local:
        candidates.append(str(Path(local) / "pcremote-toolchain" / "gh" / "bin" / "gh.exe"))
    for gh in candidates:
        if not gh or not Path(gh).exists():
            continue
        try:
            creation = getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
            proc = subprocess.run([gh, "auth", "token"], capture_output=True, text=True, timeout=10, creationflags=creation)
            token = (proc.stdout or "").strip()
            if token:
                return token
        except Exception:
            continue
    return ""


def _github_request(url: str, accept: str, timeout: int = 20):
    headers = {"Accept": accept, "User-Agent": "PCRemote/" + VERSION, "X-GitHub-Api-Version": "2022-11-28"}
    token = _github_token()
    if token:
        headers["Authorization"] = "Bearer " + token
    return urllib.request.Request(url, headers=headers)


def _latest_release() -> dict:
    req = _github_request(f"https://api.github.com/repos/{UPDATE_REPO}/releases/latest", "application/vnd.github+json")
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return json.loads(resp.read(1024 * 1024).decode("utf-8", "replace"))
    except urllib.error.HTTPError as err:
        if err.code == 404 and not _github_token():
            raise RuntimeError("репозиторий обновлений недоступен (нужен токен GitHub)")
        raise RuntimeError(f"GitHub ответил HTTP {err.code}")


def _release_asset(release: dict, name: str) -> dict | None:
    for asset in release.get("assets") or []:
        if isinstance(asset, dict) and asset.get("name") == name:
            return asset
    return None


APP_ASSET = "PCRemoteControl.apk"


def check_for_update() -> dict:
    """Asks GitHub for the latest release and compares it with the running version."""
    result = {"current": VERSION, "latest": "", "available": False, "url": "", "asset_url": "",
              "asset_name": UPDATE_ASSET, "digest": "", "auto_update": AUTO_UPDATE, "can_apply": False}
    release = _latest_release()
    tag = str(release.get("tag_name", "")).strip().lstrip("vV")
    result["latest"] = tag
    result["url"] = str(release.get("html_url", ""))
    asset = _release_asset(release, UPDATE_ASSET)
    if asset:
        result["asset_url"] = str(asset.get("url", ""))
        result["digest"] = str(asset.get("digest", "") or "")
    result["available"] = bool(tag) and _version_tuple(tag) > _version_tuple(VERSION)
    result["can_apply"] = bool(result["available"] and result["asset_url"] and getattr(sys, "frozen", False) and os.name == "nt")
    return result


def check_app_update(current_version: str = "") -> dict:
    """Latest Android APK from the GitHub release (the phone asks through the PC)."""
    release = _latest_release()
    tag = str(release.get("tag_name", "")).strip().lstrip("vV")
    asset = _release_asset(release, APP_ASSET)
    result = {"current": current_version, "latest": tag, "available": False, "size": 0, "digest": "",
              "url": str(release.get("html_url", ""))}
    if asset:
        result["size"] = int(asset.get("size", 0) or 0)
        result["digest"] = str(asset.get("digest", "") or "")
    if current_version and asset:
        result["available"] = bool(tag) and _version_tuple(tag) > _version_tuple(current_version)
    return result


def get_app_apk() -> Path:
    """Downloads (once) the latest release APK to the config folder and returns its path."""
    release = _latest_release()
    asset = _release_asset(release, APP_ASSET)
    if not asset or not asset.get("url"):
        raise RuntimeError("в последнем релизе нет APK")
    tag = re.sub(r"[^0-9A-Za-z._-]", "", str(release.get("tag_name", "")).strip().lstrip("vV")) or "latest"
    cache_dir = CONFIG_DIR / "app-update"
    cache_dir.mkdir(parents=True, exist_ok=True)
    target = cache_dir / f"PCRemoteControl-{tag}.apk"
    expected = str(asset.get("digest", "") or "").lower()
    expected_size = int(asset.get("size", 0) or 0)
    if target.exists():
        if not expected.startswith("sha256:") and (not expected_size or target.stat().st_size == expected_size):
            return target
        if expected.startswith("sha256:") and "sha256:" + hashlib.sha256(target.read_bytes()).hexdigest() == expected:
            return target
    req = _github_request(str(asset["url"]), "application/octet-stream", timeout=120)
    digest = hashlib.sha256()
    tmp = target.with_suffix(".apk.tmp")
    with urllib.request.urlopen(req, timeout=120) as resp, open(tmp, "wb") as out:
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)
            digest.update(chunk)
    if expected.startswith("sha256:") and expected != "sha256:" + digest.hexdigest():
        try:
            tmp.unlink()
        except OSError:
            pass
        raise RuntimeError("контрольная сумма APK не совпала")
    os.replace(tmp, target)
    for old in cache_dir.glob("PCRemoteControl-*.apk"):
        if old != target:
            try:
                old.unlink()
            except OSError:
                pass
    return target


def _download_update(info: dict) -> Path:
    """Downloads the release archive, verifies its SHA-256 digest and unpacks it into a staging folder."""
    url = str(info.get("asset_url", ""))
    if not url:
        raise RuntimeError("в релизе нет архива для Windows")
    safe_tag = re.sub(r"[^0-9A-Za-z._-]", "", str(info.get("latest", "")) or "new") or "new"
    staging = Path(tempfile.gettempdir()) / ("pcremote-update-" + safe_tag)
    if staging.exists():
        shutil.rmtree(staging, ignore_errors=True)
    staging.mkdir(parents=True, exist_ok=True)
    zip_path = staging / "update.zip"
    req = _github_request(url, "application/octet-stream", timeout=120)
    digest = hashlib.sha256()
    with urllib.request.urlopen(req, timeout=120) as resp, open(zip_path, "wb") as out:
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)
            digest.update(chunk)
    expected = str(info.get("digest", "") or "")
    if expected.startswith("sha256:") and expected[7:].lower() != digest.hexdigest():
        raise RuntimeError("контрольная сумма обновления не совпала")
    files_dir = staging / "files"
    files_dir.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(zip_path) as archive:
        for member in archive.infolist():
            name = member.filename.replace("\\", "/")
            if member.is_dir() or not name or name.startswith("/") or ".." in name.split("/") or ":" in name:
                continue
            target = files_dir / name
            target.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(member) as source, open(target, "wb") as out:
                shutil.copyfileobj(source, out)
    try:
        zip_path.unlink()
    except OSError:
        pass
    return files_dir


# Runs in a detached PowerShell after the server exits: stops the watchdog and the
# server, copies the new files over the install folder and starts START.bat again.
_UPDATE_PS = r"""$ErrorActionPreference = 'SilentlyContinue'
$install = '@INSTALL@'
$stage = '@STAGE@'
$log = Join-Path $stage 'apply.log'
function Log($m) { Add-Content -LiteralPath $log -Value ((Get-Date -Format 'HH:mm:ss') + ' ' + $m) -Encoding UTF8 }
Log ('start: install=' + $install)
Get-CimInstance Win32_Process | Where-Object { $_.Name -eq 'cmd.exe' -and $_.CommandLine -like ('*' + $install + '*') -and $_.CommandLine -match 'START\.bat' } | ForEach-Object { Log ('stop watchdog ' + $_.ProcessId); Stop-Process -Id $_.ProcessId -Force }
Start-Sleep -Milliseconds 600
Get-CimInstance Win32_Process | Where-Object { $_.Name -eq 'PCRemoteServer.exe' -and $_.CommandLine -like ('*' + $install + '*') -and $_.CommandLine -notmatch '--unlock-agent' } | ForEach-Object { Log ('stop server ' + $_.ProcessId); Stop-Process -Id $_.ProcessId -Force }
Start-Sleep -Seconds 2
$ok = $true
foreach ($f in Get-ChildItem -LiteralPath $stage -File) {
    if ($f.Name -eq 'apply.log') { continue }
    $dest = Join-Path $install $f.Name
    Copy-Item -LiteralPath $f.FullName -Destination $dest -Force
    $good = (Test-Path -LiteralPath $dest) -and ((Get-Item -LiteralPath $dest).Length -eq $f.Length)
    if (-not $good -and $f.Name -eq 'PCRemoteServer.exe' -and (Test-Path -LiteralPath $dest)) {
        Log 'exe copy failed, trying rename'
        Move-Item -LiteralPath $dest -Destination ($dest + '.old') -Force
        Copy-Item -LiteralPath $f.FullName -Destination $dest -Force
        $good = (Test-Path -LiteralPath $dest) -and ((Get-Item -LiteralPath $dest).Length -eq $f.Length)
        if (-not $good) { Move-Item -LiteralPath ($dest + '.old') -Destination $dest -Force }
    }
    if ($good) { Log ('copied: ' + $f.Name) } else { Log ('FAILED: ' + $f.Name); $ok = $false }
}
if (-not $ok) { Log 'update incomplete' }
$bat = Join-Path $install 'START.bat'
if (Test-Path -LiteralPath $bat) { Log 'starting START.bat'; Start-Process -FilePath $bat -WorkingDirectory $install -WindowStyle Minimized } else { Log 'START.bat missing'; Start-Process -FilePath (Join-Path $install 'PCRemoteServer.exe') -WorkingDirectory $install -WindowStyle Minimized }
Start-Sleep -Seconds 2
Copy-Item -LiteralPath $log -Destination (Join-Path $env:TEMP 'pcremote-update.log') -Force
Remove-Item -LiteralPath $stage -Recurse -Force
Remove-Item -LiteralPath $MyInvocation.MyCommand.Path -Force
"""


def write_update_script(install_dir: Path, files_dir: Path) -> Path:
    """Writes the PowerShell script that swaps the server files (kept separate for tests)."""
    script = files_dir.parent / "apply-update.ps1"
    text = _UPDATE_PS.replace("@INSTALL@", str(install_dir).replace("'", "''")).replace("@STAGE@", str(files_dir).replace("'", "''"))
    script.write_text(text, encoding="utf-8-sig")
    return script


def apply_update(info: dict | None = None) -> dict:
    """Downloads the latest release and hands over to the update script; the server then exits."""
    if os.name != "nt":
        raise RuntimeError("Автообновление поддерживается только в Windows")
    if not getattr(sys, "frozen", False):
        raise RuntimeError("Автообновление работает только для собранного PCRemoteServer.exe")
    if info is None:
        info = check_for_update()
    if not info.get("available"):
        return {"ok": True, "updated": False, "current": VERSION, "latest": info.get("latest", "")}
    if not info.get("asset_url"):
        raise RuntimeError("В последнем релизе нет архива для Windows")
    with _update_lock:
        files_dir = _download_update(info)
        install_dir = Path(sys.executable).resolve().parent
        script = write_update_script(install_dir, files_dir)
        flags = (getattr(subprocess, "DETACHED_PROCESS", 0) | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
                 | getattr(subprocess, "CREATE_NO_WINDOW", 0))
        subprocess.Popen(
            ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", str(script)],
            creationflags=flags, close_fds=True, cwd=str(files_dir.parent),
        )
        note_activity(f"Обновление сервера: {VERSION} → {info['latest']} — установка запущена", ok=True)
        threading.Timer(2.0, lambda: os._exit(0)).start()
        return {"ok": True, "updated": True, "current": VERSION, "latest": info["latest"]}


def _auto_update_loop() -> None:
    """Background check every UPDATE_INTERVAL_HOURS; installs a newer release automatically."""
    if not AUTO_UPDATE or BOOT_SERVER or AGENT_MODE or TYPE_PASSWORD_MODE:
        return
    if os.name != "nt" or not getattr(sys, "frozen", False):
        return
    time.sleep(60)
    while True:
        try:
            info = check_for_update()
            if info.get("available") and info.get("asset_url"):
                note_activity(f"Найдено обновление сервера {info['latest']} (установлено {VERSION}) — устанавливаю", ok=True)
                apply_update(info)
                return
        except Exception as exc:
            print(f"[обновление] проверка не удалась: {exc}", flush=True)
        time.sleep(UPDATE_INTERVAL_HOURS * 3600)


if os.name == "nt":
    class _KEYBDINPUT(ctypes.Structure):
        _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD), ("dwFlags", wintypes.DWORD),
                    ("time", wintypes.DWORD), ("dwExtraInfo", ctypes.c_size_t)]

    class _MOUSEINPUT(ctypes.Structure):
        _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG), ("mouseData", wintypes.DWORD),
                    ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ctypes.c_size_t)]

    class _HARDWAREINPUT(ctypes.Structure):
        _fields_ = [("uMsg", wintypes.DWORD), ("wParamL", wintypes.WORD), ("wParamH", wintypes.WORD)]

    class _INPUTUNION(ctypes.Union):
        _fields_ = [("mi", _MOUSEINPUT), ("ki", _KEYBDINPUT), ("hi", _HARDWAREINPUT)]

    class _INPUT(ctypes.Structure):
        _fields_ = [("type", wintypes.DWORD), ("u", _INPUTUNION)]

    class _STARTUPINFOW(ctypes.Structure):
        _fields_ = [("cb", wintypes.DWORD), ("lpReserved", wintypes.LPWSTR), ("lpDesktop", wintypes.LPWSTR),
                    ("lpTitle", wintypes.LPWSTR), ("dwX", wintypes.DWORD), ("dwY", wintypes.DWORD),
                    ("dwXSize", wintypes.DWORD), ("dwYSize", wintypes.DWORD), ("dwXCountChars", wintypes.DWORD),
                    ("dwYCountChars", wintypes.DWORD), ("dwFillAttribute", wintypes.DWORD), ("dwFlags", wintypes.DWORD),
                    ("wShowWindow", wintypes.WORD), ("cbReserved2", wintypes.WORD), ("lpReserved2", ctypes.c_void_p),
                    ("hStdInput", wintypes.HANDLE), ("hStdOutput", wintypes.HANDLE), ("hStdError", wintypes.HANDLE)]

    class _PROCESS_INFORMATION(ctypes.Structure):
        _fields_ = [("hProcess", wintypes.HANDLE), ("hThread", wintypes.HANDLE),
                    ("dwProcessId", wintypes.DWORD), ("dwThreadId", wintypes.DWORD)]

    class _DATA_BLOB(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

    _k32 = ctypes.windll.kernel32
    _adv = ctypes.windll.advapi32
    _u32 = ctypes.windll.user32
    _crypt32 = ctypes.windll.crypt32

    _k32.OpenProcess.restype = wintypes.HANDLE
    _k32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    _k32.CloseHandle.argtypes = [wintypes.HANDLE]
    _k32.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    _k32.WaitForSingleObject.restype = wintypes.DWORD
    _k32.GetTickCount64.restype = ctypes.c_ulonglong
    _k32.WTSGetActiveConsoleSessionId.restype = wintypes.DWORD
    _k32.ProcessIdToSessionId.restype = wintypes.BOOL
    _k32.ProcessIdToSessionId.argtypes = [wintypes.DWORD, ctypes.POINTER(wintypes.DWORD)]
    _k32.LocalFree.argtypes = [ctypes.c_void_p]
    _k32.LocalFree.restype = ctypes.c_void_p
    _adv.OpenProcessToken.restype = wintypes.BOOL
    _adv.OpenProcessToken.argtypes = [wintypes.HANDLE, wintypes.DWORD, ctypes.POINTER(wintypes.HANDLE)]
    _adv.DuplicateTokenEx.restype = wintypes.BOOL
    _adv.DuplicateTokenEx.argtypes = [wintypes.HANDLE, wintypes.DWORD, ctypes.c_void_p, ctypes.c_int, ctypes.c_int,
                                      ctypes.POINTER(wintypes.HANDLE)]
    _adv.CreateProcessAsUserW.restype = wintypes.BOOL
    _adv.CreateProcessAsUserW.argtypes = [wintypes.HANDLE, wintypes.LPCWSTR, wintypes.LPWSTR, ctypes.c_void_p,
                                          ctypes.c_void_p, wintypes.BOOL, wintypes.DWORD, ctypes.c_void_p,
                                          wintypes.LPCWSTR, ctypes.c_void_p, ctypes.c_void_p]
    _u32.SendInput.argtypes = [wintypes.UINT, ctypes.c_void_p, ctypes.c_int]
    _u32.SendInput.restype = wintypes.UINT
    _u32.GetWindowTextLengthW.argtypes = [wintypes.HANDLE]
    _u32.GetWindowTextW.argtypes = [wintypes.HANDLE, wintypes.LPWSTR, ctypes.c_int]
    _u32.GetForegroundWindow.restype = wintypes.HANDLE
    _u32.GetWindowThreadProcessId.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
    _u32.OpenInputDesktop.restype = wintypes.HANDLE
    _u32.OpenInputDesktop.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    _u32.CloseDesktop.argtypes = [wintypes.HANDLE]
    _u32.GetUserObjectInformationW.argtypes = [wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD,
                                               ctypes.POINTER(wintypes.DWORD)]
    _crypt32.CryptProtectData.argtypes = [ctypes.POINTER(_DATA_BLOB), wintypes.LPCWSTR, ctypes.c_void_p,
                                          ctypes.c_void_p, ctypes.c_void_p, wintypes.DWORD,
                                          ctypes.POINTER(_DATA_BLOB)]
    _crypt32.CryptProtectData.restype = wintypes.BOOL
    _crypt32.CryptUnprotectData.argtypes = [ctypes.POINTER(_DATA_BLOB), ctypes.c_void_p, ctypes.c_void_p,
                                            ctypes.c_void_p, ctypes.c_void_p, wintypes.DWORD,
                                            ctypes.POINTER(_DATA_BLOB)]
    _crypt32.CryptUnprotectData.restype = wintypes.BOOL


def _dpapi(protect: bool, data: bytes) -> bytes:
    if os.name != "nt":
        raise RuntimeError("DPAPI доступен только в Windows")
    buffer = ctypes.create_string_buffer(data, len(data))
    blob_in = _DATA_BLOB(len(data), ctypes.cast(buffer, ctypes.POINTER(ctypes.c_char)))
    blob_out = _DATA_BLOB()
    if protect:
        ok = _crypt32.CryptProtectData(ctypes.byref(blob_in), "PCRemote", None, None, None, 0, ctypes.byref(blob_out))
    else:
        ok = _crypt32.CryptUnprotectData(ctypes.byref(blob_in), None, None, None, None, 0, ctypes.byref(blob_out))
    if not ok:
        raise RuntimeError("DPAPI: ошибка шифрования" if protect else "DPAPI: ошибка расшифровки")
    try:
        return ctypes.string_at(blob_out.pbData, blob_out.cbData)
    finally:
        _k32.LocalFree(blob_out.pbData)


def protect_secret(text: str) -> str:
    return base64.b64encode(_dpapi(True, text.encode("utf-8"))).decode("ascii")


def unprotect_secret(blob: str) -> str:
    return _dpapi(False, base64.b64decode(blob)).decode("utf-8")


def _port_open(host: str, port: int, timeout: float = 0.4) -> bool:
    try:
        with socket.create_connection((host, port), timeout=timeout):
            return True
    except OSError:
        return False


def _process_session_id(pid: int) -> int | None:
    """Session ID of a process via WinAPI (psutil does not expose session IDs)."""
    if os.name != "nt":
        return None
    try:
        sid = wintypes.DWORD(0)
        if _k32.ProcessIdToSessionId(wintypes.DWORD(int(pid)), ctypes.byref(sid)):
            return int(sid.value)
    except Exception:
        pass
    return None


def _session_id_of_current_process() -> int | None:
    return _process_session_id(os.getpid())


def _find_process_in_session(names: tuple[str, ...], session: int) -> int | None:
    """PID of the first process with one of the given names in the given Windows session."""
    if psutil is None:
        return None
    wanted = {name.lower() for name in names}
    try:
        for proc in psutil.process_iter(["pid", "name"]):
            try:
                name = (proc.info.get("name") or "").lower()
                if name not in wanted:
                    continue
                if _process_session_id(proc.info["pid"]) == session:
                    return int(proc.info["pid"])
            except Exception:
                continue
    except Exception:
        pass
    return None


def _console_session_id() -> int:
    if os.name != "nt":
        return 0
    return int(_k32.WTSGetActiveConsoleSessionId())


def _windows_locked() -> bool | None:
    """True when the workstation is locked / the logon screen is shown."""
    if os.name != "nt":
        return None
    try:
        own_session = _session_id_of_current_process()
        target_session = own_session if own_session not in (None, 0) else _console_session_id()
        if _find_process_in_session(("logonui.exe",), target_session) is not None:
            return True
        handle = _u32.OpenInputDesktop(0, False, 0x0001)
        if not handle:
            return True
        try:
            buffer = ctypes.create_unicode_buffer(256)
            needed = wintypes.DWORD(0)
            ok = _u32.GetUserObjectInformationW(handle, 2, buffer, ctypes.sizeof(buffer), ctypes.byref(needed))
            name = buffer.value if ok else ""
        finally:
            _u32.CloseDesktop(handle)
        return bool(name) and name.lower() != "default"
    except Exception:
        return None


def _idle_seconds() -> int | None:
    if os.name != "nt":
        return None
    try:
        class _LASTINPUTINFO(ctypes.Structure):
            _fields_ = [("cbSize", wintypes.DWORD), ("dwTime", wintypes.DWORD)]

        info = _LASTINPUTINFO()
        info.cbSize = ctypes.sizeof(info)
        if not _u32.GetLastInputInfo(ctypes.byref(info)):
            return None
        tick = int(_k32.GetTickCount64())
        return int(max(0, (tick - int(info.dwTime)) / 1000.0))
    except Exception:
        return None


def _foreground_window() -> dict | None:
    if os.name != "nt":
        return None
    try:
        hwnd = _u32.GetForegroundWindow()
        if not hwnd:
            return None
        length = int(_u32.GetWindowTextLengthW(hwnd))
        buffer = ctypes.create_unicode_buffer(length + 1)
        _u32.GetWindowTextW(hwnd, buffer, length + 1)
        pid = wintypes.DWORD(0)
        _u32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        process = ""
        if psutil is not None and pid.value:
            try:
                process = psutil.Process(int(pid.value)).name()
            except Exception:
                process = ""
        return {"title": buffer.value[:200], "process": process}
    except Exception:
        return None


def _read_hkcu(path: str, name: str, default=None):
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path) as key:
            value, _ = winreg.QueryValueEx(key, name)
            return value
    except Exception:
        return default


def screensaver_state() -> dict:
    active = str(_read_hkcu(r"Control Panel\Desktop", "ScreenSaveActive", "0")).strip()
    secure = str(_read_hkcu(r"Control Panel\Desktop", "ScreenSaverIsSecure", "0")).strip()
    timeout = _read_hkcu(r"Control Panel\Desktop", "ScreenSaveTimeOut", "")
    return {"enabled": active == "1", "secure": secure == "1", "timeout": str(timeout)}


def set_screensaver(enabled: bool) -> str:
    _require_windows()
    import winreg
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Control Panel\Desktop", 0, winreg.KEY_SET_VALUE) as key:
        winreg.SetValueEx(key, "ScreenSaveActive", 0, winreg.REG_SZ, "1" if enabled else "0")
        if not enabled:
            winreg.SetValueEx(key, "ScreenSaverIsSecure", 0, winreg.REG_SZ, "0")
    try:
        _u32.SystemParametersInfoW(0x0011, 1 if enabled else 0, None, 0x0001 | 0x0002)  # SPI_SETSCREENSAVEACTIVE
    except Exception:
        pass
    return "Скринсейвер включён" if enabled else "Скринсейвер выключен, блокировка при простое снята"


def set_keep_awake(enabled: bool) -> str:
    _require_windows()
    global _keep_awake_thread, _keep_awake_stop
    with _lock:
        if enabled:
            if _keep_awake_thread is not None and _keep_awake_thread.is_alive():
                return "Режим «не засыпать» уже включён"
            stop = threading.Event()
            _keep_awake_stop = stop

            def loop() -> None:
                ES_CONTINUOUS = 0x80000000
                ES_SYSTEM_REQUIRED = 0x00000001
                ES_DISPLAY_REQUIRED = 0x00000002
                while not stop.is_set():
                    try:
                        _k32.SetThreadExecutionState(ES_CONTINUOUS | ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED)
                    except Exception:
                        pass
                    stop.wait(20)
                try:
                    _k32.SetThreadExecutionState(ES_CONTINUOUS)
                except Exception:
                    pass

            thread = threading.Thread(target=loop, daemon=True)
            thread.start()
            _keep_awake_thread = thread
            return "ПК не будет засыпать и выключать экран"
        if _keep_awake_stop is not None:
            _keep_awake_stop.set()
            _keep_awake_stop = None
        return "Обычный режим сна включён"


def keep_awake_active() -> bool:
    return _keep_awake_thread is not None and _keep_awake_thread.is_alive()


# ---- unlock agent (SYSTEM) -------------------------------------------------

def agent_info() -> dict | None:
    try:
        if AGENT_INFO_FILE.exists():
            data = json.loads(AGENT_INFO_FILE.read_text(encoding="utf-8"))
            if isinstance(data, dict) and data.get("token"):
                return data
    except Exception:
        pass
    return None


def agent_call(method: str, path: str, payload: dict | None = None, timeout: float = 4.0) -> dict | None:
    """Call the SYSTEM unlock agent on loopback. Returns None when it is not running."""
    info = agent_info()
    if not info:
        return None
    try:
        port = int(info.get("port", AGENT_PORT))
        data = None if method == "GET" else json.dumps(payload or {}).encode("utf-8")
        request = urllib.request.Request(
            f"http://127.0.0.1:{port}{path}", data=data, method=method,
            headers={"Content-Type": "application/json", "X-Agent-Token": str(info.get("token", ""))},
        )
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with opener.open(request, timeout=timeout) as response:
            return json.loads(response.read().decode("utf-8"))
    except Exception:
        return None


def read_unlock_password() -> str | None:
    try:
        if UNLOCK_FILE.exists():
            return unprotect_secret(UNLOCK_FILE.read_text(encoding="ascii").strip())
    except Exception:
        pass
    return None


def write_unlock_password(password: str) -> None:
    PROGRAM_DATA_DIR.mkdir(parents=True, exist_ok=True)
    if password:
        UNLOCK_FILE.write_text(protect_secret(password), encoding="ascii")
        _restrict_file_acl(UNLOCK_FILE)
    elif UNLOCK_FILE.exists():
        UNLOCK_FILE.unlink()


def _restrict_file_acl(path: Path) -> None:
    try:
        subprocess.run(["icacls", str(path), "/inheritance:r", "/grant:r", "*S-1-5-18:F", "*S-1-5-32-544:F"],
                       capture_output=True, timeout=10)
    except Exception:
        pass


def _key_event(vk: int, scan: int, flags: int) -> "_INPUT":
    item = _INPUT()
    item.type = 1  # INPUT_KEYBOARD
    item.u.ki.wVk = vk
    item.u.ki.wScan = scan
    item.u.ki.dwFlags = flags
    item.u.ki.time = 0
    item.u.ki.dwExtraInfo = 0
    return item


def _send_inputs(items: list) -> None:
    array = (_INPUT * len(items))(*items)
    _u32.SendInput(len(items), array, ctypes.sizeof(_INPUT))


def _send_key_vk(vk: int) -> None:
    _send_inputs([_key_event(vk, 0, 0), _key_event(vk, 0, 0x0002)])  # KEYEVENTF_KEYUP


def _send_unicode(text: str) -> None:
    for ch in text:
        raw = ch.encode("utf-16-le")
        for index in range(0, len(raw), 2):
            unit = int.from_bytes(raw[index:index + 2], "little")
            _send_inputs([_key_event(0, unit, 0x0004), _key_event(0, unit, 0x0004 | 0x0002)])
        time.sleep(0.012)


def _unlock_log(text: str) -> None:
    """Persistent log of unlock attempts (user server, SYSTEM agent and the Winlogon helper all append here)."""
    try:
        PROGRAM_DATA_DIR.mkdir(parents=True, exist_ok=True)
        with open(PROGRAM_DATA_DIR / "unlock.log", "a", encoding="utf-8") as handle:
            handle.write(f"{time.strftime('%Y-%m-%d %H:%M:%S')} [{os.getpid()}] {text}\n")
    except Exception:
        pass


def type_password_on_desktop(password: str) -> str:
    """Type the Windows password into the logon/lock screen shown on this desktop."""
    _require_windows()
    if not password:
        raise RuntimeError("Пароль Windows не задан. Задайте его в приложении: вкладка «ПК» → «Пароль Windows».")
    _unlock_log(f"type-password: start, password length {len(password)}, locked={_windows_locked()}")
    last_error = ""
    for attempt in range(1, 3):
        _send_key_vk(0x10)  # Shift: dismisses the lock-screen picture without typing text
        time.sleep(0.6)
        if attempt > 1:
            # Select any text that was typed by the previous attempt and clear it.
            _send_inputs([_key_event(0x11, 0, 0), _key_event(0x41, 0, 0), _key_event(0x41, 0, 0x0002), _key_event(0x11, 0, 0x0002)])
            time.sleep(0.15)
            _send_key_vk(0x08)  # Backspace
            time.sleep(0.15)
        _send_unicode(password)
        time.sleep(0.2)
        _send_key_vk(0x0D)  # Enter
        _unlock_log(f"type-password: attempt {attempt} sent")
        deadline = time.time() + 8.0
        while time.time() < deadline:
            time.sleep(0.4)
            if not _windows_locked():
                _unlock_log(f"type-password: unlocked on attempt {attempt}")
                return "Экран разблокирован — выполняется вход в Windows"
        last_error = "Пароль отправлен, но экран всё ещё заблокирован. Проверьте пароль Windows."
        _unlock_log(f"type-password: attempt {attempt} failed, still locked")
    raise RuntimeError(last_error)


def _self_command(*args: str) -> str:
    parts = [f'"{sys.executable}"']
    if not getattr(sys, "frozen", False):
        parts.append(f'"{Path(__file__).resolve()}"')
    for item in args:
        parts.append(f'"{item}"' if (" " in item or item == "") else item)
    return " ".join(parts)


def _launch_in_console_session(cmdline: str, desktop: str = "WinSta0\\Winlogon", wait_ms: int = 0) -> bool:
    """Start a process as SYSTEM in the active console session on the given desktop."""
    _require_windows()
    session = _console_session_id()
    if session == 0xFFFFFFFF:
        raise RuntimeError("Нет активной консольной сессии")
    # winlogon.exe runs in the interactive session; LogonUI.exe is its child on the lock screen.
    winlogon_pid = _find_process_in_session(("winlogon.exe",), session)
    if winlogon_pid is None:
        winlogon_pid = _find_process_in_session(("logonui.exe",), session)
    if winlogon_pid is None:
        raise RuntimeError("Процесс входа Windows (winlogon.exe) не найден в активной сессии")
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    TOKEN_ALL_ACCESS = 0xF01FF
    CREATE_UNICODE_ENVIRONMENT = 0x00000400
    CREATE_NEW_PROCESS_GROUP = 0x00000200
    CREATE_NO_WINDOW = 0x08000000
    h_proc = _k32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, winlogon_pid)
    if not h_proc:
        raise RuntimeError("Не удалось открыть процесс winlogon.exe")
    h_token = wintypes.HANDLE()
    h_dup = wintypes.HANDLE()
    try:
        if not _adv.OpenProcessToken(h_proc, TOKEN_ALL_ACCESS, ctypes.byref(h_token)):
            raise RuntimeError("Не удалось получить токен winlogon.exe")
        if not _adv.DuplicateTokenEx(h_token, TOKEN_ALL_ACCESS, None, 2, 1, ctypes.byref(h_dup)):
            raise RuntimeError("Не удалось продублировать токен")
        startup = _STARTUPINFOW()
        startup.cb = ctypes.sizeof(_STARTUPINFOW)
        desktop_buffer = ctypes.create_unicode_buffer(desktop)
        startup.lpDesktop = ctypes.cast(desktop_buffer, wintypes.LPWSTR)
        info = _PROCESS_INFORMATION()
        command_buffer = ctypes.create_unicode_buffer(cmdline)
        ok = _adv.CreateProcessAsUserW(
            h_dup, None, command_buffer, None, None, False,
            CREATE_UNICODE_ENVIRONMENT | CREATE_NEW_PROCESS_GROUP | CREATE_NO_WINDOW,
            None, None, ctypes.byref(startup), ctypes.byref(info),
        )
        if not ok:
            raise RuntimeError(f"CreateProcessAsUser не выполнен (код {ctypes.get_last_error()})")
        try:
            if wait_ms > 0:
                _k32.WaitForSingleObject(info.hProcess, wait_ms)
        finally:
            _k32.CloseHandle(info.hThread)
            _k32.CloseHandle(info.hProcess)
        return True
    finally:
        if h_dup:
            _k32.CloseHandle(h_dup)
        if h_token:
            _k32.CloseHandle(h_token)
        _k32.CloseHandle(h_proc)


def do_unlock() -> str:
    _require_windows()
    if not _windows_locked():
        return "ПК не заблокирован — экран уже активен"
    if BOOT_SERVER:
        return type_password_on_desktop(read_unlock_password() or "")
    _unlock_log("user server: calling agent /unlock")
    result = agent_call("POST", "/unlock", {}, timeout=40.0)
    if result is None:
        _unlock_log("user server: agent unavailable")
        raise RuntimeError(
            "Агент разблокировки не запущен. Запустите на ПК INSTALL-UNLOCK-AGENT.bat от имени администратора (один раз)."
        )
    if not result.get("ok"):
        _unlock_log(f"user server: agent error: {result.get('error')}")
        raise RuntimeError(str(result.get("error") or "Агент не смог разблокировать ПК"))
    _unlock_log(f"user server: agent ok: {result.get('detail')}")
    return str(result.get("detail") or "Экран разблокирован")


# ---- autologon / agent server ---------------------------------------------

def _autologon_state() -> bool:
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winlogon") as key:
            value, _ = winreg.QueryValueEx(key, "AutoAdminLogon")
            return str(value).strip() == "1"
    except Exception:
        return False


def _last_console_username() -> str:
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE,
                            r"SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\LogonUI") as key:
            value, _ = winreg.QueryValueEx(key, "LastLoggedOnUser")
            name = str(value).split("\\")[-1].strip()
            if name:
                return name
    except Exception:
        pass
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winlogon") as key:
            value, _ = winreg.QueryValueEx(key, "DefaultUserName")
            if str(value).strip():
                return str(value).strip()
    except Exception:
        pass
    try:
        users = Path(os.environ.get("SystemDrive", "C:") + "\\Users")
        candidates = [p for p in users.iterdir() if p.is_dir() and p.name.lower() not in ("public", "default", "default user", "all users")]
        if candidates:
            return max(candidates, key=lambda p: p.stat().st_mtime).name
    except Exception:
        pass
    return os.environ.get("USERNAME", "")


def _console_user_logged_in() -> bool:
    if os.name != "nt" or psutil is None:
        return False
    try:
        return _find_process_in_session(("explorer.exe",), _console_session_id()) is not None
    except Exception:
        return False


def _apply_autologon(enabled: bool) -> dict:
    _require_windows()
    import winreg
    password = read_unlock_password() or ""
    if enabled and not password:
        return {"ok": False, "error": "Сначала задайте пароль Windows в приложении"}
    user = _last_console_username()
    if enabled and not user:
        return {"ok": False, "error": "Не удалось определить имя пользователя Windows"}
    try:
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE,
                            r"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winlogon",
                            0, winreg.KEY_SET_VALUE) as key:
            winreg.SetValueEx(key, "AutoAdminLogon", 0, winreg.REG_SZ, "1" if enabled else "0")
            if enabled:
                winreg.SetValueEx(key, "DefaultUserName", 0, winreg.REG_SZ, user)
                winreg.SetValueEx(key, "DefaultPassword", 0, winreg.REG_SZ, password)
            else:
                try:
                    winreg.DeleteValue(key, "DefaultPassword")
                except FileNotFoundError:
                    pass
    except Exception as exc:
        return {"ok": False, "error": "Не удалось изменить реестр Windows: " + str(exc)}
    if enabled:
        # Do not lock the session automatically after idle / wake-up.
        for args in (
            ["powercfg", "/SETACVALUEINDEX", "SCHEME_CURRENT", "SUB_NONE", "CONSOLELOCK", "0"],
            ["powercfg", "/SETDCVALUEINDEX", "SCHEME_CURRENT", "SUB_NONE", "CONSOLELOCK", "0"],
            ["powercfg", "/SETEACTIVE", "SCHEME_CURRENT"],
        ):
            try:
                subprocess.run(args, capture_output=True, timeout=10)
            except Exception:
                pass
        try:
            with winreg.CreateKeyEx(winreg.HKEY_LOCAL_MACHINE,
                                    r"SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System",
                                    0, winreg.KEY_SET_VALUE) as key:
                winreg.SetValueEx(key, "InactivityTimeoutSecs", 0, winreg.REG_DWORD, 0)
        except Exception:
            pass
    return {"ok": True, "autologon": enabled,
            "detail": "Автовход Windows включён" if enabled else "Автовход Windows выключен"}


class _AgentHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args: object) -> None:
        pass

    def _send(self, status: int, payload: dict) -> None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            self.close_connection = True

    def _authorized(self) -> bool:
        info = agent_info() or {}
        token = self.headers.get("X-Agent-Token", "")
        return bool(token) and hmac.compare_digest(token, str(info.get("token", "")))

    def do_GET(self) -> None:
        path = urlparse(self.path).path
        if path == "/ping":
            return self._send(200, {"ok": True, "version": VERSION, "boot_server": _port_open("127.0.0.1", PORT, 0.2)})
        if not self._authorized():
            return self._send(403, {"ok": False, "error": "forbidden"})
        if path == "/status":
            return self._send(200, {
                "ok": True, "autologon": _autologon_state(),
                "password_set": bool(read_unlock_password()),
                "boot_server": _port_open("127.0.0.1", PORT, 0.2),
                "user_logged_in": _console_user_logged_in(),
            })
        self._send(404, {"ok": False, "error": "not found"})

    def do_POST(self) -> None:
        path = urlparse(self.path).path
        if not self._authorized():
            return self._send(403, {"ok": False, "error": "forbidden"})
        try:
            body = json_body(self)
            if path == "/password":
                password = str(body.get("password", ""))
                write_unlock_password(password)
                return self._send(200, {"ok": True, "password_set": bool(password)})
            if path == "/unlock":
                if not read_unlock_password():
                    _unlock_log("agent: password not set")
                    return self._send(200, {"ok": False, "error": "Пароль Windows не задан. Задайте его в приложении: вкладка «ПК» → «Пароль Windows»."})
                locked = _windows_locked()
                _unlock_log(f"agent: /unlock locked={locked}")
                if not locked:
                    return self._send(200, {"ok": True, "detail": "ПК не заблокирован — экран уже активен"})
                try:
                    cmdline = _self_command("--type-password")
                    _unlock_log(f"agent: launching helper: {cmdline}")
                    _launch_in_console_session(cmdline, "WinSta0\\Winlogon")
                except Exception as exc:
                    _unlock_log(f"agent: launch failed: {exc}")
                    return self._send(200, {"ok": False, "error": f"Не удалось запустить ввод пароля: {exc}"})
                deadline = time.time() + 30.0
                while time.time() < deadline:
                    time.sleep(0.4)
                    if not _windows_locked():
                        _unlock_log("agent: unlocked")
                        return self._send(200, {"ok": True, "detail": "Экран разблокирован"})
                _unlock_log("agent: still locked after 30s")
                return self._send(200, {"ok": False, "error": "Пароль отправлен, но экран всё ещё заблокирован. Проверьте пароль Windows."})
            if path == "/autologon":
                return self._send(200, _apply_autologon(bool(body.get("enabled"))))
            self._send(404, {"ok": False, "error": "not found"})
        except Exception as exc:
            self._send(200, {"ok": False, "error": str(exc) or "Ошибка агента"})


def _user_server_port() -> int:
    try:
        cfg = Path(_discover_user_config_dir()) / "config.json"
        return int(json.loads(cfg.read_text(encoding="utf-8")).get("port", PORT))
    except Exception:
        return PORT


def _agent_watchdog(stop_event: threading.Event) -> None:
    """Keep the boot server (phone access on the Windows logon screen) alive."""
    while not stop_event.wait(2.5):
        try:
            if _console_user_logged_in():
                continue
            if _port_open("127.0.0.1", _user_server_port(), 0.3):
                continue
            cmdline = _self_command("--boot-server", "--config-dir", str(_discover_user_config_dir()))
            _launch_in_console_session(cmdline, "WinSta0\\Winlogon")
            stop_event.wait(3.0)
        except Exception as exc:
            print(f"[агент] не удалось запустить сервер экрана входа: {exc}", flush=True)


def _boot_watch(stop_event: threading.Event) -> None:
    """Boot server exits as soon as a real user session appears (the normal server takes over)."""
    while not stop_event.wait(0.7):
        if _console_user_logged_in():
            time.sleep(1.8)
            os._exit(0)


def run_unlock_agent() -> None:
    if os.name != "nt":
        raise SystemExit("Агент разблокировки работает только в Windows.")
    PROGRAM_DATA_DIR.mkdir(parents=True, exist_ok=True)
    info = agent_info()
    if not info:
        info = {"token": secrets.token_urlsafe(32), "port": AGENT_PORT}
        _atomic_write(AGENT_INFO_FILE, json.dumps(info, ensure_ascii=False, indent=2))
    port = int(os.environ.get("PCREMOTE_AGENT_PORT", str(info.get("port", AGENT_PORT))))
    info["port"] = port
    _atomic_write(AGENT_INFO_FILE, json.dumps(info, ensure_ascii=False, indent=2))
    server = ThreadingHTTPServer(("127.0.0.1", port), _AgentHandler)
    server.daemon_threads = True
    stop_event = threading.Event()
    threading.Thread(target=_agent_watchdog, args=(stop_event,), daemon=True).start()
    print(f"[агент] Агент разблокировки PC Remote Control {VERSION} запущен на 127.0.0.1:{port}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        stop_event.set()
        server.server_close()


def run_type_password() -> None:
    """Helper running on the Winlogon desktop: types the saved password and presses Enter."""
    try:
        password = read_unlock_password() or ""
        _unlock_log(f"helper: started, password present={bool(password)}")
        if password:
            time.sleep(0.4)
            type_password_on_desktop(password)
        else:
            _unlock_log("helper: password not available to SYSTEM (DPAPI)")
    except Exception as exc:
        _unlock_log(f"helper: error: {exc}")
        print(f"[ввод пароля] {exc}", flush=True)


# ---- status ----------------------------------------------------------------

def live_status() -> dict:
    locked = _windows_locked()
    fg = _foreground_window()
    return {
        "locked": bool(locked),
        "idle_seconds": _idle_seconds(),
        "foreground": fg,
        "boot": BOOT_SERVER,
        "keep_awake": keep_awake_active(),
        "screensaver_enabled": screensaver_state().get("enabled", False) if os.name == "nt" else False,
    }


def power_state() -> dict:
    ss = screensaver_state() if os.name == "nt" else {"enabled": False, "secure": False, "timeout": ""}
    agent = agent_call("GET", "/status", timeout=1.5)
    password_set = bool(CFG.get("win_password_dpapi")) or bool(agent and agent.get("password_set"))
    return {
        "screensaver_enabled": bool(ss.get("enabled")),
        "screensaver_secure": bool(ss.get("secure")),
        "screensaver_timeout": str(ss.get("timeout", "")),
        "keep_awake": keep_awake_active(),
        "win_password_set": password_set,
        "agent": agent is not None,
        "autologon": _autologon_state() if os.name == "nt" else False,
        "boot": BOOT_SERVER,
    }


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
        if not ctypes.windll.user32.LockWorkStation():
            raise RuntimeError("Windows не приняла команду блокировки")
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


_ACTION_DETAILS = {
    "click": "Клик", "doubleclick": "Двойной клик", "rightclick": "Правый клик", "middleclick": "Средняя кнопка",
    "mousedown": "Кнопка мыши нажата", "mouseup": "Кнопка мыши отпущена", "scrollup": "Прокрутка вверх",
    "scrolldown": "Прокрутка вниз", "volumeup": "Громче", "volumedown": "Тише", "volumemute": "Звук выключен",
    "playpause": "Пауза / пуск", "nexttrack": "Следующий трек", "prevtrack": "Предыдущий трек", "stop": "Стоп",
    "lock": "Экран заблокирован", "sleep": "Перевод в спящий режим", "hibernate": "Перевод в гибернацию",
    "shutdown": f"Выключение через {SHUTDOWN_DELAY} с", "restart": f"Перезагрузка через {SHUTDOWN_DELAY} с",
    "cancel_shutdown": "Выключение отменено",
    "screenshot": "Скриншот сохранён", "monitor_next": "Окно на другой монитор", "monitor_prev": "Окно на предыдущий монитор",
    "show_desktop": "Свернуть все окна", "task_view": "Представление задач", "maximize": "Развернуть окно",
    "minimize": "Свернуть окно", "close_window": "Закрыть окно",
}

_EXTRA_KEYS = {
    "monitor_next": "win+shift+right", "monitor_prev": "win+shift+left",
    "show_desktop": "win+d", "task_view": "win+tab",
    "maximize": "win+up", "minimize": "win+down", "close_window": "alt+f4",
}


def save_screenshot() -> str:
    """Grab the current screen and save it into the PCRemote folder."""
    _require_windows()
    if ImageGrab is None:
        raise RuntimeError("Pillow не установлен — скриншот недоступен")
    try:
        image = ImageGrab.grab(all_screens=True)
    except TypeError:
        # Older Pillow builds do not support all_screens.
        image = ImageGrab.grab()
    UPLOAD_DIR.mkdir(parents=True, exist_ok=True)
    milliseconds = int((time.time() % 1) * 1000)
    name = "screenshot_" + time.strftime("%Y%m%d_%H%M%S") + f"_{milliseconds:03d}" + ".png"
    image.save(str(UPLOAD_DIR / name))
    return f"Скриншот сохранён: {name}"


def run_action(action: str) -> str:
    """Run an allow-listed action (incl. unlock / screensaver / keep-awake) and return a human-readable result."""
    value = str(action).lower().strip()
    if value == "unlock":
        return do_unlock()
    if value == "screensaver_off":
        return set_screensaver(False)
    if value == "screensaver_on":
        return set_screensaver(True)
    if value == "keep_awake_on":
        return set_keep_awake(True)
    if value == "keep_awake_off":
        return set_keep_awake(False)
    if value == "screenshot":
        return save_screenshot()
    if value in ("show_desktop", "minimize_all"):
        if jarvis is not None:
            return str(jarvis.minimize_all().get("detail") or "Окна свёрнуты")
        perform_key("win+d")
        return _ACTION_DETAILS.get(value, value)
    if value in _EXTRA_KEYS:
        perform_key(_EXTRA_KEYS[value])
        return _ACTION_DETAILS.get(value, value)
    perform_action(value)
    return _ACTION_DETAILS.get(value, value)


# ---- user scenarios and JARVIS memory --------------------------------------

_ROUTINE_NO_VALUE = {
    "media_playpause", "media_next", "media_prev", "media_stop",
    "minimize_all", "screenshot", "lock",
}
_ROUTINE_VALUE_ACTIONS = {
    "open_app", "open_url", "volume", "key", "wait", "clipboard",
}


def _routine_records() -> list[dict]:
    raw = CFG.get("routines", [])
    if not isinstance(raw, list):
        return []
    return [dict(item) for item in raw if isinstance(item, dict) and item.get("id")]


def _normalize_routine_name(value: str) -> str:
    """Compare scenario names without case, punctuation or extra spaces."""
    text = str(value or "").strip().casefold().replace("ё", "е")
    text = re.sub(r"[^\w\s-]+", " ", text, flags=re.UNICODE)
    return re.sub(r"\s+", " ", text).strip(" -")


def _clean_routine_schedule(value) -> str:
    """Accept an optional daily HH:MM schedule in local PC time."""
    schedule = str(value or "").strip()
    if not schedule:
        return ""
    if not re.fullmatch(r"(?:[01]\d|2[0-3]):[0-5]\d", schedule):
        raise ValueError("Время сценария должно быть в формате ЧЧ:ММ")
    return schedule


def _clean_routine_steps(raw_steps) -> list[dict]:
    if not isinstance(raw_steps, list) or not raw_steps:
        raise ValueError("Добавьте хотя бы один шаг сценария")
    if len(raw_steps) > 20:
        raise ValueError("В сценарии может быть не больше 20 шагов")
    cleaned: list[dict] = []
    for index, raw in enumerate(raw_steps, start=1):
        if not isinstance(raw, dict):
            raise ValueError(f"Шаг {index}: некорректный формат")
        action = str(raw.get("action", "")).strip().lower()
        if action in _ROUTINE_NO_VALUE:
            cleaned.append({"action": action, "value": ""})
            continue
        if action not in _ROUTINE_VALUE_ACTIONS:
            raise ValueError(f"Шаг {index}: действие не поддерживается")
        value = str(raw.get("value", "")).strip()
        if action == "volume":
            try:
                level = int(value)
            except (TypeError, ValueError):
                raise ValueError(f"Шаг {index}: громкость должна быть числом от 0 до 100")
            if not 0 <= level <= 100:
                raise ValueError(f"Шаг {index}: громкость должна быть от 0 до 100")
            value = str(level)
        elif action == "wait":
            try:
                seconds = float(value.replace(",", "."))
            except (TypeError, ValueError):
                raise ValueError(f"Шаг {index}: пауза должна быть числом секунд")
            if not 0.05 <= seconds <= 10:
                raise ValueError(f"Шаг {index}: пауза должна быть от 0,05 до 10 секунд")
            value = str(round(seconds, 2))
        elif not value:
            raise ValueError(f"Шаг {index}: укажите значение для действия")
        limit = 10000 if action == "clipboard" else 500
        if len(value) > limit:
            raise ValueError(f"Шаг {index}: слишком длинное значение")
        cleaned.append({"action": action, "value": value})
    return cleaned


def save_routine(payload: dict) -> dict:
    name = re.sub(r"[\x00-\x1f\x7f]", "", str(payload.get("name", ""))).strip()[:60]
    if not name:
        raise ValueError("Укажите название сценария")
    steps = _clean_routine_steps(payload.get("steps"))
    schedule = _clean_routine_schedule(payload.get("schedule", ""))
    routine_id = re.sub(r"[^A-Za-z0-9_-]", "", str(payload.get("id", "")))[:40]
    with _lock:
        routines = _routine_records()
        normalized_name = _normalize_routine_name(name)
        if any(_normalize_routine_name(str(item.get("name", ""))) == normalized_name and item.get("id") != routine_id for item in routines):
            raise ValueError("Сценарий с таким названием уже есть")
        if routine_id:
            existing = next((item for item in routines if item.get("id") == routine_id), None)
            if existing is None:
                raise ValueError("Сценарий не найден")
            existing.update({"name": name, "steps": steps, "schedule": schedule})
            saved = existing
        else:
            if len(routines) >= 30:
                raise ValueError("Достигнут лимит: не больше 30 сценариев")
            saved = {"id": "r-" + secrets.token_hex(5), "name": name, "steps": steps, "schedule": schedule}
            routines.append(saved)
        CFG["routines"] = routines
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
    return saved


def delete_routine(routine_id: str) -> None:
    routine_id = re.sub(r"[^A-Za-z0-9_-]", "", str(routine_id))[:40]
    with _lock:
        routines = _routine_records()
        kept = [item for item in routines if item.get("id") != routine_id]
        if len(kept) == len(routines):
            raise ValueError("Сценарий не найден")
        CFG["routines"] = kept
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))


def _run_routine_step(step: dict) -> str:
    action = str(step.get("action", "")).lower().strip()
    value = str(step.get("value", "")).strip()
    if action == "open_app":
        if jarvis is None:
            raise RuntimeError("JARVIS-модуль недоступен")
        return str(jarvis.open_app(value).get("detail") or f"Открыто: {value}")
    if action == "open_url":
        return open_app("web_open", value)
    if action == "volume":
        if jarvis is None:
            raise RuntimeError("JARVIS-модуль недоступен")
        return str(jarvis.set_volume(int(value)).get("detail") or f"Громкость {value}%")
    if action.startswith("media_"):
        if jarvis is None:
            raise RuntimeError("JARVIS-модуль недоступен")
        media_action = action[len("media_"):]
        return str(jarvis.media_control(media_action).get("detail") or "Медиа-команда выполнена")
    if action == "minimize_all":
        return run_action("show_desktop")
    if action == "screenshot":
        return save_screenshot()
    if action == "lock":
        perform_action("lock")
        return "Компьютер заблокирован"
    if action == "key":
        perform_key(value)
        return "Клавиши: " + value
    if action == "wait":
        time.sleep(float(value))
        return "Пауза выполнена"
    if action == "clipboard":
        write_clipboard(value)
        return "Текст отправлен в буфер обмена"
    raise ValueError("Действие сценария не поддерживается")


def run_routine(identifier: str = "", name: str = "") -> dict:
    wanted_id = str(identifier or "").strip()
    wanted_name = _normalize_routine_name(name)
    with _lock:
        routines = _routine_records()
    routine = next((item for item in routines if wanted_id and item.get("id") == wanted_id), None)
    if routine is None and wanted_name:
        routine = next((item for item in routines if _normalize_routine_name(str(item.get("name", ""))) == wanted_name), None)
    if routine is None:
        raise ValueError("Сценарий не найден")
    completed: list[str] = []
    for index, step in enumerate(routine.get("steps", []), start=1):
        try:
            completed.append(_run_routine_step(step))
        except Exception as exc:
            note_activity(f"Сценарий «{routine.get('name')}»: шаг {index} — {exc}", ok=False)
            done = "; ".join(completed)
            raise RuntimeError(f"Шаг {index} не выполнен: {exc}" + (f". До этого: {done}" if done else ""))
    detail = f"Сценарий «{routine.get('name')}» выполнен: {len(completed)} шаг(ов)"
    note_activity(detail)
    return {"ok": True, "detail": detail, "completed": completed, "routine": routine}


def _due_scheduled_routines(now: datetime.datetime | None = None) -> list[dict]:
    now = now or datetime.datetime.now()
    minute = now.strftime("%H:%M")
    date_key = now.strftime("%Y-%m-%d")
    return [
        item for item in _routine_records()
        if str(item.get("schedule", "")).strip() == minute and item.get("last_scheduled_date") != date_key
    ]


def _mark_routine_scheduled(routine_id: str, date_key: str) -> None:
    with _lock:
        routines = _routine_records()
        for item in routines:
            if item.get("id") == routine_id:
                item["last_scheduled_date"] = date_key
                break
        CFG["routines"] = routines
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))


def _routine_scheduler_loop(stop_event: threading.Event) -> None:
    last_minute = ""
    while not stop_event.wait(5):
        now = datetime.datetime.now()
        minute_key = now.strftime("%Y-%m-%d %H:%M")
        if minute_key == last_minute:
            continue
        last_minute = minute_key
        for routine in _due_scheduled_routines(now):
            name = str(routine.get("name", ""))
            try:
                run_routine(identifier=str(routine.get("id", "")))
                _mark_routine_scheduled(str(routine.get("id", "")), now.strftime("%Y-%m-%d"))
                note_activity("Сценарий по расписанию: " + name)
            except Exception:
                note_activity("Ошибка сценария по расписанию: " + name)


def _memory_records() -> list[dict]:
    raw = CFG.get("memory_notes", [])
    if not isinstance(raw, list):
        return []
    result = []
    for item in raw:
        if isinstance(item, dict) and item.get("id") and str(item.get("text", "")).strip():
            result.append({"id": str(item["id"]), "text": str(item["text"]).strip(), "created": int(item.get("created", 0) or 0)})
        elif isinstance(item, str) and item.strip():
            result.append({"id": "m-" + secrets.token_hex(5), "text": item.strip(), "created": 0})
    return result


def add_memory_note(text: str) -> dict:
    note = re.sub(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]", " ", str(text or "")).strip()[:600]
    if not note:
        raise ValueError("Текст заметки пуст")
    with _lock:
        notes = _memory_records()
        existing = next((item for item in notes if item["text"].casefold() == note.casefold()), None)
        if existing is not None:
            return existing
        if len(notes) >= 50:
            raise ValueError("В памяти уже 50 заметок — удалите лишние")
        saved = {"id": "m-" + secrets.token_hex(5), "text": note, "created": int(time.time())}
        notes.append(saved)
        CFG["memory_notes"] = notes
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
    return saved


def delete_memory_note(note_id: str) -> None:
    note_id = re.sub(r"[^A-Za-z0-9_-]", "", str(note_id))[:40]
    with _lock:
        notes = _memory_records()
        kept = [item for item in notes if item["id"] != note_id]
        if len(kept) == len(notes):
            raise ValueError("Заметка не найдена")
        CFG["memory_notes"] = kept
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))


# ---- allow-listed apps / sites (voice assistant) ---------------------------

APP_WHITELIST = {
    "yandex_music": {
        "title": "Яндекс Музыка",
        "names": ["яндекс музыка", "yandex music", "yandexmusic"],
        "paths": [
            r"%LOCALAPPDATA%\Programs\YandexMusic\Яндекс Музыка.exe",
            r"%LOCALAPPDATA%\Programs\YandexMusic\Yandex Music.exe",
            r"%LOCALAPPDATA%\Programs\Yandex Music\Яндекс Музыка.exe",
            r"%PROGRAMFILES%\YandexMusic\Яндекс Музыка.exe",
        ],
        "url": "https://music.yandex.ru",
    },
    "yandex_music_play": {
        "title": "Яндекс Музыка",
        "names": ["яндекс музыка", "yandex music", "yandexmusic"],
        "paths": [
            r"%LOCALAPPDATA%\Programs\YandexMusic\Яндекс Музыка.exe",
            r"%LOCALAPPDATA%\Programs\YandexMusic\Yandex Music.exe",
            r"%LOCALAPPDATA%\Programs\Yandex Music\Яндекс Музыка.exe",
            r"%PROGRAMFILES%\YandexMusic\Яндекс Музыка.exe",
        ],
        "url": "https://music.yandex.ru",
        "play": True,
    },
    "yandex_music_search": {
        "title": "Поиск в Яндекс Музыке",
        "url": "https://music.yandex.ru/search?text={q}",
    },
    "start_menu": {"title": "Приложение", "start_menu": True},
    "web_open": {"title": "Сайт", "web": True},
    "telegram": {
        "title": "Telegram",
        "names": ["telegram", "телеграм"],
        "paths": [r"%APPDATA%\Telegram Desktop\Telegram.exe"],
        "url": "https://web.telegram.org",
    },
    "browser": {"title": "Браузер", "url": "https://ya.ru"},
    "youtube": {"title": "YouTube", "url": "https://www.youtube.com"},
    "youtube_search": {"title": "Поиск на YouTube", "url": "https://www.youtube.com/results?search_query={q}"},
    "web_search": {"title": "Поиск в интернете", "url": "https://ya.ru/search/?text={q}"},
    "calculator": {"title": "Калькулятор", "exe": "calc.exe"},
    "notepad": {"title": "Блокнот", "exe": "notepad.exe"},
    "settings": {"title": "Параметры Windows", "uri": "ms-settings:"},
}


def _start_menu_shortcut(names: list[str]) -> str | None:
    roots = [
        Path(os.environ.get("APPDATA", "")) / r"Microsoft\Windows\Start Menu\Programs",
        Path(os.environ.get("PROGRAMDATA", "")) / r"Microsoft\Windows\Start Menu\Programs",
        Path(os.environ.get("USERPROFILE", "")) / "Desktop",
        Path(os.environ.get("PUBLIC", "")) / "Desktop",
    ]
    for root in roots:
        try:
            for lnk in root.rglob("*.lnk"):
                stem = lnk.stem.lower()
                if any(name in stem for name in names):
                    return str(lnk)
        except OSError:
            continue
    return None


def _app_processes(spec: dict) -> list:
    """Running processes of an allow-listed app (matched by process name)."""
    if psutil is None:
        return []
    needles = [str(n).lower() for n in spec.get("names", []) if n]
    found = []
    if not needles:
        return found
    for proc in psutil.process_iter(["pid", "name"]):
        try:
            pname = (proc.info.get("name") or "").lower()
        except Exception:
            continue
        if any(n in pname for n in needles):
            found.append(proc)
    return found


def close_app(app: str) -> str:
    """Close an allow-listed app (graceful taskkill, then terminate)."""
    _require_windows()
    key = str(app).lower().strip()
    spec = APP_WHITELIST.get(key)
    if spec is None:
        raise ValueError("app is not allowed")
    if key == "yandex_music_play":
        spec = APP_WHITELIST["yandex_music"]
    title = spec["title"]
    procs = _app_processes(spec)
    if not procs:
        return f"{title} уже закрыта"
    pids = []
    for proc in procs:
        try:
            pids.append(int(proc.pid))
            subprocess.run(["taskkill", "/PID", str(proc.pid)], capture_output=True, timeout=5)
        except Exception:
            continue
    time.sleep(0.8)
    for pid in pids:
        try:
            proc = psutil.Process(pid)
            if proc.is_running():
                proc.terminate()
        except Exception:
            continue
    return f"Закрываю: {title}"


def _find_shortcut_fuzzy(name: str) -> str | None:
    """Best Start Menu / Desktop shortcut for a free-form app name ("стим" -> Steam.lnk)."""
    wanted = name.lower().replace("ё", "е").strip()
    if not wanted:
        return None
    roots = [
        Path(os.environ.get("APPDATA", "")) / r"Microsoft\Windows\Start Menu\Programs",
        Path(os.environ.get("PROGRAMDATA", "")) / r"Microsoft\Windows\Start Menu\Programs",
        Path(os.environ.get("USERPROFILE", "")) / "Desktop",
        Path(os.environ.get("PUBLIC", "")) / "Desktop",
    ]
    skip = ("uninstall", "удалить", "деинсталл", "readme", "справка", "help", "website", "сайт")
    best_path = None
    best_score = 0
    for root in roots:
        try:
            for lnk in root.rglob("*.lnk"):
                stem = lnk.stem.lower().replace("ё", "е").strip()
                if any(word in stem for word in skip):
                    continue
                score = 0
                if stem == wanted:
                    score = 100
                elif stem.startswith(wanted):
                    score = 80
                elif wanted in stem:
                    score = 70
                elif stem in wanted and len(stem) >= 3:
                    score = 60
                else:
                    words = [w for w in re.split(r"[\s\-_]+", wanted) if len(w) >= 3]
                    if words and all(w in stem for w in words):
                        score = 50
                if score > best_score:
                    best_score = score
                    best_path = str(lnk)
        except OSError:
            continue
    return best_path


def open_app(app: str, query: str = "") -> str:
    """Launch an app or site from the fixed allow-list (never arbitrary commands)."""
    _require_windows()
    key = str(app).lower().strip()
    spec = APP_WHITELIST.get(key)
    if spec is None:
        raise ValueError("app is not allowed")
    if key == "yandex_music_search" and not str(query or "").strip():
        # No song/artist given: just open the desktop app instead of an empty web search.
        key = "yandex_music"
        spec = APP_WHITELIST[key]
    if spec.get("start_menu"):
        name = re.sub(r"[\x00-\x1f\x7f]", "", str(query or ""))[:80].strip()
        if not name:
            raise ValueError("Не указано название приложения")
        lnk = _find_shortcut_fuzzy(name)
        if not lnk:
            raise RuntimeError(f"Не нашла приложение «{name}». Проверьте название или запустите вручную.")
        os.startfile(lnk)  # noqa: S606 - shortcut from the user's own Start Menu
        return f"Запускаю: {Path(lnk).stem}"
    if spec.get("web"):
        raw_url = re.sub(r"[\x00-\x1f\x7f\s]", "", str(query or ""))[:500]
        if not raw_url:
            raise ValueError("Не указан адрес сайта")
        if not raw_url.lower().startswith(("http://", "https://")):
            raw_url = "https://" + raw_url
        parsed_url = urlparse(raw_url)
        if not parsed_url.netloc or "." not in parsed_url.netloc:
            raise ValueError("Некорректный адрес сайта")
        webbrowser.open(raw_url)
        return f"Открываю сайт: {parsed_url.netloc}"
    title = spec["title"]
    want_play = bool(spec.get("play"))
    already_running = bool(_app_processes(spec)) if want_play else False
    launched = False
    for candidate in spec.get("paths", []):
        path = Path(os.path.expandvars(candidate))
        if path.is_file():
            os.startfile(str(path))  # noqa: S606 - allow-listed path
            launched = True
            break
    if not launched:
        names = spec.get("names", [])
        if names:
            lnk = _start_menu_shortcut(names)
            if lnk:
                os.startfile(lnk)  # noqa: S606 - shortcut found by allow-listed name
                launched = True
    if launched:
        if want_play:
            # Already open: just send Play (1 s is enough for the window to take focus).
            time.sleep(1.0 if already_running else 3.0)
            perform_action("playpause")
            return f"Включаю музыку: {title}"
        return f"Запускаю: {title}"
    if spec.get("exe"):
        subprocess.Popen([spec["exe"]], close_fds=True)
        return f"Запускаю: {title}"
    if spec.get("uri"):
        os.startfile(spec["uri"])  # noqa: S606 - fixed ms-settings URI
        return f"Открываю: {title}"
    url = str(spec.get("url", ""))
    if url:
        clean_query = re.sub(r"[\x00-\x1f\x7f]", "", str(query or ""))[:200].strip()
        is_search = "{q}" in url
        url = url.replace("{q}", quote_plus(clean_query))
        webbrowser.open(url)
        if is_search and clean_query:
            return f"Ищу: {clean_query}"
        return f"Открываю: {title}"
    raise RuntimeError(f"Не найдено приложение: {title}. Установите его или запустите вручную.")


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


def _clipboard_history_records() -> list[dict]:
    raw = CFG.get("clipboard_history", [])
    if not isinstance(raw, list):
        return []
    result = []
    for item in raw:
        if isinstance(item, dict) and item.get("id") and isinstance(item.get("text"), str) and item["text"].strip():
            result.append({"id": str(item["id"]), "text": item["text"][:100_000], "created": int(item.get("created", 0) or 0)})
    return result[:20]


def _remember_clipboard(text: str) -> None:
    value = str(text or "")[:100_000]
    if not value.strip():
        return
    with _lock:
        items = _clipboard_history_records()
        if items and items[0].get("text") == value:
            return
        items = [item for item in items if item.get("text") != value]
        items.insert(0, {"id": "c-" + secrets.token_hex(5), "text": value, "created": int(time.time())})
        CFG["clipboard_history"] = items[:20]
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))


def delete_clipboard_history_item(item_id: str) -> None:
    wanted = re.sub(r"[^A-Za-z0-9_-]", "", str(item_id or ""))[:40]
    with _lock:
        items = _clipboard_history_records()
        kept = [item for item in items if item.get("id") != wanted]
        if len(kept) == len(items):
            raise ValueError("Запись истории не найдена")
        CFG["clipboard_history"] = kept
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))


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


def media_payload() -> dict:
    """Playback state (Windows SMTC when available) — never raises."""
    if jarvis is None:
        return {"available": False, "source": "none", "app": "", "title": "", "artist": "",
                "album": "", "playing": None, "detail": "JARVIS-модуль недоступен"}
    try:
        return jarvis.media_info()
    except Exception as exc:
        return {"available": False, "source": "none", "app": "", "title": "", "artist": "",
                "album": "", "playing": None, "detail": "Нет данных: " + str(exc)}


def dashboard_data() -> dict:
    """One compact payload for the Android command centre (home screen)."""
    status = live_status()
    stats = system_stats()
    monitors: list = []
    windows: list = []
    if jarvis is not None:
        try:
            monitors = jarvis.list_monitors()
        except Exception:
            monitors = []
        try:
            windows = jarvis.list_windows()[:8]
        except Exception:
            windows = []
    volume = None
    if jarvis is not None:
        try:
            volume = jarvis.get_volume()
        except Exception:
            volume = None
    # Active monitor = the monitor containing the foreground window (or the primary one).
    active_monitor = None
    if monitors:
        fg_win = next((w for w in windows if w.get("foreground")), None)
        if fg_win is not None and fg_win.get("width", 0) > 0:
            cx = fg_win.get("left", 0) + fg_win.get("width", 0) / 2.0
            cy = fg_win.get("top", 0) + fg_win.get("height", 0) / 2.0
            for monitor in monitors:
                left = monitor.get("x", 0)
                top = monitor.get("y", 0)
                if left <= cx < left + monitor.get("width", 0) and top <= cy < top + monitor.get("height", 0):
                    active_monitor = monitor.get("index")
                    break
        if active_monitor is None:
            active_monitor = next((m.get("index") for m in monitors if m.get("primary")), monitors[0].get("index"))
    return {
        "ok": True,
        "hostname": SERVER_NAME,
        "version": VERSION,
        "status": status,
        "stats": stats,
        "monitors": monitors,
        "active_monitor": active_monitor,
        "windows": windows,
        "media": media_payload(),
        "volume": volume,
        "activity": recent_activity(10),
    }


def resource_file(*parts: str) -> Path:
    """Resolve files bundled by PyInstaller or stored beside server.py."""
    bundle = getattr(sys, "_MEIPASS", "")
    root = Path(bundle) if bundle else Path(__file__).resolve().parent
    return root.joinpath(*parts)


class WebRemoteAccess:
    """Optional Quick Tunnel for the browser panel.

    The tunnel only forwards HTTPS to this process. PIN login, session tokens and
    all action allow-lists remain enforced here. The public URL is never written
    to logs or activity history.
    """

    URL_RE = re.compile(r"https://[a-z0-9-]+\.trycloudflare\.com", re.I)
    # Free localhost.run tunnels currently use a generated hostname directly under
    # *.localhost.run (older accounts used *.lhr.life / *.lhr.run). Documentation
    # links in the SSH banner also contain localhost.run and must not be mistaken
    # for the tunnel URL.
    SSH_URL_RE = re.compile(
        r"(?:https://)?([a-z0-9][a-z0-9.-]*\.(?:localhost\.run|lhr\.life|lhr\.run))",
        re.I,
    )
    SSH_RESERVED_HOSTS = {
        "localhost.run", "www.localhost.run", "admin.localhost.run", "docs.localhost.run",
        "api.localhost.run", "status.localhost.run", "support.localhost.run", "blog.localhost.run",
        "lhr.life", "app.lhr.life", "www.lhr.life", "admin.lhr.life", "docs.lhr.life",
        "lhr.run", "app.lhr.run", "www.lhr.run", "admin.lhr.run", "docs.lhr.run",
    }
    ANSI_RE = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
    RETRY_INITIAL_SECONDS = 5.0
    RETRY_MAX_SECONDS = 60.0

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._process: subprocess.Popen | None = None
        self._worker: threading.Thread | None = None
        self._state = "off"
        self._url = ""
        self._message = "Внешний доступ выключен"
        self._stopping = False
        self._detected_url = ""
        self._registered = False
        self._last_lines: deque[str] = deque(maxlen=6)
        self._provider = "Cloudflare Quick Tunnel"
        self._provider_version = WEB_CLOUDFLARED_VERSION
        self._bridge_server = None
        self._bridge_thread: threading.Thread | None = None

    @property
    def binary_path(self) -> Path:
        return CONFIG_DIR / "tools" / "cloudflared.exe"

    @staticmethod
    def _file_sha256(path: Path) -> str:
        digest = hashlib.sha256()
        with path.open("rb") as source:
            while chunk := source.read(1024 * 1024):
                digest.update(chunk)
        return digest.hexdigest()

    def _valid_binary(self) -> bool:
        try:
            return self.binary_path.is_file() and self._file_sha256(self.binary_path) == WEB_CLOUDFLARED_SHA256
        except OSError:
            return False

    def _download_binary(self) -> None:
        target = self.binary_path
        if self._valid_binary():
            return
        target.parent.mkdir(parents=True, exist_ok=True)
        temp = target.with_suffix(".download")
        digest = hashlib.sha256()
        request = urllib.request.Request(WEB_CLOUDFLARED_URL, headers={"User-Agent": "PCRemote/" + VERSION})
        try:
            with urllib.request.urlopen(request, timeout=45) as response, temp.open("wb") as output:
                total = 0
                while chunk := response.read(1024 * 1024):
                    total += len(chunk)
                    if total > 100 * 1024 * 1024:
                        raise RuntimeError("Загружаемый файл неожиданно большой")
                    digest.update(chunk)
                    output.write(chunk)
            if digest.hexdigest() != WEB_CLOUDFLARED_SHA256:
                raise RuntimeError("Контрольная сумма загруженного cloudflared не совпала")
            os.replace(temp, target)
        finally:
            try:
                temp.unlink(missing_ok=True)
            except OSError:
                pass

    def _set(self, state: str, message: str, url: str | None = None) -> None:
        with self._lock:
            self._state = state
            self._message = message
            if url is not None:
                self._url = url

    def status(self) -> dict:
        with self._lock:
            alive = self._process is not None and self._process.poll() is None
            if self._state == "online" and not alive:
                self._state = "error"
                self._url = ""
                self._message = "Туннель неожиданно остановился"
            return {
                "ok": True,
                "state": self._state,
                "online": self._state == "online" and bool(self._url),
                "url": self._url if self._state == "online" else "",
                "message": self._message,
                "installed": self._valid_binary(),
                "enabled": bool(CFG.get("web_remote_enabled", False)),
                "provider": self._provider,
                "provider_version": self._provider_version,
            }

    def start(self, remember: bool = True) -> dict:
        with self._lock:
            if self._process is not None and self._process.poll() is None:
                return self.status()
            if self._worker is not None and self._worker.is_alive():
                return self.status()
            self._stopping = False
            self._url = ""
            self._detected_url = ""
            self._registered = False
            self._provider = "Cloudflare Quick Tunnel"
            self._provider_version = WEB_CLOUDFLARED_VERSION
            self._last_lines.clear()
            self._state = "downloading"
            self._message = "Готовлю защищённый туннель…"
            if remember:
                CFG["web_remote_enabled"] = True
                try:
                    _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
                except OSError:
                    pass
            self._worker = threading.Thread(target=self._run, name="web-remote", daemon=True)
            self._worker.start()
            return self.status()

    @staticmethod
    def _popen_kwargs() -> dict:
        return {
            "stdin": subprocess.DEVNULL,
            "stdout": subprocess.DEVNULL,
            "stderr": subprocess.PIPE,
            "text": True,
            "encoding": "utf-8",
            "errors": "replace",
            "creationflags": getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0,
        }

    def _start_startup_watchdog(self, process: subprocess.Popen, timeout: float) -> None:
        """Stop a provider that accepted the connection but never became reachable."""
        def watch() -> None:
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                with self._lock:
                    if self._stopping or self._process is not process or self._state == "online":
                        return
                if process.poll() is not None:
                    return
                time.sleep(0.5)
            with self._lock:
                still_current = self._process is process and self._state != "online" and not self._stopping
            if not still_current or process.poll() is not None:
                return
            try:
                process.terminate()
                process.wait(timeout=3)
            except Exception:
                try:
                    process.kill()
                except Exception:
                    pass

        threading.Thread(target=watch, name="web-remote-watchdog", daemon=True).start()

    def _run_cloudflare(self) -> None:
        if not self._valid_binary():
            self._set("downloading", "Загружаю компонент защищённого туннеля…")
            self._download_binary()
        if self._stopping:
            return
        self._set("starting", "Подключаюсь к защищённому шлюзу…")
        origin_scheme = "https" if USE_TLS and FINGERPRINT_SHORT else "http"
        command = [
            str(self.binary_path), "tunnel", "--no-autoupdate",
            "--protocol", "http2",
            "--url", f"{origin_scheme}://127.0.0.1:{PORT}",
        ]
        if origin_scheme == "https":
            command.insert(5, "--no-tls-verify")
        process = subprocess.Popen(command, **self._popen_kwargs())
        with self._lock:
            self._process = process
        self._start_startup_watchdog(process, 50.0)
        if process.stderr is None:
            raise RuntimeError("Не удалось открыть журнал туннеля")
        for raw_line in process.stderr:
            line = raw_line.strip()
            if not line:
                continue
            with self._lock:
                self._last_lines.append(re.sub(r"https?://\S+", "[адрес]", line)[:240])
            match = self.URL_RE.search(line)
            if match and not self._stopping:
                self._detected_url = match.group(0).rstrip("/")
                self._set("starting", "Проверяю подключение через защищённый шлюз…")
            if "Registered tunnel connection" in line and not self._stopping:
                self._registered = True
                if self._detected_url:
                    self._set("online", "Внешний доступ работает", self._detected_url)
                else:
                    self._set("starting", "Получаю внешний адрес…")
            if self._registered and self._detected_url:
                with self._lock:
                    is_online = self._state == "online"
                if not is_online:
                    self._set("online", "Внешний доступ работает", self._detected_url)
        return_code = process.wait()
        if not self._stopping:
            tail = self._last_lines[-1] if self._last_lines else ""
            raise RuntimeError("Шлюз Cloudflare недоступен" + (f": {tail}" if tail else f" (код {return_code})"))

    def _ensure_bridge(self) -> int:
        """Plain HTTP listener on loopback for providers that terminate TLS themselves."""
        with self._lock:
            if self._bridge_server is not None:
                return int(self._bridge_server.server_address[1])
            bridge = Server(("127.0.0.1", 0), Handler, None)
            port = int(bridge.server_address[1])
            thread = threading.Thread(target=bridge.serve_forever, name="web-remote-bridge", daemon=True)
            self._bridge_server = bridge
            self._bridge_thread = thread
            thread.start()
            return port

    def _stop_bridge(self) -> None:
        with self._lock:
            bridge = self._bridge_server
            self._bridge_server = None
            self._bridge_thread = None
        if bridge is not None:
            try:
                bridge.shutdown()
                bridge.server_close()
            except Exception:
                pass

    @staticmethod
    def _find_ssh() -> str:
        candidates = [
            Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "OpenSSH" / "ssh.exe",
        ]
        discovered = shutil.which("ssh")
        if discovered:
            candidates.insert(0, Path(discovered))
        for candidate in candidates:
            if candidate.is_file():
                return str(candidate)
        return ""

    def _run_localhost_run(self) -> None:
        ssh = self._find_ssh()
        if not ssh:
            raise RuntimeError("не найден клиент OpenSSH")
        bridge_port = self._ensure_bridge()
        CONFIG_DIR.mkdir(parents=True, exist_ok=True)
        known_hosts = CONFIG_DIR / "known_hosts"
        command = [
            ssh, "-T", "-o", "BatchMode=yes", "-o", "StrictHostKeyChecking=accept-new",
            "-o", f"UserKnownHostsFile={known_hosts}", "-o", "ServerAliveInterval=30",
            "-o", "ServerAliveCountMax=3", "-o", "ExitOnForwardFailure=yes",
            "-R", f"80:127.0.0.1:{bridge_port}", "nokey@localhost.run",
        ]
        # localhost.run prints the assigned public hostname to stdout while SSH
        # diagnostics go to stderr. Merge both streams; otherwise the ready URL
        # is discarded and the UI stays in "starting" forever.
        kwargs = self._popen_kwargs()
        kwargs["stdout"] = subprocess.PIPE
        kwargs["stderr"] = subprocess.STDOUT
        process = subprocess.Popen(command, **kwargs)
        with self._lock:
            self._process = process
        self._start_startup_watchdog(process, 40.0)
        if process.stdout is None:
            raise RuntimeError("Не удалось открыть журнал резервного туннеля")
        for raw_line in process.stdout:
            line = self.ANSI_RE.sub("", raw_line).strip()
            if not line:
                continue
            with self._lock:
                self._last_lines.append(re.sub(r"https?://\S+", "[адрес]", line)[:240])
            match = self.SSH_URL_RE.search(line)
            if match and not self._stopping:
                url = match.group(1).rstrip("/.,")
                if not url.lower().startswith("https://"):
                    url = "https://" + url
                host = (urlparse(url).hostname or "").lower()
                if host not in self.SSH_RESERVED_HOSTS and not host.startswith("docs."):
                    self._detected_url = url
                    self._set("online", "Внешний доступ работает", url)
        return_code = process.wait()
        if not self._stopping:
            tail = self._last_lines[-1] if self._last_lines else ""
            raise RuntimeError("резервный шлюз остановился" + (f": {tail}" if tail else f" (код {return_code})"))

    def _run(self) -> None:
        retry_delay = self.RETRY_INITIAL_SECONDS
        try:
            while not self._stopping and bool(CFG.get("web_remote_enabled", False)):
                with self._lock:
                    self._url = ""
                    self._detected_url = ""
                    self._registered = False
                    self._provider = "Cloudflare Quick Tunnel"
                    self._provider_version = WEB_CLOUDFLARED_VERSION
                    self._last_lines.clear()
                self._set("starting", "Запускаю защищённый туннель…", "")
                failure: Exception | None = None
                try:
                    try:
                        self._run_cloudflare()
                    except Exception as primary:
                        if self._stopping:
                            break
                        self._set("starting", "Основной шлюз недоступен — включаю резервный…", "")
                        self._provider = "localhost.run SSH Tunnel"
                        self._provider_version = "OpenSSH"
                        try:
                            self._run_localhost_run()
                        except Exception as fallback:
                            failure = RuntimeError(str(fallback)[:220] or "Резервный шлюз недоступен")
                except Exception as exc:
                    failure = exc
                if self._stopping:
                    break
                was_online = self._state == "online"
                if was_online:
                    retry_delay = self.RETRY_INITIAL_SECONDS
                if failure is None:
                    failure = RuntimeError("Соединение с туннелем оборвалось" if was_online else "Туннель не запустился")
                detail = str(failure)[:200] or "Туннель недоступен"
                with self._lock:
                    self._state = "reconnecting"
                    self._url = ""
                    self._detected_url = ""
                    self._registered = False
                    self._message = f"{detail}. Переподключение через {int(retry_delay)} с"
                deadline = time.monotonic() + retry_delay
                while not self._stopping and time.monotonic() < deadline:
                    time.sleep(min(0.5, max(0.0, deadline - time.monotonic())))
                retry_delay = min(self.RETRY_MAX_SECONDS, retry_delay * 2)
        finally:
            with self._lock:
                if self._process is not None and self._process.poll() is not None:
                    self._process = None
                if self._stopping or not CFG.get("web_remote_enabled", False):
                    self._state = "off"
                    self._url = ""
                    self._message = "Внешний доступ выключен"
            self._stop_bridge()

    def stop(self, remember: bool = True) -> dict:
        with self._lock:
            self._stopping = True
            process = self._process
            if remember:
                CFG["web_remote_enabled"] = False
                try:
                    _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
                except OSError:
                    pass
        if process is not None and process.poll() is None:
            try:
                process.terminate()
                process.wait(timeout=5)
            except Exception:
                try:
                    process.kill()
                except Exception:
                    pass
        self._detected_url = ""
        self._registered = False
        self._stop_bridge()
        self._set("off", "Внешний доступ выключен", "")
        return self.status()


web_remote = WebRemoteAccess()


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

    def send_web_file(self, name: str, content_type: str) -> None:
        path = resource_file("web", name)
        try:
            data = path.read_bytes()
        except OSError:
            return self.fail(404, "Файл веб-панели не найден")
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-cache")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Permissions-Policy", "camera=(), geolocation=(), microphone=(self)")
        self.send_header(
            "Content-Security-Policy",
            "default-src 'self'; img-src 'self' blob: data:; style-src 'self'; "
            "script-src 'self'; worker-src 'self'; manifest-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; "
            "frame-ancestors 'none'; form-action 'self'",
        )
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
        address = self.client_address[0] if self.client_address else "unknown"
        # Quick Tunnel terminates at loopback and supplies the visitor address.
        # Without this, every internet visitor would share one rate-limit bucket.
        if address in ("127.0.0.1", "::1") and self.headers.get("Cf-Ray"):
            forwarded = self.headers.get("CF-Connecting-IP", "").strip()
            try:
                return str(ipaddress.ip_address(forwarded))
            except ValueError:
                pass
        if address in ("127.0.0.1", "::1") and "localhost.run" in web_remote.status().get("provider", ""):
            forwarded = self.headers.get("X-Forwarded-For", "").split(",", 1)[0].strip()
            try:
                return str(ipaddress.ip_address(forwarded))
            except ValueError:
                pass
        return address

    # -- GET ---------------------------------------------------------------

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        try:
            if parsed.path in ("/", "/index.html"):
                return self.send_web_file("index.html", "text/html; charset=utf-8")
            if parsed.path == "/sw.js":
                return self.send_web_file("sw.js", "text/javascript; charset=utf-8")
            if parsed.path == "/web/app.css":
                return self.send_web_file("app.css", "text/css; charset=utf-8")
            if parsed.path == "/web/app.js":
                return self.send_web_file("app.js", "text/javascript; charset=utf-8")
            if parsed.path == "/web/manifest.webmanifest":
                return self.send_web_file("manifest.webmanifest", "application/manifest+json; charset=utf-8")
            if parsed.path in ("/web/icon.svg", "/favicon.ico"):
                return self.send_web_file("icon.svg", "image/svg+xml; charset=utf-8")
            if parsed.path == "/health":
                return self.send_json(200, {
                    "ok": True,
                    "name": APP_NAME,
                    "version": VERSION,
                    "tls": bool(USE_TLS and FINGERPRINT_SHORT),
                    "hostname": SERVER_NAME,
                    "fingerprint": FINGERPRINT_SHORT,
                    "time": int(now()),
                    "boot": BOOT_SERVER,
                    "jarvis": jarvis is not None,
                })
            if not self.require_session():
                return
            if parsed.path == "/api/web-remote":
                return self.send_json(200, web_remote.status())
            if parsed.path == "/api/info":
                return self.send_json(200, {
                    "ok": True, "name": APP_NAME, "version": VERSION, "hostname": SERVER_NAME,
                    "tls": bool(USE_TLS and FINGERPRINT_SHORT), "fingerprint": FINGERPRINT_SHORT,
                    "upload_dir": str(UPLOAD_DIR), "max_upload_mb": MAX_UPLOAD // (1024 * 1024),
                    "shutdown_delay": SHUTDOWN_DELAY, "boot": BOOT_SERVER,
                })
            if parsed.path == "/api/status":
                return self.send_json(200, {
                    "ok": True, "status": live_status(), "activity": recent_activity(),
                    "version": VERSION, "hostname": SERVER_NAME,
                })
            if parsed.path == "/api/dashboard":
                return self.send_json(200, dashboard_data())
            if parsed.path == "/api/update/check":
                try:
                    return self.send_json(200, check_for_update())
                except Exception as exc:
                    return self.fail(502, "Не удалось проверить обновления: " + str(exc)[:200])
            if parsed.path == "/api/app/update":
                current = parse_qs(parsed.query).get("version", [""])[0]
                try:
                    return self.send_json(200, check_app_update(current))
                except Exception as exc:
                    return self.fail(502, "Не удалось проверить обновления приложения: " + str(exc)[:200])
            if parsed.path == "/api/app/apk":
                try:
                    apk_path = get_app_apk()
                    data = apk_path.read_bytes()
                except Exception as exc:
                    return self.fail(502, "Не удалось скачать обновление приложения: " + str(exc)[:200])
                self.send_response(200)
                self.send_header("Content-Type", "application/vnd.android.package-archive")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                try:
                    self.wfile.write(data)
                except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
                    self.close_connection = True
                return
            if parsed.path == "/api/media":
                return self.send_json(200, {"ok": True, "media": media_payload()})
            if parsed.path == "/api/power":
                return self.send_json(200, {"ok": True, "power": power_state()})
            if parsed.path == "/api/stats":
                return self.send_json(200, {"ok": True, "stats": system_stats()})
            if parsed.path == "/api/monitors":
                if jarvis is None:
                    return self.fail(501, "JARVIS-модуль недоступен на сервере")
                monitors = jarvis.list_monitors()
                return self.send_json(200, {"ok": True, "monitors": monitors, "count": len(monitors)})
            if parsed.path == "/api/brightness":
                if jarvis is None:
                    return self.fail(501, "JARVIS-модуль недоступен на сервере")
                return self.send_json(200, jarvis.get_brightness())
            if parsed.path == "/api/windows":
                if jarvis is None:
                    return self.fail(501, "JARVIS-модуль недоступен на сервере")
                windows = jarvis.list_windows()
                return self.send_json(200, {"ok": True, "windows": windows[:80], "count": len(windows)})
            if parsed.path == "/api/apps":
                if jarvis is None:
                    return self.fail(501, "JARVIS-модуль недоступен на сервере")
                query = parse_qs(parsed.query).get("q", [""])[0]
                apps = jarvis.search_apps(query, 10) if query else jarvis.app_index()[:60]
                return self.send_json(200, {"ok": True, "apps": [{"name": a["name"], "exe": a.get("exe", "")} for a in apps]})
            if parsed.path == "/api/clipboard/history":
                return self.send_json(200, {"ok": True, "items": _clipboard_history_records()})
            if parsed.path == "/api/clipboard":
                clipboard_text = read_clipboard()[:100_000]
                _remember_clipboard(clipboard_text)
                return self.send_json(200, {"ok": True, "text": clipboard_text})
            if parsed.path == "/api/routines":
                return self.send_json(200, {"ok": True, "routines": _routine_records()})
            if parsed.path == "/api/memory":
                return self.send_json(200, {"ok": True, "notes": _memory_records()})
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
                    self.client_ip(), str(body.get("pin", "")), device_id, device_name,
                    remember_device=not bool(body.get("session_only", False)),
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
            if parsed.path == "/api/web-remote/start":
                return self.send_json(200, web_remote.start(remember=True))
            if parsed.path == "/api/web-remote/stop":
                return self.send_json(200, web_remote.stop(remember=True))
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
                note_activity("Введён текст (" + str(len(text)) + " симв.)")
                return self.send_json(200, {"ok": True, "detail": "Текст введён"})
            if parsed.path == "/api/key":
                body = json_body(self)
                raw_key = str(body.get("key", ""))
                perform_key(raw_key)
                note_activity("Клавиша: " + raw_key.lower())
                return self.send_json(200, {"ok": True, "detail": "Клавиша " + raw_key.lower()})
            if parsed.path == "/api/action":
                body = json_body(self)
                raw_action = str(body.get("action", ""))
                try:
                    detail = run_action(raw_action)
                except Exception as exc:
                    note_activity(f"{raw_action}: {exc}", ok=False)
                    raise
                note_activity(detail or raw_action)
                response = {"ok": True, "detail": detail}
                if raw_action.strip().lower() == "screenshot":
                    prefix = "Скриншот сохранён: "
                    if str(detail).startswith(prefix):
                        response["file"] = str(detail)[len(prefix):]
                return self.send_json(200, response)
            if parsed.path == "/api/routines":
                body = json_body(self, 128 * 1024)
                saved = save_routine(body)
                note_activity("Сохранён сценарий: " + saved["name"])
                return self.send_json(200, {"ok": True, "routine": saved, "detail": "Сценарий сохранён"})
            if parsed.path == "/api/routines/run":
                body = json_body(self, 32 * 1024)
                result = run_routine(str(body.get("id", "")), str(body.get("name", "")))
                return self.send_json(200, result)
            if parsed.path == "/api/memory":
                body = json_body(self, 32 * 1024)
                saved = add_memory_note(str(body.get("text", "")))
                note_activity("JARVIS запомнил заметку")
                return self.send_json(200, {"ok": True, "note": saved, "detail": "Заметка сохранена"})
            if parsed.path == "/api/open":
                body = json_body(self)
                app_id = str(body.get("app", ""))
                query = str(body.get("query", ""))
                closing = bool(body.get("close"))
                try:
                    detail = close_app(app_id) if closing else open_app(app_id, query)
                except Exception as exc:
                    note_activity(f"{'Закрыть' if closing else 'Открыть'} {app_id}: {exc}", ok=False)
                    raise
                note_activity(detail)
                return self.send_json(200, {"ok": True, "detail": detail})
            # ---- JARVIS 4.0: apps, windows, monitors, audio, media, files, system ----
            if parsed.path.startswith("/api/apps/") or parsed.path.startswith("/api/windows/") \
                    or parsed.path in ("/api/volume", "/api/brightness", "/api/media", "/api/files/open", "/api/files/search",
                                       "/api/files/mkdir", "/api/files/rename", "/api/files/move", "/api/system"):
                if jarvis is None:
                    return self.fail(501, "JARVIS-модуль недоступен на сервере")
                body = json_body(self)
                try:
                    if parsed.path == "/api/apps/open":
                        name = str(body.get("name", ""))
                        new_instance = bool(body.get("new_instance"))
                        monitor = body.get("monitor")
                        result = jarvis.open_app(name, new_instance=new_instance,
                                                 monitor=str(monitor) if monitor not in (None, "") else None)
                    elif parsed.path == "/api/apps/close":
                        result = jarvis.close_application(str(body.get("name", "")))
                    elif parsed.path == "/api/windows/move":
                        query = str(body.get("app", "") or body.get("title", "")).strip()
                        active = bool(body.get("active"))
                        win = jarvis.find_window(query or None, active=active)
                        if win is None:
                            raise RuntimeError("Не нашёл подходящее окно" + (f" для «{query}»" if query else ""))
                        result = jarvis.move_window(win["hwnd"], body.get("monitor", "next"),
                                                    str(body.get("mode", "normal")))
                        result["app"] = win["process"]
                        result["detail"] = (f"Переместил {win['title']} на монитор {result['monitor']}"
                                            + ("" if result["verified"] else " (проверка не подтвердила перемещение)"))
                    elif parsed.path == "/api/windows/action":
                        action = str(body.get("action", "")).lower().strip()
                        if action in ("minimize_all", "show_desktop"):
                            result = jarvis.minimize_all()
                        else:
                            query = str(body.get("app", "") or body.get("title", "")).strip()
                            active = bool(body.get("active"))
                            win = jarvis.find_window(query or None, active=active)
                            if win is None:
                                raise RuntimeError("Не нашёл подходящее окно" + (f" для «{query}»" if query else ""))
                            result = jarvis.window_action(win["hwnd"], action)
                            result["app"] = win["process"]
                            result["detail"] = {"maximize": f"Развернул {win['title']}",
                                                "minimize": f"Свернул {win['title']}",
                                                "restore": f"Восстановил {win['title']}",
                                                "close": f"Закрыл {win['title']}",
                                                "focus": f"Активировал {win['title']}",
                                                "topmost": f"Закрепил {win['title']} поверх остальных окон",
                                                "not_topmost": f"Снял закрепление окна {win['title']}"}.get(action, "Готово")
                    elif parsed.path == "/api/volume":
                        app_name = str(body.get("app", "")).strip()
                        if "mute" in body and body.get("mute") is not None:
                            muted = bool(body.get("mute"))
                            result = jarvis.set_app_volume(app_name, muted=muted) if app_name else jarvis.mute_volume(muted)
                        elif "level" in body and body.get("level") is not None:
                            level = int(body.get("level"))
                            result = jarvis.set_app_volume(app_name, level=level) if app_name else jarvis.set_volume(level)
                        elif "delta" in body and body.get("delta") is not None:
                            delta = max(-100, min(100, int(body.get("delta"))))
                            if app_name:
                                raise ValueError("Изменение на шаг для приложения не поддерживается — укажите уровень")
                            current = jarvis.get_volume()["level"]
                            result = jarvis.set_volume(current + delta)
                        else:
                            result = jarvis.get_volume()
                    elif parsed.path == "/api/brightness":
                        if "level" not in body and "delta" not in body:
                            result = jarvis.get_brightness()
                        elif "delta" in body and body.get("delta") is not None:
                            delta = max(-100, min(100, int(body.get("delta"))))
                            monitor = body.get("monitor")
                            monitor_index = int(monitor) if monitor not in (None, "") else None
                            result = jarvis.adjust_brightness(delta, monitor_index)
                        else:
                            monitor = body.get("monitor")
                            monitor_index = int(monitor) if monitor not in (None, "") else None
                            result = jarvis.set_brightness(int(body.get("level")), monitor_index)
                    elif parsed.path == "/api/media":
                        result = jarvis.media_control(str(body.get("action", "")))
                    elif parsed.path == "/api/files/open":
                        result = jarvis.open_folder(str(body.get("folder", "")))
                    elif parsed.path == "/api/files/search":
                        result = jarvis.search_files(str(body.get("query", "")))
                    elif parsed.path == "/api/files/mkdir":
                        result = jarvis.mkdir(str(body.get("parent", "")), str(body.get("name", "")))
                    elif parsed.path == "/api/files/rename":
                        if not body.get("confirm"):
                            raise ValueError("Требуется подтверждение переименования")
                        result = jarvis.rename_path(str(body.get("path", "")), str(body.get("new_name", "")))
                    elif parsed.path == "/api/files/move":
                        if not body.get("confirm"):
                            raise ValueError("Требуется подтверждение перемещения")
                        result = jarvis.move_path(str(body.get("path", "")), str(body.get("destination", "")))
                    else:
                        result = jarvis.open_system(str(body.get("what", "")))
                except Exception as exc:
                    note_activity(f"JARVIS {parsed.path}: {exc}", ok=False)
                    raise
                detail = str(result.get("detail", "Готово"))
                note_activity(detail)
                result["ok"] = True
                result["detail"] = detail
                return self.send_json(200, result)
            if parsed.path == "/api/update/apply":
                try:
                    result = apply_update()
                except Exception as exc:
                    return self.fail(400, "Не удалось установить обновление: " + str(exc)[:200])
                return self.send_json(200, result)
            if parsed.path == "/api/ai":
                # OpenAI-compatible AI request proxied through the PC (helps when the
                # mobile network blocks the AI provider). The API key is never logged.
                body = json_body(self, 256 * 1024)
                target = str(body.get("url", "")).strip()
                key = str(body.get("key", "")).strip()
                payload = body.get("payload")
                method = str(body.get("method", "POST")).upper()
                if method not in ("GET", "POST"):
                    method = "POST"
                if not target.startswith(("https://", "http://")):
                    return self.fail(400, "Недопустимый адрес API ИИ")
                if method == "POST" and not isinstance(payload, dict):
                    return self.fail(400, "Некорректный запрос к ИИ")
                data = json.dumps(payload, ensure_ascii=False).encode("utf-8") if method == "POST" else None
                req = urllib.request.Request(target, data=data, method=method, headers={
                    "Content-Type": "application/json",
                    "Authorization": "Bearer " + key,
                    "User-Agent": "PCRemote/" + VERSION,
                })
                code = 0
                text = ""
                try:
                    with urllib.request.urlopen(req, timeout=25) as resp:
                        code = resp.status
                        text = resp.read(2 * 1024 * 1024).decode("utf-8", "replace")
                except urllib.error.HTTPError as err:
                    code = err.code
                    try:
                        text = err.read(256 * 1024).decode("utf-8", "replace")
                    except Exception:
                        text = ""
                except Exception as exc:
                    note_activity("ИИ через ПК: нет доступа к API (" + str(exc)[:120] + ")", ok=False)
                    return self.fail(502, "ПК не смог подключиться к API ИИ: " + str(exc)[:160])
                note_activity("ИИ через ПК: HTTP " + str(code), ok=200 <= code < 300)
                return self.send_json(200, {"ok": True, "code": code, "response": text[:2000000]})
            if parsed.path == "/api/tts":
                # OpenAI-compatible speech synthesis. Audio is relayed to the phone as
                # bytes and is never stored on the PC. Keys are never logged.
                body = json_body(self, 256 * 1024)
                target = str(body.get("url", "")).strip()
                parsed_target = urlparse(target)
                if parsed_target.scheme not in ("http", "https") or not parsed_target.netloc:
                    return self.fail(400, "Недопустимый адрес озвучки")
                key = str(body.get("key", "")).strip()
                payload = body.get("payload")
                if not isinstance(payload, dict):
                    return self.fail(400, "Некорректный запрос озвучки")
                model = str(payload.get("model", "")).strip()
                voice = str(payload.get("voice", "")).strip()
                speech = str(payload.get("input", "")).strip()
                response_format = str(payload.get("response_format", "mp3")).strip().lower()
                instructions = str(payload.get("instructions", "")).strip()
                if not model or not voice or not speech:
                    return self.fail(400, "Укажите модель, голос и текст")
                if len(model) > 120 or len(voice) > 64:
                    return self.fail(400, "Слишком длинное имя модели или голоса")
                if len(speech) > 4096:
                    return self.fail(400, "Текст для озвучки длиннее 4096 символов")
                if len(instructions) > 500:
                    return self.fail(400, "Описание характера голоса длиннее 500 символов")
                if response_format not in ("mp3", "opus", "aac", "flac", "wav", "pcm"):
                    return self.fail(400, "Неподдерживаемый формат аудио")
                try:
                    speed = float(payload.get("speed", 1.0))
                except (TypeError, ValueError):
                    return self.fail(400, "Некорректная скорость голоса")
                if not 0.25 <= speed <= 4.0:
                    return self.fail(400, "Скорость голоса должна быть от 0.25 до 4.0")
                upstream_payload = {
                    "model": model,
                    "voice": voice,
                    "input": speech,
                    "response_format": response_format,
                    "speed": speed,
                }
                if instructions:
                    upstream_payload["instructions"] = instructions
                data = json.dumps(upstream_payload, ensure_ascii=False).encode("utf-8")
                headers = {
                    "Content-Type": "application/json",
                    "Accept": "audio/*",
                    "User-Agent": "PCRemote/" + VERSION,
                }
                if key:
                    headers["Authorization"] = "Bearer " + key
                req = urllib.request.Request(target, data=data, method="POST", headers=headers)
                audio = b""
                content_type = ""
                try:
                    with urllib.request.urlopen(req, timeout=45) as resp:
                        content_type = str(resp.headers.get("Content-Type", "") or "").split(";", 1)[0].strip().lower()
                        audio = resp.read(8 * 1024 * 1024 + 1)
                except urllib.error.HTTPError as err:
                    raw_error = b""
                    try:
                        raw_error = err.read(64 * 1024)
                    except Exception:
                        pass
                    message = ""
                    try:
                        parsed_error = json.loads(raw_error.decode("utf-8", "replace"))
                        detail = parsed_error.get("error") if isinstance(parsed_error, dict) else None
                        if isinstance(detail, dict):
                            message = str(detail.get("message", ""))
                        elif isinstance(detail, str):
                            message = detail
                        if not message and isinstance(parsed_error, dict):
                            message = str(parsed_error.get("message", ""))
                    except Exception:
                        message = ""
                    message = " ".join(message.split())[:240]
                    note_activity("Озвучка через ПК: HTTP " + str(err.code), ok=False)
                    suffix = ": " + message if message else ""
                    return self.fail(502, "Сервис озвучки вернул HTTP " + str(err.code) + suffix)
                except Exception as exc:
                    note_activity("Озвучка через ПК: нет доступа к API (" + str(exc)[:120] + ")", ok=False)
                    return self.fail(502, "ПК не смог подключиться к сервису озвучки: " + str(exc)[:160])
                if len(audio) > 8 * 1024 * 1024:
                    return self.fail(502, "Сервис озвучки вернул слишком большой файл")
                if not audio:
                    return self.fail(502, "Сервис озвучки вернул пустой ответ")
                if not (content_type.startswith("audio/") or content_type == "application/octet-stream"):
                    return self.fail(502, "Сервис озвучки вернул ответ, не похожий на аудио")
                if content_type == "application/octet-stream":
                    content_type = {
                        "mp3": "audio/mpeg", "opus": "audio/ogg", "aac": "audio/aac",
                        "flac": "audio/flac", "wav": "audio/wav", "pcm": "audio/pcm",
                    }.get(response_format, "audio/mpeg")
                self.send_response(200)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(audio)))
                self.send_header("Cache-Control", "no-store")
                self.send_header("X-Content-Type-Options", "nosniff")
                self.end_headers()
                try:
                    self.wfile.write(audio)
                except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
                    self.close_connection = True
                return
            if parsed.path == "/api/clientlog":
                # Diagnostics sent by the Android app (voice errors, crash stack traces).
                body = json_body(self)
                text = str(body.get("text", ""))[:1500]
                note_activity("APP: " + text, ok=False)
                return self.send_json(200, {"ok": True})
            if parsed.path == "/api/windows_password":
                body = json_body(self)
                password = str(body.get("password", ""))
                if len(password) > 256:
                    return self.fail(400, "Слишком длинный пароль")
                if password:
                    CFG["win_password_dpapi"] = protect_secret(password)
                else:
                    CFG.pop("win_password_dpapi", None)
                _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
                agent = agent_call("POST", "/password", {"password": password}, timeout=4.0)
                detail = "Пароль Windows сохранён" if password else "Пароль Windows удалён"
                if agent is None and password:
                    detail += " (агент разблокировки не запущен — разблокировка с экрана входа недоступна)"
                note_activity(detail)
                return self.send_json(200, {
                    "ok": True, "detail": detail, "win_password_set": bool(password),
                    "agent": agent is not None,
                })
            if parsed.path == "/api/autologon":
                body = json_body(self)
                enabled = bool(body.get("enabled"))
                result = agent_call("POST", "/autologon", {"enabled": enabled}, timeout=6.0)
                if result is None:
                    return self.fail(400, "Агент разблокировки не запущен. Запустите на ПК INSTALL-UNLOCK-AGENT.bat от имени администратора.")
                if not result.get("ok"):
                    return self.fail(400, str(result.get("error") or "Не удалось изменить автовход"))
                note_activity(str(result.get("detail") or "Автовход Windows"))
                return self.send_json(200, result)
            if parsed.path == "/api/clipboard":
                body = json_body(self, 256 * 1024)
                text = str(body.get("text", ""))
                if len(text) > 100_000:
                    return self.fail(413, "Текст слишком длинный")
                write_clipboard(text)
                _remember_clipboard(text)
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
            if parsed.path == "/api/routines":
                routine_id = parse_qs(parsed.query).get("id", [""])[0]
                delete_routine(routine_id)
                return self.send_json(200, {"ok": True, "detail": "Сценарий удалён"})
            if parsed.path == "/api/clipboard/history":
                item_id = parse_qs(parsed.query).get("id", [""])[0]
                delete_clipboard_history_item(item_id)
                return self.send_json(200, {"ok": True, "detail": "Запись удалена"})
            if parsed.path == "/api/memory":
                note_id = parse_qs(parsed.query).get("id", [""])[0]
                delete_memory_note(note_id)
                return self.send_json(200, {"ok": True, "detail": "Заметка удалена"})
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
        "Адреса для приложения и браузерной JARVIS-панели (локальная сеть):",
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
    lines.append("Для доступа через интернет: откройте локальный адрес в браузере и включите туннель в разделе «Доступ»,")
    lines.append("либо в Android-приложении выберите «JARVIS в браузере». Порт роутера открывать не нужно.")
    text = "\n".join(lines) + "\n"
    try:
        _atomic_write(INFO_FILE, text)
    except OSError:
        pass
    return text


def main() -> None:
    global CFG, PIN
    if AGENT_MODE:
        run_unlock_agent()
        return
    if TYPE_PASSWORD_MODE:
        run_type_password()
        return
    parser = argparse.ArgumentParser(description=f"{APP_NAME} server {VERSION}")
    parser.add_argument("--reset-pairings", action="store_true", help="Забыть все сопряжённые устройства")
    parser.add_argument("--new-pin", action="store_true", help="Сгенерировать новый PIN")
    parser.add_argument("--no-tls", action="store_true", help="Запустить без HTTPS (не рекомендуется)")
    parser.add_argument("--unlock-agent", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--boot-server", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--type-password", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--config-dir", default="", help=argparse.SUPPRESS)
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
    if (not CONFIG_FILE.exists() or args.new_pin) and not BOOT_SERVER:
        _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
    _load_paired()

    ssl_context = None if args.no_tls else build_ssl_context()
    scheme = "https" if ssl_context is not None else "http"
    if ssl_context is None and USE_TLS and not args.no_tls:
        print("ВНИМАНИЕ: HTTPS недоступен, сервер работает по незашифрованному HTTP.")
        print("Установите зависимости: INSTALL.bat (нужен пакет cryptography).")

    server = None
    for attempt in range(30):
        try:
            server = Server((BIND, PORT), Handler, ssl_context)
            break
        except OSError:
            if attempt == 0:
                print(f"Порт {PORT} занят, ожидание освобождения…", flush=True)
            time.sleep(1.0)
    if server is None:
        raise SystemExit(f"Не удалось занять порт {PORT}")
    if BOOT_SERVER:
        threading.Thread(target=_boot_watch, args=(threading.Event(),), daemon=True).start()
    elif not AGENT_MODE and not TYPE_PASSWORD_MODE:
        threading.Thread(target=_auto_update_loop, daemon=True).start()
        threading.Thread(target=_routine_scheduler_loop, args=(threading.Event(),), name="routine-scheduler", daemon=True).start()
    if RELAY_HOST:
        RelayTunnel(RELAY_LOCAL_HOST or RELAY_HOST, RELAY_PORT, RELAY_ROOM, RELAY_SECRET, PORT, RELAY_INSECURE).start()
        print(f"Встроенный туннель: релей {RELAY_HOST}:{RELAY_PORT}, комната {RELAY_ROOM}", flush=True)
    if CFG.get("web_remote_enabled", False):
        web_remote.start(remember=False)
        print("Внешний доступ к веб-панели: запуск сохранённого туннеля", flush=True)
    if not BOOT_SERVER:
        try:
            _atomic_write(CONFIG_FILE, json.dumps(CFG, ensure_ascii=False, indent=2))
        except OSError:
            pass
    if psutil is not None:
        try:
            psutil.cpu_percent(interval=None)  # prime the counter
        except Exception:
            pass
    if BOOT_SERVER:
        print(f"{APP_NAME} {VERSION}: сервер экрана входа Windows запущен (сессия SYSTEM)", flush=True)
    else:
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
