# UltraP2P 2.0 — Live Connection Diagnostics

## इस ZIP में क्या बदला है
- Home Screen पर `Live Connection Status` बटन जोड़ा गया है।
- `More` मेनू में `Connection Status` विकल्प जोड़ा गया है।
- नया `DiagnosticsScreen.kt` Wi-Fi, आवश्यक permissions, Wi-Fi Direct API/radio, P2P group connection, Group Owner role/IP और हाल के status events दिखाता है।
- स्क्रीन हर 2.5 सेकंड में status refresh करती है।
- मौजूदा `WifiDirectManager.kt`, `WifiDirectEngine.kt` और `ReceiveScreen.kt` की connection logic को इस diagnostics UI patch के लिए नहीं बदला गया।

## Termux में उपयोग
इस ZIP को एक नए फ़ोल्डर में extract करना सबसे सुरक्षित है, फिर उस फ़ोल्डर में जाकर build करें:

```bash
cd ~/UltraP2P2

gradle --no-daemon --max-workers=2 :app:assembleDebug
```

यदि आपने ZIP को किसी दूसरे फ़ोल्डर में extract किया है, तो `cd` में उसी फ़ोल्डर का path रखें। अपने मौजूदा प्रोजेक्ट पर सीधे overwrite करने से पहले उसकी copy/backup रखें।

## सत्यापन की स्थिति
- ZIP integrity check: सफल।
- Diagnostics UI integration: source-level checks सफल।
- Android Gradle compilation: इस build environment में Gradle उपलब्ध न होने के कारण सत्यापित नहीं हुई।
- वास्तविक Android device पर runtime test: अभी नहीं किया गया।

यह diagnostics स्क्रीन Wi-Fi/Wi-Fi Direct की स्थिति और event log दिखाती है; यह TCP server/handshake की पूर्ण live telemetry नहीं दिखाती।
