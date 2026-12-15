# LREC Converter · محوّل LREC

[English](#english) · [العربية](#العربية)

## English

LREC Converter converts supported LREC screen recordings on Android to MP4 video, MP3 audio, or both. It uses Flutter for the interface and Android's native media APIs for video encoding and playback.

**[Download Android APK v1.0.2](https://github.com/AMRZueib/LREC-Converter/releases/download/v1.0.2/LREC-Converter-Android-v1.0.2.apk)** · [Release notes and SHA-256](https://github.com/AMRZueib/LREC-Converter/releases/latest)

Requires Android 8.0 (API 26) or later. Open the APK on your device and follow Android's installation prompt. Pick **Check for updates** in Settings, or turn on the optional launch check. Conversion runs offline. Update checks contact GitHub for release information.

**If installation fails**, download `LREC-Converter-Android-v1.0.2.apk` directly from the release and compare its SHA-256 with `LREC-Converter-Android-v1.0.2.apk.sha256`. If the browser stalls at 100%, open this release in a full browser tab and retry. Open the completed file in Downloads. If Android refuses it, keep the exact error text, device model, Android version and whether this was an update. Please omit personal files and recordings from reports.

## Saving results

Open the completion notification or use **Save results** in History to name and save the converted files. Android 10 and newer saves to `Downloads/LREC`. Android 8 and 9 ask you to choose a folder. The **Open folder** action opens the saved location.

## Development status

Synthetic tests cover document import, TrueSpeech decoding, MP4 and MP3 conversion, playback, cancellation, and queue recovery. The dual-format save flow and folder access were verified on Android 8 and 9 emulators and a physical Android 17 device. The GitHub distribution uses the package ID `io.github.amrzueib.lrecconverter`.

## Build locally

The development build uses Flutter 3.47.9, Android SDK 36, NDK r28c, CMake 3.22.1 and the project's Gradle wrapper. Use an OpenJDK compatible with the Android Gradle plugin. Run the native source build from Linux or WSL, and use an Android emulator or device on API 26 or later.

1. Prepare the verified upstream archives listed in [Third-party notices](THIRD_PARTY_NOTICES.md). Extract LAME 3.100 to `android/vendor/lame-3.100` or set `LAME_SOURCE_DIR`.
2. Set `ANDROID_NDK_HOME` and `FFMPEG_TARBALL`, then run `bash tools/codec/build_ffmpeg_android.sh` to build the needed FFmpeg libraries from source.
3. Run `flutter pub get`, `flutter analyze` and `flutter test`. Run `flutter build apk --debug` to produce a local test APK.

For the GitHub release build, use the [build instructions and source notices](THIRD_PARTY_NOTICES.md#github-release-build). Use generated fixtures when reporting issues or adding tests. Keep personal recordings and their outputs off public issue trackers.

### F-Droid build

The F-Droid variant uses the separate package ID `io.github.amrzueib.lrecconverter.fdroid` and is configured for F-Droid-managed signing. The build recipe produces an unsigned APK. Conversion runs offline, and F-Droid will handle updates if the app is included. [Local build instructions](tools/fdroid/README.md)

## License

Project source and the original project logo are under Apache License 2.0. [License](LICENSE) · [Logo attribution](assets/branding/README.md) · [Third-party notices](THIRD_PARTY_NOTICES.md)

## العربية

يحوّل **محوّل LREC** تسجيلات الشاشة المدعومة إلى فيديو MP4 أو صوت MP3 أو ملفين بالصيغتين. يعمل التحويل على جهازك، ويبقى التسجيل الأصلي كما هو.

**[تحميل تطبيق Android v1.0.2](https://github.com/AMRZueib/LREC-Converter/releases/download/v1.0.2/LREC-Converter-Android-v1.0.2.apk)** · [ملاحظات الإصدار وبصمة SHA-256](https://github.com/AMRZueib/LREC-Converter/releases/latest)

**إذا تعذّر التثبيت**، نزّل ملف `LREC-Converter-Android-v1.0.2.apk` مباشرة من صفحة الإصدار وقارن بصمته مع `LREC-Converter-Android-v1.0.2.apk.sha256`. إذا توقف التنزيل عند 100%، افتح صفحة الإصدار في تبويب كامل بالمتصفح وأعد المحاولة. افتح الملف من التنزيلات بعد اكتماله. إذا رفضه النظام، احتفظ بنص الرسالة وطراز الجهاز وإصدار Android واذكر إن كان التثبيت تحديثًا. تجنّب إرفاق التسجيلات أو الملفات الشخصية بالبلاغ.

يتطلب التطبيق Android 8.0 أو أحدث. افتح ملف APK على جهازك واتّبع تعليمات التثبيت. من الإعدادات، اختر «التحقق من تحديث» أو فعّل التحقق التلقائي عند فتح التطبيق. يتصل فحص التحديث بـGitHub لقراءة بيانات الإصدار فقط.

### التحويل وحفظ النتيجة

1. اختر تسجيلًا أو أكثر، وحدّد صيغة الإخراج والجودة، ثم ابدأ التحويل.
2. افتح إشعار اكتمال التحويل أو اضغط «حفظ النتائج» من السجل لتسمية الملفات وحفظها.
3. تُحفَظ النتائج في `Downloads/LREC` على Android 10 فأحدث. على Android 8 و9 تختار مجلد الحفظ بنفسك. استخدم «فتح المجلد» للانتقال إلى مكان الحفظ.

### بناء المشروع والمساهمة

تستخدم قناة F-Droid معرّف الحزمة المستقل `io.github.amrzueib.lrecconverter.fdroid`، وتنتج وصفتها APK غير موقّع. يتولى F-Droid التوقيع والتحديث عند الإدراج. [خطوات البناء المحلي](tools/fdroid/README.md)

استخدم ملفات اختبار مولَّدة عند الإبلاغ عن خلل، واحتفظ بتسجيلاتك ومخرجاتها على جهازك. كود المشروع والشعار الأصلي مرخّصان بموجب Apache 2.0. [الرخصة](LICENSE) · [توثيق الشعار](assets/branding/README.md) · [إشعارات التبعيات](THIRD_PARTY_NOTICES.md)
