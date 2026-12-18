"""Reference protocol validation helpers for PC Remote Control Pro.

This package deliberately does not implement cryptography. Platform clients must
use a reviewed cryptographic library and the authenticated handshake specified
in PROTOCOL_V1_DRAFT.md before enabling control messages.
"""
