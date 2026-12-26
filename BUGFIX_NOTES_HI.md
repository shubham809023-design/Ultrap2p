# UltraP2P — Bug-fix notes (3 Nov 2026)

## Changes in this handoff

### 1. Wi-Fi Direct invitation loop / duplicate connect attempt

`P2pSession.connectSenderSession()` previously issued another `WifiP2pManager.connect()` request automatically when the first request had been accepted but group formation did not complete before the wait timeout. Android's `connect()` success callback means that the request was submitted; it does not mean the P2P group has finished forming. A second request during the first negotiation can cause the system invitation/approval dialog to reappear or restart negotiation.

The sender now:
- submits one connect request for the selected peer;
- waits once for group formation;
- does not cancel/re-submit the request automatically after a timeout;
- reports a clear retry message so the user can retry after the first attempt has settled;
- rethrows coroutine cancellation instead of treating it as a connection failure.

### 2. Sender socket cancellation

`TcpTransport.sendFilesSequentially()` uses blocking socket I/O on `Dispatchers.IO`. Coroutine cancellation alone does not reliably interrupt a blocking socket read. The existing watchdog now also watches the coroutine context and closes the socket promptly after cancellation, while retaining the inactivity timeout behavior.

### 3. Receiver listener cancellation

`TcpTransport.Server.start()` can block in `ServerSocket.accept()` or while reading a client. A bounded cancellation watcher now closes the active client and listening socket when the owning coroutine is cancelled, allowing the blocking I/O worker to exit. The watcher is always cancelled/shut down in `finally`.

## Checks performed in this environment

- `git diff --check`: passed.
- `bash -n build.sh test.sh`: passed.
- Kotlin/JVM compilation of the pure protocol, receiver idle policy, and send-flow state sources: passed.
- Standalone Kotlin/JVM compilation of the supplied V3 engine source pair: passed (V3 remains isolated and is not wired into the app UI or current V2 wire protocol).

## Checks not possible here

- Android Gradle build and JUnit suite were not run: this environment has no Android SDK installation and no Gradle distribution configured for this project.
- No physical Android device or second phone is attached, so Wi-Fi Direct negotiation, SAF provider behavior, and end-to-end file transfer are not device-verified.

## Important

This is a source-code bug-fix handoff, not a verified final APK. Build and run the unit tests in Termux, then test sender/receiver on two physical Android phones. Do not treat the standalone V3 starter as the active transfer protocol; the app continues to use the integrated V2 protocol until a separately tested migration is completed.
