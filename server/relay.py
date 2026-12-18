from __future__ import annotations

import argparse
import asyncio
import json
import re
import ssl
import struct
from dataclasses import dataclass
from typing import Dict, Optional


MAX_FRAME_BYTES = 2 * 1024 * 1024
MAX_HELLO_BYTES = 4096
SESSION_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
ROLES = frozenset({"phone", "agent"})


class RelayProtocolError(ValueError):
    pass


@dataclass(frozen=True)
class Hello:
    session_id: str
    role: str


def parse_hello(raw: bytes) -> Hello:
    if not isinstance(raw, (bytes, bytearray)) or len(raw) > MAX_HELLO_BYTES:
        raise RelayProtocolError("hello is missing or oversized")
    try:
        value = json.loads(bytes(raw).decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise RelayProtocolError("hello must be UTF-8 JSON") from exc
    if not isinstance(value, dict) or set(value) != {"session_id", "role"}:
        raise RelayProtocolError("hello fields are invalid")
    session_id = value["session_id"]
    role = value["role"]
    if not isinstance(session_id, str) or not SESSION_RE.fullmatch(session_id):
        raise RelayProtocolError("invalid session_id")
    if role not in ROLES:
        raise RelayProtocolError("invalid role")
    return Hello(session_id, role)


def encode_frame(frame: bytes) -> bytes:
    if not isinstance(frame, (bytes, bytearray)) or not frame:
        raise RelayProtocolError("frame must be non-empty bytes")
    if len(frame) > MAX_FRAME_BYTES:
        raise RelayProtocolError("frame exceeds relay limit")
    return struct.pack("!I", len(frame)) + bytes(frame)


async def read_frame(reader: asyncio.StreamReader) -> bytes:
    header = await reader.readexactly(4)
    size = struct.unpack("!I", header)[0]
    if size == 0 or size > MAX_FRAME_BYTES:
        raise RelayProtocolError("frame length is outside the allowed range")
    return await reader.readexactly(size)


@dataclass
class Peer:
    reader: asyncio.StreamReader
    writer: asyncio.StreamWriter
    hello: Hello


class OpaqueRelay:
    """A two-peer, mutually-TLS-protected ciphertext relay.

    The relay does not decrypt or interpret application frames. Device identity,
    pairing, authorization, and end-to-end encryption remain peer responsibilities.
    """

    def __init__(self) -> None:
        self.sessions: Dict[str, Dict[str, Peer]] = {}
        self._lock = asyncio.Lock()

    async def attach(self, peer: Peer) -> Optional[Peer]:
        async with self._lock:
            session = self.sessions.setdefault(peer.hello.session_id, {})
            if peer.hello.role in session:
                raise RelayProtocolError("duplicate role for session")
            if len(session) >= 2:
                raise RelayProtocolError("session already has two peers")
            other = session.get("agent" if peer.hello.role == "phone" else "phone")
            session[peer.hello.role] = peer
            return other

    async def detach(self, peer: Peer) -> None:
        async with self._lock:
            session = self.sessions.get(peer.hello.session_id)
            if not session:
                return
            session.pop(peer.hello.role, None)
            if not session:
                self.sessions.pop(peer.hello.session_id, None)


async def pump(source: Peer, target: Peer) -> None:
    while True:
        frame = await read_frame(source.reader)
        target.writer.write(encode_frame(frame))
        await target.writer.drain()


async def handle_client(
    reader: asyncio.StreamReader,
    writer: asyncio.StreamWriter,
    relay: OpaqueRelay,
) -> None:
    peer: Optional[Peer] = None
    try:
        raw_hello = await asyncio.wait_for(reader.readline(), timeout=10)
        peer = Peer(reader, writer, parse_hello(raw_hello.rstrip(b"\n")))
        other = await relay.attach(peer)
        if other is None:
            await asyncio.wait_for(_wait_for_peer(relay, peer), timeout=60)
            other = await _find_other(relay, peer)
        if other is None:
            raise RelayProtocolError("peer did not join")
        await asyncio.gather(pump(peer, other), pump(other, peer))
    except (asyncio.IncompleteReadError, asyncio.TimeoutError, OSError, RelayProtocolError):
        pass
    finally:
        if peer is not None:
            await relay.detach(peer)
        writer.close()
        try:
            await writer.wait_closed()
        except OSError:
            pass


async def _wait_for_peer(relay: OpaqueRelay, peer: Peer) -> None:
    while True:
        async with relay._lock:
            session = relay.sessions.get(peer.hello.session_id, {})
            if len(session) == 2:
                return
        await asyncio.sleep(0.05)


async def _find_other(relay: OpaqueRelay, peer: Peer) -> Optional[Peer]:
    async with relay._lock:
        session = relay.sessions.get(peer.hello.session_id, {})
        return session.get("agent" if peer.hello.role == "phone" else "phone")


def build_server_context(certfile: str, keyfile: str, cafile: str) -> ssl.SSLContext:
    context = ssl.create_default_context(ssl.Purpose.CLIENT_AUTH)
    context.minimum_version = ssl.TLSVersion.TLSv1_3
    context.load_cert_chain(certfile=certfile, keyfile=keyfile)
    context.load_verify_locations(cafile=cafile)
    context.verify_mode = ssl.CERT_REQUIRED
    return context


async def serve(host: str, port: int, certfile: str, keyfile: str, cafile: str) -> None:
    context = build_server_context(certfile, keyfile, cafile)
    relay = OpaqueRelay()
    server = await asyncio.start_server(
        lambda reader, writer: handle_client(reader, writer, relay),
        host,
        port,
        ssl=context,
        limit=MAX_HELLO_BYTES + 1,
    )
    sockets = ", ".join(str(sock.getsockname()) for sock in server.sockets or ())
    print(f"PC Remote Control relay listening on {sockets}")
    print("The relay forwards opaque frames and does not decrypt application data.")
    async with server:
        await server.serve_forever()


def main() -> None:
    parser = argparse.ArgumentParser(description="Self-hosted opaque PC Remote Control relay")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=443)
    parser.add_argument("--certfile", required=True)
    parser.add_argument("--keyfile", required=True)
    parser.add_argument("--cafile", required=True)
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("--port must be between 1 and 65535")
    asyncio.run(serve(args.host, args.port, args.certfile, args.keyfile, args.cafile))


if __name__ == "__main__":
    main()
