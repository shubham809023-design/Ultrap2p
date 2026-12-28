# UltraP2P 2.0 — Intentional Features & Preservation Guide (Hindi)

यह दस्तावेज़ UltraP2P 2.0 के उन सभी व्यवहारों और आर्किटेक्चर निर्णयों को दर्ज करता है जो **जानबूझकर (Intentional Features)** बनाए गए हैं। किसी भी बग को ठीक करते समय इन फीचर्स को हटाना, कमजोर करना या बिना अनुमति बदलना सख्त मना है।

---

## 1. Wi-Fi Direct Reset (Global Recovery)
- **यह क्यों बनाया गया:** सिस्टम Wi-Fi को बंद/चालू किए बिना, Home Screen से ही अटके हुए Wi-Fi Direct groups, pending connects और discovery को साफ करने के लिए।
- **Expected Behavior:** Discovery बंद करना, pending connect रद्द करना, सक्रिय P2P group हटाना और manager को idle अवस्था में छोड़ना।
- **Source:** `HomeScreen.kt` (`startWifiReset`, `ResetWifiButton`), `WifiDirectSessionController.kt` (`resetActiveSession`, `register`, `unregister`), `WifiDirectManager.kt` (`resetWifiDirect`), `ReceiveScreen.kt`, `NearbyDevicesScreen.kt`.
- **Preservation Rule:** Home Screen का Reset बटन और उसकी recovery प्रक्रिया नहीं हटानी है।
- **Fixed (BUG-01):** `ReceiveScreen` और `NearbyDevicesScreen` अपने manager को `WifiDirectSessionController` में register/unregister करते हैं; Home Screen `resetActiveSession(appContext)` को `fallbackContext` पास करता है, और `activeManager` `null` होने पर controller एक temporary manager बनाकर leftover system group/discovery/pending connect साफ करता है। अब reset बिना group हटाए झूठा `success = true` नहीं लौटाता।

## 2. Sender Cleanup, ConnectedPanel व Multi-Batch Flow
- **यह क्यों बनाया गया:** Transfer पूरा होने, असफल होने, cancel होने या manual disconnect पर sender-side Wi-Fi Direct group को साफ रखने के लिए, और साथ ही `ConnectedPanel` से यूज़र को एक ही कनेक्शन में दोबारा फ़ाइलें चुनने/भेजने की सुविधा देने के लिए।
- **Expected Behavior:**
  - `ConnectedPanel` से "फ़ाइलें चुनें" (multi-batch) और "डिस्कनेक्ट" (`disconnectSenderSession`) काम करते हैं।
  - Active transfer के दौरान Back/Exit confirmation (`confirmExitDialog`) `cleanupSenderP2p()` चलाता है।
  - `FAILED` state पर Back/Close और `TransferProgressScreen.onCancel` sender connection state clear करके `cleanupSenderP2p()` चलाते हैं।
  - सफल queue के बाद `ConnectedPanel` multi-batch के लिए खुला रहता है; पुराने कनेक्शन से अटके रहने से बचने के लिए **sender stale `ConnectedPanel` disconnect watcher** (`LaunchedEffect` में हर 2 सेकंड पर `WifiDirectAddress.isLocalAddressPresent(local)`) local P2P interface की जाँच करता है। Interface न मिलने पर state clear, `cleanupSenderP2p()`, और "Receiver डिस्कनेक्ट हो गया" संदेश दिखाया जाता है।
  - File picker cancel (`uris.isEmpty()`) पर `ConnectedPanel` खुला रहता है — यह जानबूझकर Product Decision है (user दोबारा pick या manual disconnect कर सकता है)।
