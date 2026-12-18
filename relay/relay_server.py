#!/usr/bin/env python3
"""PC Remote Control - own relay server (infrastructure part of the system).

The relay lets the Android app reach the Windows server through the internet
without port forwarding. It only pipes encrypted bytes: the Windows server
speaks HTTPS with the Android app end-to-end, and the app pins the server
certificate fingerprint. The relay never sees the PIN or the session token.

Protocol (line based handshake, then raw byte pipe):
    client -> relay:  PCREMOTE-RELAY 1 <host|client> <room> <secret>\\n
    relay  -> client: OK\\n  or  ERR <reason>\\n

Run on any VPS with a public IP:
    python relay_server.py --port 9443 --cert cert.pem --key key.pem
or let it generate a self-signed certificate automatically:
    python relay_server.py --port 9443

Windows server configuration (config.json or environment):
    PCREMOTE_RELAY=relay.example.com:9443:<room>:<secret>
The Android app receives the connection code printed by the Windows server.
"""
from __future__ import annotations

import argparse
import collections
import datetime
import hmac
import ipaddress
import os
import select
import socket
import ssl
import sys
import threading
import time
from pathlib import Path

VERSION = "1.0.0"
MAGIC = "PCREMOTE-RELAY"
PROTO = "1"
MAX_LINE = 256
HOST_POOL_PER_ROOM = 16

_lock = threading.Lock()
_rooms: dict[str, dict] = {}  # room -> {"secret": str, "hosts": deque[socket]}


