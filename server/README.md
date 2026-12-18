# Self-hosted relay

This component is infrastructure for PC Remote Control Pro. It is not a second application that the phone owner must install.

The relay accepts two mutually authenticated TLS clients for one session, one role of phone and one role of agent. After both peers join, it forwards length-prefixed opaque frames in both directions. The relay does not have the peers' private keys and does not decrypt desktop frames, input events, or files.

## Current status

The relay is a tested transport foundation. The Android and Windows clients do not yet use it. Do not expose it as a production service until the peer handshake, certificate enrollment, pairing, revocation, and end-to-end encryption are implemented and reviewed.

## Deployment outline

1. Run the relay on a VPS you control.
2. Use a valid TLS server certificate and private key with restrictive filesystem permissions.
3. Create a private client CA and issue one client certificate per approved device or deployment. The relay requires client certificates.
4. Restrict the firewall to the chosen TLS port. Do not expose a plaintext fallback.
5. Keep application encryption end-to-end. Treat relay logs and host access as sensitive metadata only.
6. Monitor updates, certificate expiry, disk space, and abuse. Do not log frame contents.

Example:

    python -m server.relay --host 0.0.0.0 --port 443 \
      --certfile /etc/pcremote/server.crt \
      --keyfile /etc/pcremote/server.key \
      --cafile /etc/pcremote/client-ca.crt

The example is intentionally not a complete production deployment. Certificate issuance, enrollment, rotation, and client configuration must be implemented before release.
