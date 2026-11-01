# UltraP2P 2.0 — Phase 1: Auto-Disconnect (30 seconds)

## इस चरण में किए गए बदलाव
- Receiver स्क्रीन पर Wi-Fi Direct group बनने और TCP server ready होने के बाद idle watchdog चलता है।
- 30 सेकंड तक authenticated sender activity या transfer न होने पर server बंद करके pending P2P work cancel, group remove और group-cleared wait किया जाता है।
- Sender के file picker खुलने पर sender एक authenticated `PREPARE_START` control frame भेजता है; इससे receiver का idle timer रुका रहता है। Picker बंद होने पर `PREPARE_END` भेजा जाता है और idle window फिर शुरू होती है। अगर picker notification खो जाए या ऐप बंद हो जाए, तो सुरक्षा के लिए यह pause अधिकतम 10 मिनट तक है।
- Sender कई चुनी हुई files सफलतापूर्वक भेजने के बाद `QUEUE_END` भेजता है। Receiver इस स्पष्ट संकेत पर तुरंत group cleanup करता है। EOF को success नहीं माना जाता, ताकि failed/aborted transfer को सफल queue completion न समझा जाए।
- Sender की तरफ file picker cancel होने पर P2P group cleanup किया जाता है; सफल queue पूरी होने पर sender group भी तुरंत साफ होता है।
- Receive स्क्रीन छोड़ने पर मौजूदा cleanup को सुरक्षित बनाया गया: current client cancel, server stop, pending connect cancel, group remove और bounded group-clear wait।
- मौजूदा UI/transfer-progress screen को जानबूझकर नहीं बदला गया।

## Protocol
- TCP protocol version 2 किया गया क्योंकि `QUEUE_END`, `PREPARE_START` और `PREPARE_END` control frames जोड़े गए हैं। इस build के sender और receiver दोनों को एक ही version पर होना चाहिए; पुराने build के साथ TCP transfer compatibility की गारंटी नहीं है।

## टेस्टिंग स्थिति
- ZIP integrity और protocol frame smoke test जाँचे गए।
- Android Gradle build इस वातावरण में नहीं चलाया गया क्योंकि Android SDK/Gradle toolchain उपलब्ध नहीं है। इसे अभी device-tested या build-verified न मानें।

## Device test checklist
1. Receiver खोलें और QR/server ready होने दें।
2. कोई sender न जोड़ें; 30 सेकंड बाद receiver group हटना चाहिए।
3. Sender QR scan करे और file picker खोले; picker खुला रहने पर 30 सेकंड timer expire नहीं होना चाहिए।
4. Picker cancel करें; 30 सेकंड idle के बाद group हटना चाहिए।
5. एक छोटी file भेजें; सफल queue के बाद दोनों तरफ group cleanup होना चाहिए।
6. 2–5 files एक साथ भेजें; बीच की files के दौरान connection नहीं टूटना चाहिए; queue पूरी होने के बाद disconnect होना चाहिए।
7. बड़ी file भेजकर देखें कि transfer/verification के दौरान timer group न हटाए।
8. दोनों फोन पर Home/Back behavior और दोबारा File Receive खोलना जाँचें।
