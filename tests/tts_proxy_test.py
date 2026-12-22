"""Tests for the JARVIS speech proxy using a local fake TTS provider.

Usage: python tests/tts_proxy_test.py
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
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TMP = tempfile.mkdtemp(prefix="pcremote-tts-")
os.environ["PCREMOTE_CONFIG_DIR"] = os.path.join(TMP, "cfg")
os.environ["PCREMOTE_UPLOAD_DIR"] = os.path.join(TMP, "up")
os.environ["PCREMOTE_PIN"] = "135791"
os.environ["PCREMOTE_BIND"] = "127.0.0.1"
os.environ["PCREMOTE_PORT"] = "0"
os.environ["PCREMOTE_TLS"] = "1"
sys.path.insert(0, str(ROOT / "windows"))

import server  # noqa: E402

AUDIO = b"ID3\x04\x00\x00\x00\x00\x00\x00" + b"fake-mp3-payload"
captured: list[dict] = []


class FakeSpeechProvider(BaseHTTPRequestHandler):
    def log_message(self, fmt: str, *args: object) -> None:
        return

    def do_POST(self) -> None:
        length = int(self.headers.get("Content-Length", "0"))
        payload = json.loads(self.rfile.read(length).decode("utf-8"))
        captured.append({
            "authorization": self.headers.get("Authorization", ""),
            "payload": payload,
        })
        if payload.get("input") == "fail":
            data = json.dumps({"error": {"message": "quota exceeded"}}).encode("utf-8")
            self.send_response(429)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        self.send_response(200)
        self.send_header("Content-Type", "audio/mpeg")
        self.send_header("Content-Length", str(len(AUDIO)))
        self.end_headers()
        self.wfile.write(AUDIO)


def main() -> int:
    failures: list[str] = []

    def check(name: str, condition: bool, detail: str = "") -> None:
        print(("PASS " if condition else "FAIL ") + name + (f" -> {detail}" if detail and not condition else ""))
        if not condition:
            failures.append(name)

    upstream = ThreadingHTTPServer(("127.0.0.1", 0), FakeSpeechProvider)
    threading.Thread(target=upstream.serve_forever, daemon=True).start()
    provider_url = f"http://127.0.0.1:{upstream.server_address[1]}/v1/audio/speech"

    context = server.build_ssl_context()
    httpd = server.Server(("127.0.0.1", 0), server.Handler, context)
    port = httpd.server_address[1]
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    base = f"https://127.0.0.1:{port}"
    tls = ssl.create_default_context()
    tls.check_hostname = False
    tls.verify_mode = ssl.CERT_NONE

    def call(method: str, path: str, body: dict | None = None, token: str = ""):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(base + path, data=data, method=method)
        if data is not None:
            req.add_header("Content-Type", "application/json")
        if token:
            req.add_header("Authorization", "Bearer " + token)
        try:
            with urllib.request.urlopen(req, context=tls, timeout=15) as response:
                return response.status, response.headers.get("Content-Type", ""), response.read()
        except urllib.error.HTTPError as error:
            return error.code, error.headers.get("Content-Type", ""), error.read()

    try:
        status, _, raw = call("POST", "/api/login", {"pin": "135791", "device_id": "tts-test", "device_name": "Test"})
        token = json.loads(raw)["token"]

        request = {
            "url": provider_url,
            "key": "test-secret",
            "payload": {
                "model": "tts-1",
                "voice": "onyx",
                "input": "Здравствуйте, сэр",
                "response_format": "mp3",
                "speed": 1.1,
                "instructions": "Спокойный уверенный дворецкий",
            },
        }
        status, content_type, raw = call("POST", "/api/tts", request, token=token)
        check("tts returns audio bytes", status == 200 and content_type == "audio/mpeg" and raw == AUDIO, f"{status} {content_type} {raw[:30]!r}")
        sent = captured[-1] if captured else {}
        check("tts forwards bearer key", sent.get("authorization") == "Bearer test-secret", str(sent.get("authorization", "")))
        check("tts forwards normalized payload", sent.get("payload") == request["payload"], str(sent.get("payload")))

        status, _, raw = call("POST", "/api/tts", request)
        check("tts requires session", status == 401, str(status))

        bad = dict(request, url="ftp://example.com/audio")
        status, _, raw = call("POST", "/api/tts", bad, token=token)
        check("tts rejects non-http url", status == 400, str(status))

        too_long = json.loads(json.dumps(request))
        too_long["payload"]["input"] = "x" * 4097
        status, _, raw = call("POST", "/api/tts", too_long, token=token)
        check("tts rejects overly long text", status == 400, str(status))

        failing = json.loads(json.dumps(request))
        failing["payload"]["input"] = "fail"
        status, _, raw = call("POST", "/api/tts", failing, token=token)
        text = raw.decode("utf-8", "replace")
        check("tts reports provider error", status == 502 and "quota exceeded" in text, f"{status} {text[:160]}")
        check("tts error never exposes key", "test-secret" not in text)
    finally:
        httpd.shutdown()
        httpd.server_close()
        upstream.shutdown()
        upstream.server_close()

    print("\nRESULT:", "ALL PASSED" if not failures else f"{len(failures)} FAILED: {failures}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