- **Source:** `HomeScreen.kt` (`cleanupSenderP2p`, `disconnectSenderSession`, `ConnectedPanel`, `filePickerLauncher`, `startSending`, `LaunchedEffect(sendFlow.stage, senderLocalAddress, activeTransfer)`), `TransferProgressScreen.kt`.
- **Preservation Rule:** `ConnectedPanel`, manual disconnect, multi-batch flow और stale-connection watcher को न हटाएँ।
- **Fixed (BUG-03):** पहले documented cleanup gaps (DONE/FAILED और TransferProgressScreen.onCancel पर cleanup न होना) अब resolve हो चुके हैं: FAILED/cancel/exit/manual disconnect cleanup करते हैं, DONE पर multi-batch panel जानबूझकर खुला रहता है, stale watcher link टूटने पर cleanup करता है, और picker cancel पर panel खुला रखना documented product decision है।

## 3. Receiver Server & Coroutine Lifecycle
- **यह क्यों बनाया गया:** Receiver स्क्रीन के खुलने और बंद होने के साथ TCP server और Wi-Fi Direct group का जीवनचक्र सुरक्षित रूप से जोड़ने के लिए।
- **Expected Behavior:**
  - **कब शुरू होता है:** Wi-Fi Direct permissions (और Android 10–12 पर System Location) मिलने पर `startReceiverSession()` group बनाता/reuse करता है और port `45821` पर `TcpTransport.Server` शुरू करता है। कोई फ़ोल्डर picker नहीं है; incoming files app-private temp (`getExternalFilesDir(null)/UltraP2P/`) में `.ultrap2p_part` के रूप में stage होती हैं और SHA-256 verify के बाद `MediaStore.Downloads` के `Download/UltraP2P/` में publish होती हैं।
  - **कब बंद होता है:** यूज़र के Back/exit करने पर (`DisposableEffect`), 3 मिनट pre-auth / 30 सेकंड post-auth idle timeout पर, या Wi-Fi Direct disconnect होने पर। `QUEUE_END` immediate shutdown नहीं करता; 30 सेकंड का multi-batch grace refresh होता है।
  - **Cancellation:** `TcpTransport.Server.start()` का cancellation watcher coroutine cancel होते ही `activeClient` व `serverSocket` बंद करता है ताकि blocking I/O अटका न रहे। `AppScopes.cleanup` screen disposal के बाद भी cleanup पूरा करता है।
  - **Cleanup ordering:** `onDispose` में शुरू किया गया async cleanup job (`pendingReceiverCleanupJob`) नई `startReceiverSession()` में join किया जाता है, ताकि पुराना `removeGroup()` नई session के group reuse/creation से न टकराए।
- **Source:** `ReceiveScreen.kt` (`startReceiverSession`, `DisposableEffect`, `pendingReceiverCleanupJob`), `TcpTransport.kt` (`Server.start`, `Server.stop`, `cancelCurrentTransfer`), `AppScopes.kt` (`cleanup`).
- **Preservation Rule:** Screen-bound start/stop, tracked `serverJob`, और `AppScopes.cleanup` पर async group teardown को अनावश्यक मानकर न हटाएँ।
- **Fixed (NEW-02):** `startReceiverSession()` में `server.start()` अब detached `CoroutineScope(Dispatchers.Main)` पर नहीं चलता; वह screen-provided `serverScope.launch(Dispatchers.Main)` पर चलता है और उसका job `setServerJob` के ज़रिए `serverJob` में track होता है, जिसे idle timeout, Wi-Fi Direct disconnect और screen dispose पर cancel किया जाता है।
- **Fixed (NEW-03):** जल्दी close/reopen race के लिए `onDispose` का async cleanup job track होता है और नया `startReceiverSession()` use करने से पहले `pendingReceiverCleanupJob?.join()` करता है, इसलिए पुराना `removeGroup()` और नया `existingGroup` reuse एक साथ नहीं टकराते।

