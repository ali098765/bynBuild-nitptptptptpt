# مترجمه (Motarjama)

تطبيق أندرويد (Android 10+ / API 29+) مبني بـ **Kotlin + Jetpack Compose** للترجمة النصّية الفورية العائمة لصوت الجهاز فقط (بدون دبلجة صوتية وبدون ترجمة أو تعرف صوتي أوفلاين).

## الميزات الرئيسية

- **التقاط صوت الجهاز الداخلي:** `MediaProjection` + `AudioPlaybackCaptureConfiguration` بصيغة `16 kHz / 16-bit mono PCM` (إطارات `20 ms` لأقل تأخير ممكن مع أولوية `THREAD_PRIORITY_URGENT_AUDIO`).
- **نموذج ذكاء اصطناعي واحد فقط:** `models/gemini-3.5-live-translate-preview` عبر بروتوكول `BidiGenerateContent` WebSocket:
  - `generationConfig.translationConfig`: `{ "targetLanguageCode": "ar", "echoTargetLanguage": true }`
  - `inputAudioTranscription: {}` و `outputAudioTranscription: {}`
  - `sessionResumption: {}` (بدون `handle: null` في الجلسة الجديدة، مع استعادة تلقائية عبر `newHandle` عند الانقطاع أو `GoAway`)
  - إخراج بالفصحى المبسّطة (`ar-STANDARD` بأسلوب Netflix)
- **معالجة صوتية تلقائية مخفية (`LiveAudioEnhancer`):** مفعّلة دائماً ومخفية تماماً من الواجهة:
  1. فلتر ترددات عالية `80 Hz`
  2. موازن وضوح صوت (`-2 dB @ 220 Hz`، `+4 dB @ 2.5 kHz`)
  3. كاشف كلام وهمس متكيّف (`SPEECH_HOLD_CHUNKS = 12`) مدعوم بقناة جانبية لنطاق الكلام (`300–3400 Hz`) كي لا تُضعِف الانفجارات والموسيقى رفع الهمس في الأفلام
  4. كتم الضوضاء معطّل تماماً (`NOISE_SUPPRESS_GAIN = 1.0f` و `targetNoiseGain = 1.0f`)
  5. رفع الهمس التلقائي (AGC متكيّف `1.8x–5.0x` يعود بلطف إلى `1.0f` في السكوت ولا ينزل تحته + ضاغط `3:1` فوق `0.55f`)
  6. ليمتّر ناعم `tanh` فوق `0.85f`
- **تحسينات الدقة والسرعة للأفلام والهمس (متوافقة مع المعايير):**
  - `realtimeInputConfig.automaticActivityDetection`: حساسية عالية لبداية الكلام والهمس (`START_SENSITIVITY_HIGH`)، صبر على الوقفات الدرامية منتصف الجملة (`END_SENSITIVITY_LOW`)، ذاكرة استباق `prefixPaddingMs = 300` ومهلة صمت `silenceDurationMs = 600`.
  - `contextWindowCompression.slidingWindow`: لدعم مشاهدة الأفلام الطويلة بدون قطع الجلسة بسبب امتلاء السياق (مع تراجع تلقائي فوري إلى الإعداد الأساسي إذا رفض الخادم التجريبي أي حقل اختياري).
  - `TCP_NODELAY` على مقبس OkHttp WebSocket لإرسال إطارات `20 ms` فوراً بدون تأخير Nagle.
  - مخزن استرجاع صغير (`~160 ms`) عند الاستيقاظ من الصمت التام لضمان عدم قص أول حرف في الجملة المهموسة، ومخزن قصير أثناء إعادة الاتصال.
- **منع التكرار والصمت التام:**
  - إيقاف إرسال الصوت فقط عند `newAmp < 0.004f` لأكثر من 8 دفعات متتالية، وعودة فورية عند `>= 0.004f`.
  - تمرير الأجزاء الجديدة فقط (delta) إلى `setOutput(delta)` مع حفظ `lastEmittedNorm` (بطول 8 أحرف فأكثر بعد التنظيف) لمنع التكرار المباشر.
- **نافذة ترجمة نصّية عائمة (`CaptionOverlayView` + `OutlinedTextView` + `TwoLineLocker`):**
  - `TYPE_APPLICATION_OVERLAY` قابلة للتحريك وتغيير الحجم من جميع الزوايا والأطراف مع التكيف مع تدوير الشاشة للأفلام بالوضع الأفقي.
  - أزرار: إغلاق، مسح، إعدادات، وتمرير اللمس (`FLAG_NOT_TOUCHABLE`) مع زر فك قفل صغير قابل للتحريك.
  - قفل صارم على سطرين يملأ السطر السفلي كلمة بكلمة ثم يصعد السطر المكتمل بالكامل للأعلى ويختفي الأقدم.

## ملاحظة نظام أندرويد (DRM)

يلتقط `AudioPlaybackCaptureConfiguration` صوت التطبيقات غير المحمية (مثل يوتيوب، تيليغرام، المتصفح، ومشغلات الفيديو المحلية). أما التطبيقات التي تفرض حماية DRM صارمة على المحتوى على مستوى النظام فقد تمنع التقاط الصوت من النظام نفسه.

## بناء ملف APK عبر GitHub Actions

المشروع يحتوي على سير عمل جاهز في `.github/workflows/build-apk.yml`:

1. ارفع هذا المجلد إلى مستودع GitHub جديد.
2. ادفع إلى فرع `main` (أو شغّل السير يدوياً من تبويب **Actions**).
3. سيتم تنفيذ:
   ```bash
   gradle testDebugUnitTest assembleDebug --stacktrace
   ```
4. حمّل ملف **`app-debug.apk`** من قسم **Artifacts** (`motarjama-debug-apk`).
