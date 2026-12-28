# UltraP2P 2.0 — QR-free Wi-Fi Direct file transfer

UltraP2P is a lightweight, offline, QR-free file transfer app. It uses Android Wi-Fi Direct (P2P) for device-to-device networking and framed TCP streaming with resumable transfers. It does not use ordinary Wi-Fi IP entry, manual endpoint entry, cloud services, analytics, or logins.

## Receiver flow
1. Open **File Receive** and grant the required Wi-Fi Direct permission (on Android 13+, `NEARBY_WIFI_DEVICES`; on Android 12L and earlier, `ACCESS_FINE_LOCATION`, with system Location enabled on Android 10–12).
2. The app removes a stale P2P group and creates a Receiver-owned Wi-Fi Direct group (the sender uses `groupOwnerIntent = 0`).
3. Once the P2P interface address is available, the TCP server binds only to that address on port **45821**. No folder picker is needed: incoming files are staged in app-private storage (`getExternalFilesDir(null)/UltraP2P/`) as `.ultrap2p_part` files for resume, then published through `MediaStore.Downloads` into **`Download/UltraP2P/`** after SHA-256 verification. Orphan `.ultrap2p_part` files older than 7 days are pruned when the server starts.
4. The receiver screen shows the device/group name and `Listening on port 45821`; the sender selects this device in **Nearby Devices**. The sender authenticates with TCP `HELLO(token)` / `HELLO_OK` before transfers begin.
5. Idle lifecycle:
   - **3 minutes (180 s) pre-authentication grace** when no sender has authenticated yet.
   - **30 seconds post-authentication idle timeout** after the last authenticated activity.
   - `QUEUE_END` does not shut the receiver down immediately; it refreshes the 30-second idle window so the sender can choose another batch.
   - Active transfers and an open sender file picker suppress the idle timeout (the picker pause is capped at 10 minutes).
   - All timeout/activity timestamps use `monotonicNowMs()`.
6. Leaving **File Receive** stops the server, removes the group, and invalidates the session token.

## Sender flow
1. Open **File Send** and grant the required Wi-Fi Direct permission. **Nearby Devices** scans for nearby Wi-Fi Direct peers; there is no QR scanner, camera permission, or manual IP field.
2. Tap the receiver in **Nearby Devices**. The app validates the receiver-owned group contract (sender must be a client), resolves the Group Owner address and local P2P interface address, and verifies the receiver over TCP `HELLO(token)` / `HELLO_OK` on port **45821** before opening the file picker.
3. Choose one or more files in the system picker. The sender sends `PREPARE_START` / `PREPARE_END` control frames so the receiver's idle timer pauses while the picker is open.
4. File transfer is TCP-based, chunked (256 KiB frames, protocol version 2), resumable, and SHA-256 verified end to end. Resume uses the receiver's app-private `.ultrap2p_part` file and a disk-speed prefix pre-hash; the sender pre-hashes the skipped prefix before transmitting the remainder.
5. After a successful queue, the sender keeps **ConnectedPanel** open for multi-batch sending and sends `QUEUE_END` to refresh the receiver's 30-second grace window. A stale-connection watcher polls the local P2P interface while the panel is open; if the P2P link disappears, the sender clears the session, runs P2P cleanup, and reports that the receiver disconnected. Manual disconnect, cancel, transfer failure, and exit confirmation also run sender-side P2P cleanup.

## Permissions and compatibility
- Android 13+ (`API 33+`): `NEARBY_WIFI_DEVICES` (`neverForLocation` in the manifest).
- Android 12L and earlier (`API <= 32`): `ACCESS_FINE_LOCATION` for Wi-Fi Direct operations, plus system Location enabled on Android 10–12.
- `minSdk = 29`, `compileSdk` / `targetSdk = 35`.
- No third-party QR or camera library is used; the UI is Jetpack Compose and uses custom vector icons (no camera or QR icons).
- `test.sh` and `build.sh` auto-detect `JAVA_HOME`, `ANDROID_HOME` / `ANDROID_SDK_ROOT`, and the Gradle binary.

## Important test status
This source archive has not been verified on two physical Android phones. Device support for Wi-Fi Direct group creation and exposing a P2P interface address varies, and `MediaStore.Downloads` publishing should be checked on the target Android version. A successful Gradle build or unit test run does not prove real-world pairing, Wi-Fi Direct connection, or file transfer.