## 4. Group Cleanup Race & Group Reuse Coordination
- **यह क्यों बनाया गया:** पुराने/अटके P2P groups को हटाकर नया group बनाना (`cleanupForNewGroup`) और एक ही healthy group को अनावश्यक रूप से तोड़े बिना reuse करना (`decideGroupReuse`)।
- **Expected Behavior:** `WifiDirectManager` `groupLifecycleMutex` से group creation और reset को serialize करता है। `P2pSession` केवल positive evidence मिलने पर ही existing group reuse करता है।
- **Source:** `WifiDirectManager.kt` (`groupLifecycleMutex`, `cleanupForNewGroup`, `resetGroup`), `P2pSession.kt` (`connectSenderSession`), `P2pConnectPolicy.kt` (`decideGroupReuse`), `ReceiveScreen.kt` (`startReceiverSession`, `DisposableEffect`).
- **Preservation Rule:** बिना device testing के Wi-Fi Direct connection/reuse रणनीति न बदलें।

## 5. SHA-256 Data Integrity & MediaStore Publishing
- **यह क्यों बनाया गया:** हर फ़ाइल को end-to-end byte-level अखंडता (SHA-256) के साथ सहेजना और Android 10–15 scoped storage में सीधे `Download/UltraP2P/` में उपलब्ध कराना, बिना folder chooser के।
- **Expected Behavior:**
  - **Temp staging:** Incoming data app-private `getExternalFilesDir(null)/UltraP2P/` में `.ultrap2p_part` फ़ाइल में लिखी जाती है; resume पर matching partial append mode में खोली जाती है।
  - **Verification before publish:** `FILE_END` का SHA-256 और expected size verify होने के बाद ही temp फ़ाइल publish होती है।
  - **MediaStore publish:** `MediaStore.Downloads` में `RELATIVE_PATH = "Download/UltraP2P/"`, unique display name, `MIME_TYPE` और `IS_PENDING = 1` से entry बनती है, temp फ़ाइल copy होती है, फिर `IS_PENDING = 0` किया जाता है।
  - **Post-publish verification:** Publish के बाद published URI को दोबारा खोलकर उसकी size और SHA-256 expected hash से match की जाती है। Failure पर published entry delete होती है और temp `.ultrap2p_part` resume के लिए रखी जाती है; सफलता के बाद ही temp part delete होती है।
  - **Orphan cleanup:** Server start पर app-private temp dir में 7 दिन से पुरानी `.ultrap2p_part` फ़ाइलें साफ की जाती हैं।
- **Source:** `TcpTransport.kt` (`receiveFile`, `tempReceiveDirectory`, `queryCompletedDownloadNames`, `pruneStalePartFiles`), `Protocol.kt` (`sha256`), `ReceiveScreen.kt` (`formatFolderLabel`), `FileNames.kt` (`uniqueDisplayName`).
- **Preservation Rule:** SHA-256 सत्यापन को कभी कमजोर न करें; publish के बाद की re-verification और temp-part की resume सुरक्षा न हटाएँ।
- **Fixed (BUG-06):** MediaStore publish के बाद fallback copy जैसी केवल-size जाँच नहीं रही; अब published URI की size के साथ पूरा SHA-256 digest भी दोबारा verify होता है।

## 6. Receiver Idle Timeouts & Multi-Batch Grace
- **यह क्यों बनाया गया:** बैटरी बचाने और अनिश्चित काल तक Wi-Fi Direct group खुला रहने से रोकने के लिए, बिना सक्रिय transfer या file selection में बाधा डाले।
- **Timeout & Lifecycle Rules (बदलना मना है):**
  - **Pre-authentication timeout:** **180 सेकंड (3 मिनट)** (`RECEIVER_PRE_AUTH_GRACE_MS = 180_000L`) — जब तक कोई sender authenticate न हो।
  - **Post-authentication idle timeout:** **30 सेकंड** (`RECEIVER_POST_AUTH_IDLE_TIMEOUT_MS = 30_000L`) — अंतिम authenticated गतिविधि के बाद।
  - **Multi-Batch Grace after `QUEUE_END`:** `QUEUE_END` मिलने पर receiver **तुरंत बंद नहीं होता**; वह 30 सेकंड का idle countdown रीफ्रेश करता है ताकि sender एक और batch चुन सके। EOF को queue completion नहीं माना जाता।
  - **Suppression:** `transferInProgress == true` या `senderSelectingFiles == true` (`PREPARE_START` से, अधिकतम 10 मिनट की सुरक्षा सीमा तक) होने पर timeout दबा रहता है।
  - **Monotonic timestamps:** `ReceiveScreen.kt` और `TcpTransport.kt` में idle/activity timing `monotonicNowMs()` (`System.nanoTime() / 1_000_000L`) से होती है; wall-clock `System.currentTimeMillis()` केवल 7-दिन orphan temp-file pruning के लिए उपयोग होता है।
  - **Cleanup on timeout:** 30s (या 3m) पूरा होने पर `server.stop()`, `serverJob?.cancel()`, `cancelPending()`, `removeGroup()`, `awaitGroupCleared(1500)`, `WifiDirectSessionController.unregister()`, `unregister()` चलता है।
