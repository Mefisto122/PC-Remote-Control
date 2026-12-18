"""End-to-end test of the relay tunnel (relay_server.py + server.py tunnel).

Usage: python tests/relay_test.py <relay_host> <relay_port> <room> <secret> <pin>

Starts a local loopback proxy (the same approach the Android app uses), which
opens TLS connections to the relay and pipes bytes to it. The test client then
speaks HTTPS end-to-end with the Windows server through that proxy.
"""
from __future__ import annotations

import json
import select
import socket
import ssl
import sys
import threading


def read_line(sock) -> str:
    data = bytearray()
    while len(data) < 256:
        chunk = sock.recv(1)
        if not chunk:
            break
        data += chunk
        if chunk == b"\n":
            break
    return data.decode("utf-8", "replace").strip()


def pipe(a, b) -> None:
    try:
        a.setblocking(False)
        b.setblocking(False)
        while True:
            readable, _, _ = select.select([a, b], [], [], 60)
            for source in readable:
                target = b if source is a else a
                try:
                    data = source.recv(65536)
                except (BlockingIOError, ssl.SSLWantReadError):
                    continue
                if not data:
                    return
                target.setblocking(True)
                try:
                    target.sendall(data)
                finally:
                    target.setblocking(False)
    except OSError:
        pass
    finally:
        for sock in (a, b):
            try:
                sock.close()
            except OSError:
                pass


class LocalRelayProxy:
    def __init__(self, host: str, port: int, room: str, secret: str):
        self.host, self.port, self.room, self.secret = host, port, room, secret
        self.listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen(32)
        self.local_port = self.listener.getsockname()[1]
        self.running = True
        threading.Thread(target=self._accept_loop, daemon=True).start()

    def _accept_loop(self) -> None:
        while self.running:
            try:
                local, _ = self.listener.accept()
            except OSError:
                return
            threading.Thread(target=self._handle, args=(local,), daemon=True).start()

    def _handle(self, local: socket.socket) -> None:
        relay = None
        try:
            raw = socket.create_connection((self.host, self.port), timeout=15)
            raw.settimeout(15)
            ctx = ssl.create_default_context()
            ctx.check_hostname = False
            ctx.verify_mode = ssl.CERT_NONE
            relay = ctx.wrap_socket(raw, server_hostname=self.host)
            relay.sendall(f"PCREMOTE-RELAY 1 client {self.room} {self.secret}\n".encode("utf-8"))
            answer = read_line(relay)
            if answer != "OK":
                raise RuntimeError(f"relay answered: {answer!r}")
            relay.settimeout(None)
            pipe(local, relay)
        except Exception:
            for sock in (local, relay):
                try:
                    if sock is not None:
                        sock.close()
                except OSError:
                    pass

    def stop(self) -> None:
        self.running = False
        try:
            self.listener.close()
        except OSError:
            pass


def http_request(tls_sock: ssl.SSLSocket, method: str, path: str, body: dict | None = None, token: str = "") -> tuple[int, dict]:
    payload = b""
    headers = [f"{method} {path} HTTP/1.1", "Host: 127.0.0.1", "Connection: close"]
    if body is not None:
        payload = json.dumps(body).encode("utf-8")
        headers.append("Content-Type: application/json")
        headers.append(f"Content-Length: {len(payload)}")
    if token:
        headers.append(f"Authorization: Bearer {token}")
    request = ("\r\n".join(headers) + "\r\n\r\n").encode("utf-8") + payload
    tls_sock.sendall(request)
    response = bytearray()
    while True:
        chunk = tls_sock.recv(65536)
        if not chunk:
            break
        response += chunk
    head, _, data = bytes(response).partition(b"\r\n\r\n")
    status_line = head.split(b"\r\n", 1)[0].decode("latin-1")
    status = int(status_line.split()[1])
    return status, json.loads(data.decode("utf-8"))


def call(proxy: LocalRelayProxy, method: str, path: str, body: dict | None = None, token: str = ""):
    raw = socket.create_connection(("127.0.0.1", proxy.local_port), timeout=20)
    context = ssl.create_default_context()
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    tls = context.wrap_socket(raw, server_hostname="127.0.0.1")
    try:
        return http_request(tls, method, path, body, token)
    finally:
        tls.close()


def main() -> int:
    host, port, room, secret, pin = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4], sys.argv[5]
    failures = []

    def check(name: str, cond: bool, detail: str = "") -> None:
        print(("PASS " if cond else "FAIL ") + name + (f" -> {detail}" if detail and not cond else ""))
        if not cond:
            failures.append(name)

    proxy = LocalRelayProxy(host, port, room, secret)
    try:
        status, health = call(proxy, "GET", "/health")
        check("health via relay", status == 200 and health.get("ok") is True, str(health))
        print("   health:", health)

        status, login = call(proxy, "POST", "/api/login", {"pin": pin, "device_id": "relay-test", "device_name": "Relay Test"})
        check("login via relay", status == 200 and "token" in login, f"{status} {login}")

        if login.get("token"):
            status, stats = call(proxy, "GET", "/api/stats", token=login["token"])
            check("stats via relay", status == 200 and "stats" in stats, f"{status} {stats}")

            # Two simultaneous connections through the tunnel pool.
            results = []

            def worker():
                try:
                    results.append(call(proxy, "GET", "/api/info", token=login["token"])[0])
                except Exception as exc:  # noqa: BLE001
                    results.append(repr(exc))

            threads = [threading.Thread(target=worker) for _ in range(3)]
            for t in threads: t.start()
            for t in threads: t.join(20)
            check("parallel requests via relay", results == [200, 200, 200], str(results))
    finally:
        proxy.stop()

    print("\nRESULT:", "ALL PASSED" if not failures else f"{len(failures)} FAILED: {failures}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
