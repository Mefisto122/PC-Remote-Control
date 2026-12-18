# PC Remote Control Pro wire protocol — draft v1

Status: design specification only. No production transport implementation is claimed by this document.

## Security model

The phone and Windows agent are peers. The optional project-operated/self-hosted rendezvous service only helps peers find each other and forwards opaque encrypted packets. It must not terminate end-to-end encryption or receive private keys.

A session is permitted only after:
- the Windows user explicitly enables pairing or approves a pending pairing request;
- the phone confirms the displayed short authentication string;
- both peers authenticate their long-term public keys;
- the Windows agent displays an active-session indicator and offers immediate disconnect.

## Cryptographic requirements

Use a maintained, reviewed cryptographic library. Do not implement primitives manually.

- Device identity: Ed25519 signing key pair, generated locally.
- Ephemeral key agreement: X25519.
- Key derivation: HKDF-SHA-256 with protocol version, both identity keys, and transcript hash as context.
- Session encryption: an AEAD construction such as ChaCha20-Poly1305 or AES-256-GCM.
- Random values: operating-system cryptographically secure random generator.
- Android private keys: Android Keystore where supported.
- Windows private keys: Windows CNG/DPAPI protected storage.
- Pin the peer identity after first approved pairing; reject unexpected key changes until the user explicitly re-pairs.

The concrete handshake must be reviewed and implemented using a vetted protocol/library (prefer a standard authenticated key exchange such as Noise with a documented pattern) before any control feature is enabled. This document is not permission to invent an ad-hoc handshake.

## Message envelope

Every encrypted application message has:
- protocol version;
- session identifier;
- monotonically increasing per-direction sequence number;
- message type;
- ciphertext and authentication tag.

Reject unknown mandatory versions, invalid tags, replayed/out-of-order sequence numbers, oversized messages, and messages outside the negotiated capability set.

## Initial message types

- `HELLO`: protocol versions and supported capabilities.
- `PAIR_REQUEST`: new device public key and short-authentication-string transcript.
- `PAIR_APPROVED` / `PAIR_REJECTED`: local Windows decision.
- `SESSION_OPEN` / `SESSION_CLOSE`: explicit session lifecycle.
- `HEARTBEAT`: liveness only.
- `CAPABILITIES`: negotiated features.
- `DESKTOP_FRAME`: encoded desktop frame; only after consent and session activation.
- `INPUT_EVENT`: bounded mouse/keyboard event; only after consent and session activation.
- `FILE_OFFER`, `FILE_CHUNK`, `FILE_ACCEPT`, `FILE_CANCEL`, `FILE_COMPLETE`: user-mediated file transfer.
- `POWER_REQUEST`: allowlisted power action requiring configured policy/confirmation.
- `ERROR`: stable machine-readable error code.

## Limits and validation

- Set explicit maximum envelope and file-chunk sizes.
- Apply per-device rate limits and connection limits.
- Validate every field, enum, coordinate, key code, filename, and requested action.
- File paths must be selected by the local user; never accept arbitrary absolute paths from the peer.
- Never provide an arbitrary command-execution message.
- Never accept input before pairing, approval, and session activation.
- Disconnect and log a security event after repeated authentication failures.

## Transport paths

1. LAN direct connection using the same authenticated encrypted protocol.
2. Direct internet connection only where NAT/firewall conditions permit and after secure path validation.
3. Optional self-hosted rendezvous and opaque ciphertext relay. Relay authentication is separate from peer authentication; the relay cannot grant device access.

No public inbound control port should be required on the home router. Do not describe NAT traversal as universally possible.

## Consent and user experience

- Windows shows a persistent active-session indicator.
- Windows offers a visible one-click disconnect.
- Pairing is locally approved; an old pairing can be revoked.
- File receive prompts for a destination or uses an explicitly configured safe folder.
- Shutdown/restart prompts for confirmation unless the owner explicitly configures a policy.
- Screen capture is not silently activated.

## Implementation gate

Do not implement or enable `DESKTOP_FRAME`, `INPUT_EVENT`, file transfer, or power messages until:
- the selected authenticated key exchange is implemented using a vetted library;
- protocol transcript and replay tests pass;
- pairing/revocation tests pass;
- Android and Windows interoperate in CI;
- a security review has checked the session state machine.
