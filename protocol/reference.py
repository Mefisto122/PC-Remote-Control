from __future__ import annotations

import base64
import binascii
import json
import re
import uuid
from dataclasses import dataclass
from enum import Enum
from typing import Any, Mapping


PROTOCOL_VERSION = 1
MAX_ENVELOPE_BYTES = 2 * 1024 * 1024
MAX_CIPHERTEXT_BYTES = 2 * 1024 * 1024
MAX_SESSION_ID_LENGTH = 64
SESSION_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")


class ProtocolError(ValueError):
    """Raised when an untrusted protocol value fails validation."""


class MessageType(str, Enum):
    HELLO = "HELLO"
    PAIR_REQUEST = "PAIR_REQUEST"
    PAIR_APPROVED = "PAIR_APPROVED"
    PAIR_REJECTED = "PAIR_REJECTED"
    SESSION_OPEN = "SESSION_OPEN"
    SESSION_CLOSE = "SESSION_CLOSE"
    HEARTBEAT = "HEARTBEAT"
    CAPABILITIES = "CAPABILITIES"
    DESKTOP_FRAME = "DESKTOP_FRAME"
    INPUT_EVENT = "INPUT_EVENT"
    FILE_OFFER = "FILE_OFFER"
    FILE_CHUNK = "FILE_CHUNK"
    FILE_ACCEPT = "FILE_ACCEPT"
    FILE_CANCEL = "FILE_CANCEL"
    FILE_COMPLETE = "FILE_COMPLETE"
    POWER_REQUEST = "POWER_REQUEST"
    ERROR = "ERROR"


def _decode_b64(value: Any, field: str, max_bytes: int) -> bytes:
    if not isinstance(value, str) or not value:
        raise ProtocolError(f"{field} must be a non-empty base64 string")
    try:
        decoded = base64.b64decode(value.encode("ascii"), validate=True)
    except (ValueError, binascii.Error, UnicodeEncodeError) as exc:
        raise ProtocolError(f"{field} is not valid base64") from exc
    if len(decoded) > max_bytes:
        raise ProtocolError(f"{field} exceeds the protocol size limit")
    return decoded


@dataclass(frozen=True)
class Envelope:
    version: int
    session_id: str
    sequence: int
    message_type: MessageType
    ciphertext: bytes
    tag: bytes

    def to_bytes(self) -> bytes:
        if self.version != PROTOCOL_VERSION:
            raise ProtocolError("unsupported protocol version")
        if not SESSION_ID_RE.fullmatch(self.session_id):
            raise ProtocolError("invalid session_id")
        if self.sequence < 0:
            raise ProtocolError("sequence must be non-negative")
        if not self.ciphertext or len(self.ciphertext) > MAX_CIPHERTEXT_BYTES:
            raise ProtocolError("ciphertext size is outside the allowed range")
        if len(self.tag) not in (16, 32):
            raise ProtocolError("AEAD tag must be 16 or 32 bytes")
        payload = {
            "version": self.version,
            "session_id": self.session_id,
            "sequence": self.sequence,
            "type": self.message_type.value,
            "ciphertext": base64.b64encode(self.ciphertext).decode("ascii"),
            "tag": base64.b64encode(self.tag).decode("ascii"),
        }
        encoded = json.dumps(payload, sort_keys=True, separators=(",", ":")).encode("utf-8")
        if len(encoded) > MAX_ENVELOPE_BYTES:
            raise ProtocolError("envelope exceeds the protocol size limit")
        return encoded

    @classmethod
    def from_bytes(cls, raw: bytes) -> "Envelope":
        if not isinstance(raw, (bytes, bytearray)) or len(raw) > MAX_ENVELOPE_BYTES:
            raise ProtocolError("invalid or oversized envelope")
        try:
            payload = json.loads(bytes(raw).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            raise ProtocolError("envelope must be UTF-8 JSON") from exc
        if not isinstance(payload, dict):
            raise ProtocolError("envelope must be a JSON object")
        required = {"version", "session_id", "sequence", "type", "ciphertext", "tag"}
        if set(payload) != required:
            raise ProtocolError("envelope fields do not match the protocol")
        if type(payload["version"]) is not int or payload["version"] != PROTOCOL_VERSION:
            raise ProtocolError("unsupported protocol version")
        session_id = payload["session_id"]
        if not isinstance(session_id, str) or not SESSION_ID_RE.fullmatch(session_id):
            raise ProtocolError("invalid session_id")
        sequence = payload["sequence"]
        if type(sequence) is not int or sequence < 0:
            raise ProtocolError("sequence must be a non-negative integer")
        try:
            message_type = MessageType(payload["type"])
        except (KeyError, TypeError, ValueError) as exc:
            raise ProtocolError("unknown message type") from exc
        ciphertext = _decode_b64(payload["ciphertext"], "ciphertext", MAX_CIPHERTEXT_BYTES)
        tag = _decode_b64(payload["tag"], "tag", 32)
        if len(tag) not in (16, 32):
            raise ProtocolError("AEAD tag must be 16 or 32 bytes")
        return cls(PROTOCOL_VERSION, session_id, sequence, message_type, ciphertext, tag)


class SequenceWindow:
    """Strict per-direction sequence validation.

    The first accepted packet is sequence zero. Every following packet must be
    exactly one greater than the previous packet. Replays and gaps are rejected.
    """

    def __init__(self) -> None:
        self._next = 0

    @property
    def next_sequence(self) -> int:
        return self._next

    def accept(self, sequence: int) -> None:
        if type(sequence) is not int or sequence != self._next:
            raise ProtocolError("replayed, skipped, or out-of-order sequence")
        self._next += 1


class PairingState(str, Enum):
    UNPAIRED = "unpaired"
    PENDING = "pending"
    PAIRED = "paired"
    ACTIVE = "active"
    CLOSED = "closed"
    REVOKED = "revoked"


class PairingStateMachine:
    """Small explicit state machine used by platform adapters.

    It intentionally contains no key generation or cryptography. Those concerns
    stay in the Android Keystore/Windows CNG adapters.
    """

    def __init__(self) -> None:
        self.state = PairingState.UNPAIRED

    def request_pairing(self) -> None:
        if self.state is not PairingState.UNPAIRED:
            raise ProtocolError("pairing request is not allowed in the current state")
        self.state = PairingState.PENDING

    def approve_pairing(self) -> None:
        if self.state is not PairingState.PENDING:
            raise ProtocolError("pairing approval requires a pending request")
        self.state = PairingState.PAIRED

    def reject_pairing(self) -> None:
        if self.state is not PairingState.PENDING:
            raise ProtocolError("pairing rejection requires a pending request")
        self.state = PairingState.UNPAIRED

    def open_session(self) -> None:
        if self.state is not PairingState.PAIRED:
            raise ProtocolError("session requires an approved pairing")
        self.state = PairingState.ACTIVE

    def close_session(self) -> None:
        if self.state is not PairingState.ACTIVE:
            raise ProtocolError("no active session")
        self.state = PairingState.CLOSED

    def revoke(self) -> None:
        if self.state is PairingState.UNPAIRED:
            raise ProtocolError("cannot revoke an unpaired device")
        self.state = PairingState.REVOKED
