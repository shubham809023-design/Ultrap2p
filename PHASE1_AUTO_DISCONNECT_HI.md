# UltraP2P 2.0 — Phase 1: Auto-Disconnect (3 मिनट Pre-Auth / 30 सेकंड Post-Auth)

## इस चरण में किए गए बदलाव
- Receiver स्क्रीन पर Wi-Fi Direct group बनने और TCP server ready होने के बाद idle watchdog चलता है।
- **Pre-authentication grace 3 मिनट (180 सेकंड)** है: जब तक कोई sender authenticate नहीं होता, 180 सेकंड बाद server बंद करके pending P2P work cancel, group remove और group-cleared wait किया जाता है।
- **Post-authentication idle timeout 30 सेकंड** है: sender authenticate होने के बाद 30 सेकंड तक कोई authenticated activity या transfer न होने पर server बंद करके cleanup किया जाता है।
- Sender के file picker खुलने पर sender एक authenticated `PREPARE_START` control frame भेजता है; इससे receiver का idle timer रुका रहता है। Picker बंद होने पर `PREPARE_END` भेजा जाता है और idle window फिर शुरू होती है। अगर picker notification खो जाए या ऐप बंद हो जाए, तो सुरक्षा के लिए यह pause अधिकतम 10 मिनट तक है।
- Sender कई चुनी हुई files सफलतापूर्वक भेजने के बाद `QUEUE_END` भेजता है। Receiver इस स्पष्ट संकेत पर **तुरंत group cleanup नहीं करता**; `QUEUE_END` 30 सेकंड की post-auth idle window को refresh करता है ताकि sender उसी connection में एक और multi-batch चुन सके। EOF को success नहीं माना जाता, ताकि failed/aborted transfer को सफल queue completion न समझा जाए।
- Transfer चल रहा हो (`transferInProgress`) या sender का file picker खुला हो (`senderSelectingFiles`, अधिकतम 10 मिनट) तो idle timeout दबा रहता है।
- Idle और activity समय की गणना `monotonicNowMs()` (`System.nanoTime() / 1_000_000L`) से होती है, ताकि wall-clock बदलने से timer प्रभावित न हो। Orphan `.ultrap2p_part` files 7 दिन से पुरानी होने पर server start पर साफ की जाती हैं (यह idle watchdog से अलग maintenance cleanup है)।
- Sender की तरफ file picker cancel होने पर `ConnectedPanel` खुला रहता है (Product Decision), ताकि user दोबारा files चुन सके या मैन्युअल डिस्कनेक्ट कर सके। सफल queue के बाद भी `ConnectedPanel` multi-batch के लिए खुला रहता है; एक stale-connection watcher local P2P interface की जाँच करता है और link चले जाने पर session clear करके P2P cleanup करता है। Manual disconnect, transfer failure, cancel और exit confirmation पर sender-side P2P cleanup चलता है।
- Receive स्क्रीन छोड़ने पर मौजूदा cleanup को सुरक्षित बनाया गया: current client cancel, server stop, pending connect cancel, group remove और bounded group-clear wait। नई receiver session शुरू होने से पहले पिछला async cleanup job join किया जाता है।
- मौजूदा UI/transfer-progress screen को जानबूझकर नहीं बदला गया (transfer progress पर Retry/Close actions अपवाद हैं)।

## Protocol
- TCP protocol version 2 है क्योंकि `QUEUE_END`, `PREPARE_START` और `PREPARE_END` control frames जोड़े गए हैं। इस build के sender और receiver दोनों को एक ही version पर होना चाहिए; पुराने build के साथ TCP transfer compatibility की गारंटी नहीं है।

## टेस्टिंग स्थिति
- ZIP integrity और protocol frame smoke test जाँचे गए।
- Android Gradle build इस वातावरण में नहीं चलाया गया क्योंकि Android SDK/Gradle toolchain उपलब्ध नहीं है। इसे अभी device-tested या build-verified न मानें।

## Device test checklist
1. Receiver खोलें और server ready होने दें (कोई QR नहीं; Nearby Devices में receiver दिखाई देगा)।
2. कोई sender न जोड़ें; 3 मिनट (180 सेकंड) बाद receiver group हटना चाहिए।
3. Sender **Nearby Devices** से receiver चुनकर file picker खोले; picker खुला रहने पर 30 सेकंड timer expire नहीं होना चाहिए।
4. Picker cancel करें; `ConnectedPanel` खुला रहना चाहिए; receiver पर 30 सेकंड idle के बाद group हटना चाहिए और sender का stale watcher session साफ करे।
5. एक छोटी file भेजें; सफल queue (`QUEUE_END`) के बाद receiver तुरंत बंद नहीं होना चाहिए — 30 सेकंड का multi-batch grace मिलना चाहिए।
6. 2–5 files एक साथ भेजें; बीच की files के दौरान connection नहीं टूटना चाहिए; queue पूरी होने और 30 सेकंड idle के बाद disconnect होना चाहिए।
7. बड़ी file भेजकर देखें कि transfer/verification के दौरान timer group न हटाए।
8. दोनों फोन पर Home/Back behavior, manual disconnect और दोबारा File Receive खोलना जाँचें।