- **Source:** `ReceiverIdlePolicy.kt`, `ReceiveScreen.kt`, `TcpTransport.kt` (`monotonicNowMs`, `isSenderSelectingFiles`, `PREPARE_START`, `PREPARE_END`, `QUEUE_END`).
- **Fixed (BUG-02 / BUG-04 / BUG-08):** `PHASE1_AUTO_DISCONNECT_HI.md` अब 3 मिनट pre-auth और `QUEUE_END` के 30 सेकंड multi-batch grace को सही दर्शाता है; timeout/activity timestamps `monotonicNowMs()` का उपयोग करते हैं।

## 7. अन्य सभी Intentional Features (Whole-Codebase Audit)

| # | Feature | उद्देश्य व Expected Behavior | Source Location | Preservation Rule |
| :--- | :--- | :--- | :--- | :--- |
| 7.1 | **QR-free Wi-Fi Direct Peer Selection** | बिना QR स्कैन या मैन्युअल IP के Nearby Devices से peer चुनकर जुड़ना (session token `HELLO`/`HELLO_OK` में; receiver first sender token bind करता है और idle होने पर token rotate कर सकता है)। | `NearbyDevicesScreen.kt`, `P2pSession.kt`, `SessionKeys.kt` | QR auth वापस न लाएँ; `README.md` अब QR-free flow के अनुरूप है। |
| 7.2 | **Group Owner Intent = 0 (Receiver Owns Group)** | Receiver हमेशा GO बने और Sender client बने (`SENDER_GROUP_OWNER_INTENT = 0`); उल्टा होने पर role reject होता है। | `WifiDirectManager.kt` (`SENDER_GROUP_OWNER_INTENT`), `P2pSession.kt` | Role contract न बदलें। |
| 7.3 | **Protocol v2 & 256 KB Chunks** | `VERSION = 2` framing (`HELLO`, `HELLO_OK`, `PREPARE_*`, `FILE_BEGIN`, `READY`, `FILE_CHUNK`, `FILE_END`, `FILE_RESULT`, `QUEUE_END`), `CHUNK_SIZE = 256 KiB`, optional content tag metadata। | `Protocol.kt`, `TcpTransport.kt` | Wire format व chunk size न बदलें। |
| 7.4 | **App-Private Partial-File Staging & Resume** | अधूरी फ़ाइल app-private `getExternalFilesDir(null)/UltraP2P/` में `.ultrap2p_part` के रूप में रखकर `READY(offset)` और append mode से resume करना; identity filename + expected size + content tag (पहले 64 KiB SHA-256 prefix) से बनती है; corruption/size/SHA error पर delete, network interruption पर resume के लिए retain; server start पर 7 दिन से पुरानी orphan `.ultrap2p_part` files prune। | `TcpTransport.kt` (`receiveFile`, `sendFilesSequentially`, `pruneStalePartFiles`, `computeContentTag`), `Protocol.kt` (`encodeFileMeta`/`decodeFileMeta`, `encodeReady`/`decodeReady`) | Resume और 7-दिन cleanup न हटाएँ। (Fixed BUG-07: identity अब केवल `(name, size)` नहीं है।) |
| 7.5 | **MediaStore.Downloads Publishing (Download/UltraP2P/)** | कोई folder chooser नहीं; verified files `MediaStore.Downloads` के `Download/UltraP2P/` में `IS_PENDING` workflow से publish होती हैं और published copy की size + SHA-256 दोबारा verify होती है। | `ReceiveScreen.kt` (`formatFolderLabel`), `TcpTransport.kt` (`receiveFile`, `queryCompletedDownloadNames`), `FileNames.kt` (`uniqueDisplayName`) | Scoped storage publish flow और post-publish verification न बदलें। |
| 7.6 | **Transfer Progress, Speed & Cancel** | UI को 150ms throttle पर progress, per-file speed baseline, और receiver-side `cancelCurrentTransfer()` (केवल client socket बंद, server चालू)। Sender failure screen पर Retry/Close actions। | `TcpTransport.kt`, `HomeScreen.kt`, `ReceiveScreen.kt`, `TransferProgressScreen.kt` | Progress/cancel UI व behavior न बदलें। |
| 7.7 | **P2P Interface & Subnet Selection** | `192.168.49.0/24`, `p2p`/`wlan1` आदि hints से केवल P2P IPv4 चुनना और cellular/VPN (`rmnet`, `tun` आदि) को अस्वीकार करना। | `WifiDirectAddress.kt` (`selectP2pLocalAddress`) | Non-P2P interfaces को कभी न चुनें। |
| 7.8 | **Anti-Flap Disconnect & Channel Reinit** | अस्थायी `CONNECTION_CHANGED` पर तुरंत server न गिराकर 3 बार confirm करना (`DISCONNECT_CONFIRM_ATTEMPTS = 3`); channel खोने पर reinit करना। | `WifiDirectManager.kt` (`queryConnectionState`, `channelListener`) | Anti-flap delay/confirm न हटाएँ। |
| 7.9 | **Wi-Fi Readiness Gate (Auto-Resume)** | Wi-Fi बंद होने पर Android Wi-Fi Panel खोलना और `WIFI_STATE_CHANGED_ACTION` सुनकर Send/Receive को स्वतः आगे बढ़ाना। | `HomeScreen.kt` (`requestWifiReady`, `wifiStateReceiver`) | Auto-resume flow बनाए रखें। |
| 7.10 | **Screen Keep-Awake & Single Overlay Nav** | Transfer के दौरान `FLAG_KEEP_SCREEN_ON`, और `HomeNavigation` enum से एक समय में केवल एक overlay (`NONE`, `NEARBY`, `RECEIVE`)। | `HomeScreen.kt`, `ReceiveScreen.kt`, `SendFlow.kt` | UI/navigation न बदलें। |
| 7.11 | **UTF-8 Boundary Error Truncation & Filename Sanitization** | `FILE_RESULT` त्रुटि संदेशों को UTF-8 character boundary पर काटना (`truncateUtf8`) और path-traversal/control chars हटाना (`sanitizeFileName`, `uniqueDisplayName`)। | `Protocol.kt`, `FileNames.kt` | सुरक्षा व Unicode शुद्धता बनाए रखें। |
| 7.12 | **Android 10–12 vs 13–15 Permissions** | API 33+ पर `NEARBY_WIFI_DEVICES` (`neverForLocation`), API <= 32 पर `ACCESS_FINE_LOCATION` व system Location toggle की जाँच। | `AndroidManifest.xml`, `WifiDirectManager.kt` | Permission model न बदलें। |
| 7.13 | **Sender Stale ConnectedPanel Disconnect Watcher** | Idle `CONNECTED` / `DONE` state में local P2P interface हर 2 सेकंड पर जाँचकर link टूटने पर session clear, `cleanupSenderP2p()` और user संदेश दिखाना। | `HomeScreen.kt` (`LaunchedEffect(sendFlow.stage, senderLocalAddress, activeTransfer)`) | Watcher न हटाएँ; stale session cleanup बनाए रखें। |
