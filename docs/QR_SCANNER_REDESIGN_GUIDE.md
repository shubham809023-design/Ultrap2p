# UltraP2P — QR Scanner Redesign Architecture & Guide

यह गाइड UltraP2P 2.0 के QR Scanner Screen के वर्तमान आर्किटेक्चर, फाइलों की निर्भरता और रिडिजाइन (Redesign) के मुख्य बिंदुओं को समझाती है।

---

## 1. Relevant Files Overview

| File | Path | Role in QR Scanner & Redesign |
|---|---|---|
| **`QrScannerScreen.kt`** | `app/src/main/java/com/ultrap2p/app/QrScannerScreen.kt` | **मुख्य स्कैनर स्क्रीन** — CameraX `PreviewView`, `ImageAnalysis`, ZXing QR डिकोडिंग लूप, और व्यूफाइंडर UI। |
| **`HomeScreen.kt`** | `app/src/main/java/com/ultrap2p/app/HomeScreen.kt` | **होम स्क्रीन व स्कैनर लॉन्चर** — `showScanner` स्टेट, कैमरा परमिशन ट्रिगर, और स्कैन के बाद Wi-Fi Direct कनेक्शन हैंडशेक। |
| **`ReceiveScreen.kt`** | `app/src/main/java/com/ultrap2p/app/ReceiveScreen.kt` | **QR कोड जनरेटर** — ZXing `QRCodeWriter` से Wi-Fi Direct क्रेडेंशियल्स का QR कोड रेंडर करता है। |
| **`QrCode.kt`** | `app/src/main/java/com/ultrap2p/app/QrCode.kt` | **QR Payload मॉडल** — `P2pQrPayload` डेटाक्लास, JSON इनकोडिंग/डिकोडिंग और टोकन वैलिडेशन। |
| **`WifiDirectManager.kt`** | `app/src/main/java/com/ultrap2p/app/WifiDirectManager.kt` | **Wi-Fi Direct कनेक्शन मैनेजर** — QR से मिले `groupName` और `groupKey` (WPA2 passphrase) से सीधे कनेक्ट करता है। |
| **`WifiDirectEngine.kt`** | `app/src/main/java/com/ultrap2p/app/WifiDirectEngine.kt` | Wi-Fi Direct इंजन और नेटवर्क स्टेट मॉनिटरिंग। |
| **`WifiDirectAddress.kt`** | `app/src/main/java/com/ultrap2p/app/WifiDirectAddress.kt` | P2P इंटरफ़ेस (`p2p-wlan0-X`) का वास्तविक IPv4 एड्रेस डिटेक्ट करता है। |
| **`ThemeComponents.kt`** | `app/src/main/java/com/ultrap2p/app/ThemeComponents.kt` | **डिजाइन सिस्टम टोकन्स** — कलर्स (`Ink`, `Cyan`, `Violet`, `Glass`), कार्ड्स, ग्रेडिएंट्स और बटन्स। |
| **`AppIcons.kt`** | `app/src/main/java/com/ultrap2p/app/AppIcons.kt` | इन-ऐप वेक्टर आइकन्स (Material Icons / Custom Path)। |
| **`MainActivity.kt`** | `app/src/main/java/com/ultrap2p/app/MainActivity.kt` | Edge-to-edge डिस्प्ले और स्टेटस बार / नेविगेशन बार हैंडलिंग। |
| **`SendFlow.kt`** | `app/src/main/java/com/ultrap2p/app/SendFlow.kt` | सेंडर के फ्लो स्टेट्स (`IDLE`, `SCANNING_QR`, `JOINING_GROUP`, `VERIFYING`, `TRANSFERRING`)। |
| **`Protocol.kt`** | `app/src/main/java/com/ultrap2p/app/Protocol.kt` | पोर्ट (`45821`), बफ़र साइज और प्रोटोकॉल डेफिनिशन्स। |
| **`AndroidManifest.xml`** | `app/src/main/AndroidManifest.xml` | कैमरा परमिशन (`CAMERA`), वाई-फाई डायरेक्ट परमिशन (`NEARBY_WIFI_DEVICES`) और हार्डवेयर फीचर्स। |
| **`res/`** | `app/src/main/res/` | एंड्रॉइड रिसोर्स डायरेक्टरी (`values/strings.xml`, `drawable/`, `mipmap/`, `xml/`)। |
| **`build.gradle.kts`** | `app/build.gradle.kts` | CameraX, ML Kit, ZXing, और Jetpack Compose की सभी वर्जन्स व डिपेंडेंसीज। |

---

## 2. Current QR Scanner Architecture

1. **Camera Lifecycle**:
   - `ProcessCameraProvider.getInstance(context)` से कैमरा लाइफसाइकिल बाइंड होता है।
   - `CameraSelector.DEFAULT_BACK_CAMERA` इस्तेमाल होता है।
2. **Analysis Pipeline**:
   - `ImageAnalysis.Builder()` के साथ `STRATEGY_KEEP_ONLY_LATEST` बैकप्रेशर सेट है।
   - `imageProxy` के Luminance plane से `PlanarYUVLuminanceSource` बनाकर ZXing `HybridBinarizer` और `QRCodeReader` से फ्रेम प्रोसेस होती है।
3. **Scan Callback**:
   - जैसे ही वैलिड QR मिलता है, मेन थ्रेड पर `onQrScanned(value)` कॉल होता है।
   - `handled = true` से डुप्लिकेट कॉल्स ब्लॉक होते हैं और कैमरा रिसोर्स रिलीज़ होता है।
4. **QR Data Format**:
   - JSON पेलोड:
     ```json
     {
       "v": 2,
       "groupName": "DIRECT-xy-UltraP2P",
       "groupKey": "xxxxxxxxxxxxxxxx",
       "port": 45821,
       "token": "session-auth-token",
       "deviceAddress": "optional-mac"
     }
     ```

---

## 3. Redesign Recommendations for `QrScannerScreen.kt`

- **Full-bleed Camera Preview**: कैमरा व्यू को पूरे बैकग्राउंड में रेंडर करके ऊपर ट्रांसलूसेंट ओवरले (Darkened Cutout) दें।
- **Modern Reticle / Corner Accents**: गोल कोनों वाले 4 कॉर्नर ब्रैकेट्स (`RoundedCornerShape` / Path) और एनिमेटेड लेजर / स्कैनिंग बार।
- **Flashlight / Torch Toggle**: `cameraControl.enableTorch(torchEnabled)` बटन ऊपर दाईं ओर।
- **Pinch-to-Zoom & Tap-to-Focus**: `cameraControl.setZoomRatio()` और `FocusMeteringAction`।
- **Haptic Feedback**: QR मिलते ही `context.getSystemService(Vibrator::class.java).vibrate(...)`।
- **Hindi & English Micro-copy**: स्थिति के अनुसार स्पष्ट संदेश ("कैमरा को QR के सामने लाएं", "कनेक्ट हो रहा है…")।
