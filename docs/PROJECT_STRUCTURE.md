# UltraP2P 2.0 — Architecture & Project Structure (QR-Free)

UltraP2P 2.0 is a lightweight, zero-cloud, QR-free offline file transfer application using Android Wi-Fi Direct (P2P) and framed TCP streaming with resumable transfers. Received files are staged in app-private storage and published to `MediaStore.Downloads` under `Download/UltraP2P/`.

## Core Modules & Source Files

- **`MainActivity.kt`**: Compose activity entry point with edge-to-edge system bar setup.
- **`HomeScreen.kt`**: Main dashboard with animated connection status, Send / Receive actions, Wi-Fi readiness gate and auto-resume receiver, Wi-Fi Direct reset button, `ConnectedPanel` multi-batch/disconnect flow, sender-side P2P cleanup, the stale `ConnectedPanel` disconnect watcher (polls the local P2P interface and cleans up if the link disappears), and the transfer progress overlay. Navigation is a single overlay enum (`NONE`, `NEARBY`, `RECEIVE`).
- **`NearbyDevicesScreen.kt`**: Sender discovery screen. Requests the required permission, discovers nearby Wi-Fi Direct peers, initiates connection, coordinates the session handshake, and transitions to file sending. No QR scanning or manual endpoint entry.
- **`ReceiveScreen.kt`**: Receiver screen. Creates/reuses a Receiver-owned Wi-Fi Direct group, runs the P2P-bound TCP server on port `45821`, runs the 3-minute pre-auth / 30-second post-auth idle watchdog, registers/unregisters its manager with `WifiDirectSessionController`, and cleans up the server and P2P group. The save location is fixed to `Download/UltraP2P` (no folder picker).
- **`ReceiverIdlePolicy.kt`**: Pure receiver shutdown policy: `RECEIVER_PRE_AUTH_GRACE_MS = 180_000L` (3 minutes), `RECEIVER_POST_AUTH_IDLE_TIMEOUT_MS = 30_000L` (30 seconds), active-transfer and open-picker suppression.
- **`SendFlow.kt`**: Sender flow stage/state model (`SCANNING`, `JOINING_GROUP`, `VERIFYING`, `CONNECTED`, `SENDING`, `DONE`, `FAILED`), single-overlay `HomeOverlay` navigation state, and `HomeNavigation`.
- **`WifiDirectManager.kt`**: Manages Wi-Fi P2P broadcast receiver lifecycle, channel initialization/reinitialization, peer discovery, group formation (`createGroup` with retry and `cleanupForNewGroup`), group removal, group-clear waiting, role policy (`SENDER_GROUP_OWNER_INTENT = 0`), anti-flap disconnect confirmation (`DISCONNECT_CONFIRM_ATTEMPTS = 3`), and global reset (`resetWifiDirect`).
- **`WifiDirectSessionController.kt`**: Tracks the active `WifiDirectManager` registered by `NearbyDevicesScreen` / `ReceiveScreen` for the Home Screen reset action. When no manager is active, `resetActiveSession(fallbackContext)` creates a temporary manager to clear a leftover system P2P group.
- **`WifiDirectAddress.kt`**: Detects local IPv4 addresses strictly on active P2P interfaces (`p2p*`, same-subnet/MAC hints, conventional P2P subnet), rejecting cellular/VPN/non-P2P interfaces so ordinary Wi-Fi or mobile data cannot become the transfer path.
- **`P2pSession.kt`**: Sender-side connection orchestrator. Submits a single Wi-Fi Direct connect request, validates the Receiver-owns-group role contract, conservatively reuses an existing group only with positive evidence, resolves the P2P endpoints, and runs a bounded TCP `HELLO` probe. Uses port `TRANSFER_PORT = 45821`.
- **`P2pConnectPolicy.kt`**: Pure JVM decision logic for connect retry classification, conservative group reuse (`decideGroupReuse`), and duplicate-request suppression.
- **`SessionKeys.kt`**: Ephemeral secure session token generation (32 random bytes as hex), group-key helper, and constant-time `tokensMatch`. In QR-free mode the receiver rejects blank tokens, binds the first sender token, and rotates to a fresh token only while idle.
- **`TcpTransport.kt`**: Framed TCP client/server file transfer engine:
  - Default server port `45821`.
  - App-private temp staging in `getExternalFilesDir(null)/UltraP2P/` using `.ultrap2p_part` files for resume; partial identity includes filename, expected size, and (when available) a content tag sampled from the first 64 KiB SHA-256 prefix.
  - Disk-speed prefix pre-hashing for fast resume validation without retransmission; append-mode writes on resume; damaged partials deleted only on corruption/size/SHA errors, network interruptions keep the partial for resume.
  - Orphan `.ultrap2p_part` cleanup on server start for files older than 7 days.
  - End-to-end SHA-256 verification, then publication via `MediaStore.Downloads` into `Download/UltraP2P/` (`IS_PENDING` workflow, unique display names, post-publish size and SHA-256 re-verification of the published URI before deleting the temp part).
  - `monotonicNowMs()` for socket/transfer activity, idle timers, and server start/activity timestamps.
  - Control frames `PREPARE_START` / `PREPARE_END` (picker suppression with 10-minute cap) and `QUEUE_END` (refreshes the 30-second multi-batch grace window instead of immediate shutdown).
  - Cancellation watchers close active client/server sockets when the owning coroutine is cancelled.
