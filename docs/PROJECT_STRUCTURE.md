# Project Structure — Wi-Fi Direct only

- `app/src/main/java/com/ultrap2p/app/HomeScreen.kt`: Home navigation, QR scanning sender flow, TCP file sending.
- `ReceiveScreen.kt`: receiver session lifecycle, group creation, P2P-bound TCP server and QR.
- `QrCode.kt`: v2 JSON QR payload parsing/encoding and session token generation.
- `WifiDirectManager.kt`: permission checks and Wi-Fi Direct group/connect actions.
- `WifiDirectAddress.kt`: detects local IPv4 only on a P2P-named network interface; no ordinary Wi-Fi fallback or guessed guessed private subnet address.
- `TcpTransport.kt`: framed TCP transfer, HELLO token authentication, chunk streaming and SHA-256 verification.
- `TransferEngine.kt` / `WifiDirectEngine.kt`: transfer engine contract and Wi-Fi Direct implementation.
- `SendFlow.kt`: sender UI stages.

## Network flow
Receiver creates a fresh group, binds the TCP server to the local P2P interface, then displays QR v2 (`v`, `groupName`, `groupKey`, `port`, `token`). Sender scans and validates QR, joins the group, gets the Group Owner IP and local P2P IP, then authenticates with `HELLO(token)`. No manual endpoint entry or legacy network-sharing path is supported.
