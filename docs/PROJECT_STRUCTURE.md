# UltraP2P 2.0 — Architecture & Project Structure (QR-Free)

UltraP2P 2.0 is a lightweight, zero-cloud, QR-free offline file transfer application using Android Wi-Fi Direct (P2P) and framed TCP streaming with resumable transfers.

## Core Modules & Source Files

- **`HomeScreen.kt`**: Main application dashboard with animated connection status, Send / Receive cards, transfer progress bars, and diagnostics entry.
- **`NearbyDevicesScreen.kt`**: Sender discovery screen. Discovers nearby Wi-Fi Direct peers, initiates connection, coordinates session handshake, and transitions to file sending.
- **`ReceiveScreen.kt`**: Receiver screen. Creates Wi-Fi Direct group, awaits sender connection, runs P2P-bound TCP server, and monitors file reception.
- **`WifiDirectManager.kt`**: Manages Wi-Fi P2P broadcast receiver lifecycle, channel initialization, peer discovery, group formation, and connection state polling.
- **`WifiDirectAddress.kt`**: Detects local IPv4 addresses strictly on active P2P network interfaces (`p2p*`), preventing leakage to general Wi-Fi or cellular networks.
- **`P2pSession.kt`**: Sender-side connection orchestrator. Coordinates Wi-Fi Direct group connection and TCP handshake with the receiver.
- **`SessionKeys.kt`**: Ephemeral secure cryptographic key generation and session authentication tokens.
- **`TcpTransport.kt`**: Framed TCP client/server file transfer engine:
  - Resumable transfers using `.ultrap2p_part` temporary files.
  - Disk-speed prefix pre-hashing for fast resume validation without retransmission.
  - End-to-end SHA-256 integrity verification.
  - SAF (Storage Access Framework) streaming via `ContentResolver`.
- **`Protocol.kt`**: JVM-only binary wire framing format:
  - Magic bytes (`UP2P`), frame types (`HELLO`, `READY`, `FILE_BEGIN`, `CHUNK`, `FILE_RESULT`, `CANCEL`).
  - Wire codec for resume offsets, filenames, and byte counts.
- **`ThemeComponents.kt`**: Jetpack Compose UI theme, typography, color palette, and reusable styled components.
- **`AppIcons.kt`**: Custom vector icons (no camera or QR icons).
- **`DiagnosticsScreen.kt`**: Real-time Wi-Fi Direct status, network interface inspection, and connection diagnostics.

## Network & Transfer Flow

1. **Receiver** starts a Wi-Fi Direct group and binds the TCP transfer server to port `8988` on the local `p2p*` network interface.
2. **Sender** scans nearby devices using `NearbyDevicesScreen`, discovers the receiver peer, and connects via `WifiP2pManager.connect()`.
3. Once the P2P link is established, Sender connects over TCP to the Receiver's Group Owner IP (`8988`), completing the `HELLO` handshake.
4. When transferring files:
   - For each file, sender transmits `FILE_BEGIN(name, totalSize, expectedSha256)`.
   - Receiver checks for existing `.ultrap2p_part` file. If present and valid, receiver responds with `READY(offset = partialSize)`. Otherwise, `READY(offset = 0)`.
   - Sender pre-hashes skipped bytes, skips to `offset`, and transmits remaining bytes in `CHUNK` frames.
   - Receiver verifies full SHA-256 upon receiving all chunks and atomically finalizes the file.
