# UltraP2P 2.0 — Patch Notes

इस पैच में स्रोत कोड पर निम्न सुधार किए गए हैं:

1. Receiver progress callback अब composable से `startReceiverSession()` तक सही तरीके से पास होता है; इससे callback के scope से बाहर UI state access करने वाली Kotlin compile errors ठीक की गई हैं।
2. Receiver progress updates मुख्य/UI thread पर भेजे जाते हैं और प्रति फ़ाइल speed baseline रीसेट होती है।
3. Sender पर नई फ़ाइल शुरू होने पर speed counters रीसेट होते हैं, ताकि पिछली फ़ाइल के bytes से गलत speed न निकले।
4. Sender और Receiver दोनों को SHA-256 जाँच शुरू होने पर `VERIFYING` progress event मिलता है।
5. Receiver का Cancel अब listener server बंद करने के बजाय केवल वर्तमान client socket बंद करता है। Server का सामान्य `stop()` active client और listening socket दोनों बंद करता है।
6. Server coroutine cancellation को अलग से संभालता है और `CancellationException` को दोबारा throw करता है।

## Termux build

```bash
cd ~/UltraP2P

gradle --no-daemon --max-workers=2 :app:assembleDebug
```

APK:
`app/build/outputs/apk/debug/app-debug.apk`

## जरूरी टेस्ट

- दोनों फोन पर patched APK install करें।
- Receiver पर receive folder चुनें, फिर QR से connect करके छोटी और बड़ी फ़ाइल भेजें।
- Receiver और Sender दोनों पर progress, speed, completion और SHA-256 verification देखें।
- दो या अधिक फ़ाइलें एक साथ queue करके हर फ़ाइल की speed जाँचें।
- Receiver पर Cancel दबाकर देखें कि transfer रुकता है और receiver server अगली connection के लिए चालू रहता है।
- गलत/अनुपलब्ध destination folder के साथ failure संदेश देखें।

**सीमा:** यह source-level patch है। इस ZIP को तैयार करने वाले वातावरण में Android SDK/Gradle build tool उपलब्ध नहीं था, इसलिए APK compilation और दो-फोन runtime testing की पुष्टि नहीं की जा सकी। Build और वास्तविक डिवाइस टेस्ट के बाद ही इसे पूरी तरह verified मानें।