- **`Protocol.kt`**: JVM-only binary wire framing (protocol version 2):
  - 6-byte header: 4-byte payload length, 1-byte protocol version, 1-byte frame type.
  - Frame types `FILE_BEGIN`, `READY`, `FILE_CHUNK`, `FILE_END`, `FILE_RESULT`, `HELLO`, `HELLO_OK`, `QUEUE_END`, `PREPARE_START`, `PREPARE_END`.
  - 256 KiB chunk size, filename/size/index/count plus optional content-tag metadata, 8-byte resume offset in `READY`, and UTF-8-boundary-safe result error truncation.
- **`FileNames.kt`**: Filename sanitization (path separators, control characters, length/extension limits) and `uniqueDisplayName` collision numbering.
- **`Formatting.kt`**: Byte size, transfer rate, and duration formatting helpers.
- **`TransferProgressScreen.kt`**: Transfer progress UI state model, progress/speed/ETA display, cancel action, and retry/close actions for failed sender transfers.
- **`ConnectionDiagnostics.kt`**: Structured logcat diagnostics for the connection stages and Wi-Fi Direct events (`UltraP2P_Conn`).
- **`AppScopes.kt`**: App-lifetime cleanup coroutine scope that outlives screen disposal.
- **`ThemeComponents.kt`**: Shared Jetpack Compose UI style helpers/components.
- **`AppIcons.kt`**: Custom vector icons (no camera or QR icons).

## Network & Transfer Flow

1. **Receiver** creates/reuses a Receiver-owned Wi-Fi Direct group and binds the TCP transfer server to port `45821` on the local `p2p*` interface address.
2. **Sender** scans nearby devices using `NearbyDevicesScreen`, discovers the receiver peer, and connects via `WifiP2pManager.connect()` with `groupOwnerIntent = 0`.
3. Once the P2P link is established, Sender connects over TCP to the Receiver's Group Owner IP on port `45821`, completing the `HELLO` / `HELLO_OK` token handshake.
4. File picker activity is announced with authenticated `PREPARE_START` / `PREPARE_END` control connections so the receiver's 30-second post-auth idle timer is paused while the user selects files.
5. When transferring files:
   - For each file, sender transmits `FILE_BEGIN(name, totalSize, fileIndex, fileCount, contentTag?)`.
   - Receiver checks its app-private temp directory for an existing matching `.ultrap2p_part` file. If present, it pre-hashes the existing prefix and responds with `READY(offset = partialSize)`. Otherwise, `READY(offset = 0)`.
   - Sender pre-hashes skipped bytes, skips to `offset`, and transmits remaining bytes in `FILE_CHUNK` frames (256 KiB), then `FILE_END` with the full-file SHA-256.
   - Receiver verifies SHA-256 and size, publishes the temp file to `MediaStore.Downloads` under `Download/UltraP2P/`, re-verifies the published file, deletes the temp part on success, and responds with `FILE_RESULT`.
6. After all selected files succeed, sender sends `QUEUE_END`. The receiver refreshes its 30-second post-auth idle countdown rather than disconnecting immediately, allowing another multi-batch selection; when the idle window expires, the receiver stops the server and removes the P2P group.

## Tests

Unit tests under `app/src/test/java/com/ultrap2p/app/` cover address selection, filename sanitization, formatting, navigation overlays, P2P connect/reuse policy, protocol framing/resume metadata, receiver idle policy, resumable transfer logic, loopback TCP framing, transfer flow, and transfer safety.
