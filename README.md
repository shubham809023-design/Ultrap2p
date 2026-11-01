# UltraP2P 2.0 — Wi-Fi Direct only

UltraP2P uses Android Wi-Fi Direct for device-to-device networking. It does not use ordinary Wi-Fi IP entry, legacy network-sharing credentials, or manual endpoint entry connection.

## Receiver flow
1. Open **File Receive** and grant the required Wi-Fi Direct permission.
2. The app removes a stale P2P group and creates a new group on the 5 GHz band (where supported by the device).
3. Once the P2P interface address is available, the TCP server binds only to that address.
4. The receiver shows a version-2 JSON QR payload with group name, group key, TCP port, and a random session token.
5. Leaving Receive stops the server, removes the group, and invalidates the token.

## Sender flow
1. Open **File Send** and scan the receiver's v2 QR.
2. The app validates the payload and joins the named Wi-Fi Direct group.
3. It obtains the Group Owner address and local P2P interface address, then verifies the session using TCP `HELLO(token)` / `HELLO_OK` before opening the file picker.
4. File transfer remains TCP-based, chunked, and SHA-256 verified.

## Permissions and compatibility
- Android 13+ (`API 33+`): `NEARBY_WIFI_DEVICES`.
- Android 12L and earlier: `ACCESS_FINE_LOCATION` for Wi-Fi Direct operations.
- No new runtime library is added for Wi-Fi Direct. The existing ZXing QR library is reused.

## Important test status
This source archive has not been verified on two physical Android phones. Device support for 5 GHz Wi-Fi Direct group creation and exposing a P2P interface address varies. A successful Gradle build does not prove real-world pairing or file transfer.
