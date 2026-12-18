# PC Remote Control Pro — implementation baseline

## Product direction

Build one branded Android application and one Windows desktop agent. The Android APK and Windows installer are the only end-user applications. No RustDesk, Tailscale, AnyDesk, TeamViewer, or other separately installed remote-control/VPN client may be a required runtime dependency.

The system may use an independently deployed server owned/controlled by the project maintainer for rendezvous and encrypted relay when direct connectivity is impossible. A server is infrastructure, not an end-user companion app. Direct LAN and direct internet paths should be preferred where safe and technically possible.

## Repository audit (2026-12-18)

The current `main` branch is not yet the requested integrated product:

- Android is a Java Activity, not Kotlin. It implements a polished Wake-on-LAN form, private-address TCP probing, and address-copy / external-app launching.
- The Android source still contains RustDesk and Tailscale package names, launch buttons, and user-facing instructions.
- The Android app does not capture or display the PC desktop and does not implement its own mouse, keyboard, clipboard, or file-transfer channel.
- `windows/server.py` is intentionally disabled at its first lines and must not be re-enabled as-is. The remainder is legacy Flask/PyAutoGUI code that binds to all interfaces, uses a PIN header, and has no TLS; it is not an acceptable production foundation.
- `windows/wol_relay.py` explicitly validates Tailscale IPv4 addresses and therefore is not independent of Tailscale.
- The current GitHub Actions workflow builds a debug APK and a Windows setup ZIP containing a Python WoL relay. It does not produce a Windows EXE installer.
- The latest successful workflow run was for an earlier commit and only proves that the then-current APK and relay test job completed; it does not prove that the requested integrated remote-desktop feature set works.

## Non-negotiable safety and security rules

1. Only user-owned or explicitly authorized computers may be paired.
2. Pairing requires a one-time approval shown locally on Windows and confirmed on Android.
3. Use mutually authenticated encrypted transport. Do not expose unauthenticated control endpoints.
4. Show a persistent, visible Windows indicator while a remote session is active, with a one-click local disconnect/revoke control.
5. Keep file access user-mediated: explicit file picker / destination selection, bounded file sizes, safe filenames, and integrity checks.
6. No stealth mode, hidden persistence, credential collection, arbitrary shell/PowerShell execution, or disabling of security controls.
7. Do not expose RDP, a raw control port, or a development server directly to the public internet.
8. Treat Wake-on-LAN as a separate capability; remote wake requires a powered-on home-side relay or router feature and hardware support.

## Target architecture

- `android/`: native Android client (Kotlin preferred), UI, pairing flow, secure session client, desktop viewer, touch/mouse/keyboard controls, file-transfer UI, power/media controls, device management.
- `windows/`: signed/packaged Windows agent, interactive desktop-session capture and input adapter, pairing and policy UI, tray indicator, file-transfer broker, power/media actions, local audit log.
- `server/`: optional self-hostable rendezvous and encrypted relay service. It must not be trusted with plaintext desktop frames, input events, files, or device private keys.
- `protocol/`: versioned message schemas, handshake, capability negotiation, session lifecycle, replay protection, error codes, and compatibility tests.
- `.github/workflows/`: reproducible Android APK and Windows installer builds, unit tests, static checks, artifact hashes, and release packaging.

## Implementation sequence

### Phase 0 — Baseline and build reproducibility
- Preserve the existing `main` branch.
- Work on feature branches and submit reviewable pull requests.
- Add CI that builds and tests both platform targets before claiming a feature is complete.
- Record the exact toolchain and supported Windows/Android versions.

### Phase 1 — Pairing and secure transport
- Specify a versioned protocol and threat model.
- Implement QR / short-code pairing with local Windows approval.
- Generate device keys locally; store Android keys using Android Keystore and Windows keys using DPAPI/CNG.
- Implement authenticated encrypted sessions, expiry, revocation, replay protection, and rate limits.
- Initially test status/heartbeat and capability negotiation only; do not expose remote input until authorization and consent tests pass.

### Phase 2 — Windows agent foundation
- Build a visible tray application and installer.
- Add explicit local allow/deny and disconnect controls.
- Add least-privilege service boundaries; keep interactive desktop operations in the logged-in user session.
- Add structured, privacy-conscious audit events.

### Phase 3 — Desktop streaming and input
- Implement supported Windows desktop capture with explicit user-session consent.
- Stream frames through the authenticated channel with adaptive quality.
- Implement bounded mouse and keyboard events only after a session is approved and visibly active.
- Handle lock screen, UAC secure desktop, multiple monitors, sleep, and session switching honestly; do not claim unsupported behavior.

### Phase 4 — File transfer and system controls
- Add user-selected file transfer in both directions with progress, cancellation, limits, and hashes.
- Add narrowly scoped media, volume, lock, sleep, restart, and shutdown actions with confirmations.
- Do not add arbitrary command execution.

### Phase 5 — Connectivity and self-hosted relay
- Prefer LAN/direct paths.
- Add NAT traversal only after security review.
- Provide a self-hostable rendezvous/relay server for cases where direct connectivity fails.
- Relay only ciphertext; authenticate both endpoints end-to-end.
- Document VPS deployment, firewall rules, backups, updates, and operation costs.

### Phase 6 — Wake-on-LAN
- Keep local WoL in the phone app.
- For internet wake, support a separate Windows agent on an always-on home device or a compatible router integration. It must use the same project pairing and authenticated protocol, not Tailscale.
- Verify the target NIC/BIOS/Windows S3/S4/S5 behavior before claiming wake support.

### Phase 7 — Release
- Produce `PC-Remote-Control-Pro.apk` and `PC-Remote-Control-Pro-Setup.exe`.
- Include source, license notices, checksums, installation and recovery instructions.
- Test on a real Samsung Android phone and Windows 10 PC, both on LAN and over the internet.
- Publish a feature matrix distinguishing implemented, tested, and hardware-dependent functions.

## Completion definition

The project is complete only when the APK and EXE are reproducibly built, installed, paired, and tested together; desktop viewing/control and file transfer work over an authenticated encrypted session; the self-hosted relay path is tested; and no mandatory third-party remote-control or VPN app remains.
