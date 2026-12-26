# UltraP2P 2.0 — Intentional Features & Preservation Guide (Hindi)

यह दस्तावेज़ UltraP2P 2.0 के उन सभी व्यवहारों और आर्किटेक्चर निर्णयों को दर्ज करता है जो **जानबूझकर (Intentional Features)** बनाए गए हैं। किसी भी बग को ठीक करते समय इन फीचर्स को हटाना, कमजोर करना या बिना अनुमति बदलना सख्त मना है।

---

## 1. Wi-Fi Direct Reset (Global Recovery)
- **यह क्यों बनाया गया:** सिस्टम Wi-Fi को बंद/चालू किए बिना, Home Screen से ही अटके हुए Wi-Fi Direct groups, pending connects और discovery को साफ करने के लिए।
- **Expected Behavior:** Discovery बंद करना, pending connect रद्द करना, सक्रिय P2P group हटाना और manager को idle अवस्था में छोड़ना।
- **Source:** `HomeScreen.kt` (`startWifiReset`, `ResetWifiButton`), `WifiDirectSessionController.kt` (`resetActiveSession`), `WifiDirectManager.kt` (`resetWifiDirect`).
- **Preservation Rule:** Home Screen का Reset बटन और उसकी recovery प्रक्रिया नहीं हटानी है।
- **Known Implementation Gap (BUG-01):** `ReceiveScreen` अपना manager register नहीं करता और Home Screen पर overlays बंद होने के कारण `activeManager` `null` रहता है, जिससे `resetActiveSession()` बिना group हटाए `success = true` लौटा देता है।

## 2. Sender Cleanup, ConnectedPanel व Multi-Batch Flow
- **यह क्यों बनाया गया:** Transfer पूरा होने, असफल होने, cancel होने या manual disconnect पर sender-side Wi-Fi Direct group को साफ रखने के लिए, और साथ ही `ConnectedPanel` से यूज़र को एक ही कनेक्शन में दोबारा फ़ाइलें चुनने/भेजने की सुविधा देने के लिए।
- **Expected Behavior:**
  - `ConnectedPanel` से "फ़ाइलें चुनें" (multi-batch) और "डिस्कनेक्ट" (`disconnectSenderSession`) काम करते हैं।
  - Active transfer के दौरान Back/Exit confirmation (`confirmExitDialog`) `cleanupSenderP2p()` चलाता है।
- **Source:** `HomeScreen.kt` (`cleanupSenderP2p`, `disconnectSenderSession`, `ConnectedPanel`, `filePickerLauncher`, `startSending`).
- **Preservation Rule:** `ConnectedPanel`, manual disconnect और multi-batch flow को न हटाएँ।
- **Known Gaps & Product Decisions (BUG-03):**
  - `startSending()` के `DONE`/`FAILED` और `TransferProgressScreen.onCancel` पर `cleanupSenderP2p()` कॉल नहीं होता (Implementation Gap)।
  - File picker cancel (`uris.isEmpty()`) होने पर `ConnectedPanel` खुला रहता है — इसे खुला रखना है या तुरंत group हटाना है, यह **Product Decision** के अधीन है।

## 3. Receiver Server & Coroutine Lifecycle
- **यह क्यों बनाया गया:** Receiver स्क्रीन के खुलने और बंद होने के साथ TCP server और Wi-Fi Direct group का जीवनचक्र सुरक्षित रूप से जोड़ने के लिए।
- **Expected Behavior:**
  - **कब शुरू होता है:** वैध SAF destination folder, Wi-Fi Direct permissions (और Android 10–12 पर System Location) मिलने पर `startReceiverSession()` group बनाता/reuse करता है और port `45821` पर `TcpTransport.Server` शुरू करता है।
  - **कब बंद होता है:** यूज़र के Back/exit करने पर (`DisposableEffect`), 3m/30s idle timeout पर, या Wi-Fi Direct disconnect होने पर।
  - **Cancellation:** `TcpTransport.Server.start()` का cancellation watcher coroutine cancel होते ही `activeClient` व `serverSocket` बंद करता है ताकि blocking I/O अटका न रहे। `AppScopes.cleanup` screen disposal के बाद भी cleanup पूरा करता है।
- **Source:** `ReceiveScreen.kt` (`startReceiverSession`, `DisposableEffect`), `TcpTransport.kt` (`Server.start`, `Server.stop`, `cancelCurrentTransfer`), `AppScopes.kt` (`cleanup`).
- **Preservation Rule:** Screen-bound start/stop और `AppScopes.cleanup` पर async group teardown को अनावश्यक मानकर न हटाएँ।
- **Known Gap (NEW-02):** `startReceiverSession()` में `server.start()` detached `CoroutineScope(Dispatchers.Main)` पर launch होता है।