def log(message: str) -> None:
    sys.stdout.write(f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {message}\n")
    sys.stdout.flush()


def read_line(sock: socket.socket, limit: int = MAX_LINE) -> str:
    data = bytearray()
    while len(data) < limit:
        chunk = sock.recv(1)
        if not chunk:
            break
        data += chunk
        if chunk == b"\n":
            break
    return data.decode("utf-8", "replace").strip()


def send_line(sock: socket.socket, text: str) -> None:
    sock.sendall((text + "\n").encode("utf-8"))


def pipe(a: socket.socket, b: socket.socket) -> None:
    """Pipe bytes in both directions until one side closes."""
    try:
        a.setblocking(False)
        b.setblocking(False)
        sockets = [a, b]
        while True:
            readable, _, _ = select.select(sockets, [], [], 60)
            if not readable:
                continue
            for source in readable:
                target = b if source is a else a
                try:
                    data = source.recv(65536)
                except (BlockingIOError, InterruptedError):
                    continue
                except OSError:
                    return
                if not data:
                    return
                try:
                    target.setblocking(True)
                    target.sendall(data)
                    target.setblocking(False)
                except OSError:
                    return
    finally:
        for sock in (a, b):
            try:
                sock.close()
            except OSError:
                pass


def handle_connection(sock: socket.socket, address) -> None:
    try:
        sock.settimeout(15)
        line = read_line(sock)
        parts = line.split()
        if len(parts) != 5 or parts[0] != MAGIC or parts[1] != PROTO:
            send_line(sock, "ERR bad-request")
            return
        role, room, secret = parts[2], parts[3], parts[4]
        if role not in ("host", "client") or not (4 <= len(room) <= 48) or not (8 <= len(secret) <= 128):
            send_line(sock, "ERR bad-request")
            return
        if role == "host":
            with _lock:
                entry = _rooms.get(room)
                if entry is None:
                    entry = {"secret": secret, "hosts": collections.deque()}
                    _rooms[room] = entry
                elif not hmac.compare_digest(entry["secret"], secret):
                    send_line(sock, "ERR auth")
                    return
                entry["hosts"].append(sock)
                if len(entry["hosts"]) > HOST_POOL_PER_ROOM:
                    old = entry["hosts"].popleft()
                    try:
                        old.close()
                    except OSError:
                        pass
            # The socket stays in the room queue until a client pairs with it.
            # The client handler performs the pairing and pipes the data.
            return

        # role == "client"
        host_sock = None
        with _lock:
            entry = _rooms.get(room)
            if entry is None or not hmac.compare_digest(entry["secret"], secret):
                send_line(sock, "ERR no-host")
                return
            while entry["hosts"]:
                candidate = entry["hosts"].popleft()
                try:
                    send_line(candidate, "OK")
                    host_sock = candidate
                    break
                except OSError:
                    try:
                        candidate.close()
                    except OSError:
                        pass
                    continue
            if host_sock is None:
                if not entry["hosts"]:
                    _rooms.pop(room, None)
                send_line(sock, "ERR no-host")
                return
            send_line(sock, "OK")
        sock.settimeout(None)
        host_sock.settimeout(None)
        log(f"paired room={room} client={address[0]}")
        pipe(sock, host_sock)
        log(f"closed room={room} client={address[0]}")
    except (OSError, ValueError):
        try:
            sock.close()
        except OSError:
            pass


class RelayServer:
    def __init__(self, host: str, port: int, ssl_context: ssl.SSLContext | None):
        self.host = host
        self.port = port
        self.ssl_context = ssl_context
        self.server_socket = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.server_socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.server_socket.bind((host, port))
        self.server_socket.listen(128)
        self.running = True

    def serve_forever(self) -> None:
        while self.running:
            try:
                client, address = self.server_socket.accept()
            except OSError:
                break
            threading.Thread(target=self._handle, args=(client, address), daemon=True).start()

    def _handle(self, client: socket.socket, address) -> None:
        if self.ssl_context is not None:
            try:
                client.settimeout(15)
                client = self.ssl_context.wrap_socket(client, server_side=True)
            except (ssl.SSLError, OSError):
                try:
                    client.close()
                except OSError:
                    pass
                return
        try:
            client.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            client.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
        except OSError:
            pass
        handle_connection(client, address)

    def stop(self) -> None:
        self.running = False
        try:
            self.server_socket.close()
        except OSError:
            pass


def ensure_self_signed(cert_path: Path, key_path: Path) -> None:
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.x509.oid import NameOID

    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "PC Remote Control Relay")])
    moment = datetime.datetime.now(datetime.timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(name).issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(moment - datetime.timedelta(days=1))
        .not_valid_after(moment + datetime.timedelta(days=3650))
        .add_extension(x509.SubjectAlternativeName([
            x509.DNSName(socket.gethostname()),
            x509.DNSName("localhost"),
            x509.IPAddress(ipaddress.ip_address("127.0.0.1")),
        ]), critical=False)
        .sign(key, hashes.SHA256())
    )
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    key_path.write_bytes(key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.TraditionalOpenSSL,
        serialization.NoEncryption(),
    ))


def main() -> None:
    parser = argparse.ArgumentParser(description="PC Remote Control relay server")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=9443)
    parser.add_argument("--cert", default="")
    parser.add_argument("--key", default="")
    parser.add_argument("--plain", action="store_true", help="Без TLS (только для локальных тестов)")
    parser.add_argument("--version", action="version", version=VERSION)
    args = parser.parse_args()

    context = None
    if not args.plain:
        cert_path = Path(args.cert or "relay-cert.pem")
        key_path = Path(args.key or "relay-key.pem")
        if not (cert_path.exists() and key_path.exists()):
            try:
                ensure_self_signed(cert_path, key_path)
                log(f"Создан самоподписанный сертификат: {cert_path}")
            except Exception as exc:
                raise SystemExit(f"Не удалось создать сертификат: {exc}. Укажите --cert и --key.")
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(str(cert_path), str(key_path))

    server = RelayServer(args.host, args.port, context)
    log(f"PC Remote Control Relay {VERSION} слушает {args.host}:{args.port} ({'TLS' if context else 'plain'})")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        log("Остановка релея")
    finally:
        server.stop()


if __name__ == "__main__":
    main()