## 4. Group Cleanup Race & Group Reuse Coordination
- **यह क्यों बनाया गया:** पुराने/अटके P2P groups को हटाकर नया group बनाना (`cleanupForNewGroup`) और एक ही healthy group को अनावश्यक रूप से तोड़े बिना reuse करना (`decideGroupReuse`)।
- **Expected Behavior:** `WifiDirectManager` `groupLifecycleMutex` से group creation और reset को serialize करता है। `P2pSession` केवल positive evidence मिलने पर ही existing group reuse करता है।
- **Source:** `WifiDirectManager.kt` (`groupLifecycleMutex`, `cleanupForNewGroup`, `resetGroup`), `P2pSession.kt` (`connectSenderSession`), `P2pConnectPolicy.kt` (`decideGroupReuse`), `ReceiveScreen.kt` (`startReceiverSession`, `DisposableEffect`).
- **Preservation Rule:** बिना device testing के Wi-Fi Direct connection/reuse रणनीति न बदलें।
- **Known Gap (NEW-03):** `ReceiveScreen` जल्दी बंद करके दोबारा खोलने पर `onDispose` का async `removeGroup()` और `startReceiverSession()` का `existingGroup` reuse आपस में टकरा सकते हैं।

## 5. SHA-256 Data Integrity & SAF Rename Fallback
- **यह क्यों बनाया गया:** हर फ़ाइल को end-to-end byte-level अखंडता (SHA-256) के साथ सहेजना, और उन SAF storage providers (SD Card / OTG) को भी सपोर्ट करना जहाँ `DocumentsContract.renameDocument()` विफल हो जाता है।
- **Expected Behavior:**
  - **Normal path:** `.ultrap2p_part` पर SHA-256 सत्यापित होने के बाद `renameDocument()` से अंतिम फ़ाइल बनाई जाती है।
  - **Fallback path:** `renameDocument()` विफल होने पर `finalDoc` बनाकर `inS.copyTo(outS)` और size check किया जाता है; सफलता के बाद ही `.ultrap2p_part` हटाया जाता है।
- **Source:** `TcpTransport.kt` (`receiveFile`, `sendFilesSequentially`), `Protocol.kt` (`sha256`).
- **Preservation Rule:** SHA-256 सत्यापन को कभी कमजोर न करें।
- **Known Gap (BUG-06):** Fallback copy के बाद केवल `querySize()` जाँचा जाता है, `finalDoc` पर दोबारा SHA-256 verify नहीं होता।

## 6. Receiver Idle Timeouts & Multi-Batch Grace
- **यह क्यों बनाया गया:** बैटरी बचाने और अनिश्चित काल तक Wi-Fi Direct group खुला रहने से रोकने के लिए, बिना सक्रिय transfer या file selection में बाधा डाले।
- **Timeout & Lifecycle Rules (बदलना मना है):**
  - **Pre-authentication timeout:** **180 सेकंड (3 मिनट)** (`RECEIVER_PRE_AUTH_GRACE_MS = 180_000L`) — जब तक कोई sender authenticate न हो।
  - **Post-authentication idle timeout:** **30 सेकंड** (`RECEIVER_POST_AUTH_IDLE_TIMEOUT_MS = 30_000L`) — अंतिम authenticated गतिविधि के बाद।
  - **Multi-Batch Grace after `QUEUE_END`:** `QUEUE_END` मिलने पर receiver **तुरंत बंद नहीं होता**; वह 30 सेकंड का idle countdown रीफ्रेश करता है ताकि sender एक और batch चुन सके।
  - **Suppression:** `transferInProgress == true` या `senderSelectingFiles == true` (`PREPARE_START` से, अधिकतम 10 मिनट की सुरक्षा सीमा तक) होने पर timeout दबा रहता है।
  - **Cleanup on timeout:** 30s (या 3m) पूरा होने पर `server.stop()`, `serverJob?.cancel()`, `cancelPending()`, `removeGroup()`, `awaitGroupCleared(1500)`, `unregister()` चलता है।
- **Source:** `ReceiverIdlePolicy.kt`, `ReceiveScreen.kt` (L333–360), `TcpTransport.kt` (`isSenderSelectingFiles`, `PREPARE_START`, `PREPARE_END`, `QUEUE_END`).
- **Known Gaps:** `PHASE1_AUTO_DISCONNECT_HI.md` में pre-auth को 30s और `QUEUE_END` पर immediate cleanup लिखा है (BUG-02/BUG-04 Doc Mismatch); timestamps `System.currentTimeMillis()` उपयोग करते हैं (BUG-08)।

## 7. अन्य सभी Intentional Features (Whole-Codebase Audit)

| # | Feature | उद्देश्य व Expected Behavior | Source Location | Preservation Rule |
| :--- | :--- | :--- | :--- | :--- |
| 7.1 | **QR-free Wi-Fi Direct Peer Selection** | बिना QR स्कैन या मैन्युअल IP के Nearby Devices से peer चुनकर जुड़ना (TOFU token)। | `NearbyDevicesScreen.kt`, `P2pSession.kt`, `SessionKeys.kt` | QR auth वापस न लाएँ। (`README.md` पुराना है) |
| 7.2 | **Group Owner Intent = 0 (Receiver Owns Group)** | Receiver हमेशा GO बने और Sender client बने (`SENDER_GROUP_OWNER_INTENT = 0`); उल्टा होने पर role reject होता है। | `WifiDirectManager.kt` (`SENDER_GROUP_OWNER_INTENT`), `P2pSession.kt` | Role contract न बदलें। |
| 7.3 | **Protocol v2 & 256 KB Chunks** | `VERSION = 2` framing (`HELLO`, `PREPARE_*`, `FILE_BEGIN`, `READY`, `FILE_CHUNK`, `FILE_END`, `FILE_RESULT`, `QUEUE_END`), `CHUNK_SIZE = 256 KiB`। | `Protocol.kt`, `TcpTransport.kt` | Wire format व chunk size न बदलें। |
| 7.4 | **Partial-File Storage & Resume** | अधूरी फ़ाइल `.ultrap2p_part` में रखकर `READY(offset)` और `"wa"`/`"a"` append mode से resume करना; corruption पर ही delete करना। | `TcpTransport.kt` (`receiveFile`, `sendFilesSequentially`), `Protocol.kt` (`encodeReady`/`decodeReady`) | Resume न हटाएँ। (BUG-07: identity केवल `(name, size)` पर है) |
| 7.5 | **SAF Internal / SD / OTG Support** | `OpenDocumentTree` + `takePersistableUriPermission` + `DocumentsContract` से scoped storage पर काम करना। | `ReceiveScreen.kt` (`applyDestination`, `folderPicker`), `TcpTransport.kt` | Scoped storage न बदलें। |
| 7.6 | **Transfer Progress, Speed & Cancel** | UI को 150ms throttle पर progress, per-file speed baseline, और receiver-side `cancelCurrentTransfer()` (केवल client socket बंद, server चालू)। | `TcpTransport.kt`, `HomeScreen.kt`, `ReceiveScreen.kt`, `TransferProgressScreen.kt` | Progress/cancel UI व behavior न बदलें। |
| 7.7 | **P2P Interface & Subnet Selection** | `192.168.49.0/24`, `p2p`/`wlan1` आदि hints से केवल P2P IPv4 चुनना और cellular/VPN (`rmnet`, `tun` आदि) को अस्वीकार करना। | `WifiDirectAddress.kt` (`selectP2pLocalAddress`) | Non-P2P interfaces को कभी न चुनें। |
| 7.8 | **Anti-Flap Disconnect & Channel Reinit** | अस्थायी `CONNECTION_CHANGED` पर तुरंत server न गिराकर 3 बार confirm करना (`DISCONNECT_CONFIRM_ATTEMPTS = 3`); channel खोने पर reinit करना। | `WifiDirectManager.kt` (`queryConnectionState`, `channelListener`) | Anti-flap delay/confirm न हटाएँ। |
| 7.9 | **Wi-Fi Readiness Gate (Auto-Resume)** | Wi-Fi बंद होने पर Android Wi-Fi Panel खोलना और `WIFI_STATE_CHANGED_ACTION` सुनकर Send/Receive को स्वतः आगे बढ़ाना। | `HomeScreen.kt` (`requestWifiReady`, `wifiStateReceiver`) | Auto-resume flow बनाए रखें। |
| 7.10 | **Screen Keep-Awake & Single Overlay Nav** | Transfer के दौरान `FLAG_KEEP_SCREEN_ON`, और `HomeNavigation` enum से एक समय में केवल एक overlay (`NONE`, `NEARBY`, `RECEIVE`)। | `HomeScreen.kt`, `ReceiveScreen.kt`, `SendFlow.kt` | UI/navigation न बदलें। |
| 7.11 | **UTF-8 Boundary Error Truncation & Filename Sanitization** | `FILE_RESULT` त्रुटि संदेशों को UTF-8 character boundary पर काटना (`truncateUtf8`) और path-traversal/control chars हटाना (`sanitizeFileName`, `uniqueDisplayName`)। | `Protocol.kt`, `FileNames.kt` | सुरक्षा व Unicode शुद्धता बनाए रखें। |
| 7.12 | **Android 10–12 vs 13–15 Permissions** | API 33+ पर `NEARBY_WIFI_DEVICES` (`neverForLocation`), API <= 32 पर `ACCESS_FINE_LOCATION` व system Location toggle की जाँच। | `AndroidManifest.xml`, `WifiDirectManager.kt` | Permission model न बदलें। |
