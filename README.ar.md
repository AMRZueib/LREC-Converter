![محوّل LREC لنظام Android](docs/images/lrec-header.svg)

<p align="center" dir="rtl">
  <strong>حوّل تسجيلات LREC إلى فيديو MP4 أو صوت MP3 أو كليهما.</strong><br>
  يعمل التحويل على جهازك دون اتصال بالإنترنت، ويبقى الملف الأصلي كما هو.
</p>

<p align="center" dir="ltr">
  <a href="https://github.com/AMRZueib/LREC-Converter/releases/latest"><img alt="أحدث إصدار مستقر" src="https://img.shields.io/github/v/release/AMRZueib/LREC-Converter?label=Release&amp;color=3949ab"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-13795b?logo=android&amp;logoColor=white">
  <a href="LICENSE"><img alt="Apache 2.0" src="https://img.shields.io/badge/License-Apache%202.0-48576b"></a>
</p>

<p align="center" dir="rtl">
  <strong><a href="https://amrzueib.github.io/LREC-Converter/">تحميل تطبيق أندرويد الموقّع (APK)</a></strong> · <a href="https://amrzueib.github.io/LREC-Converter/?sha256">SHA-256</a><br>
  <a href="https://github.com/AMRZueib/LREC-Converter/releases/latest">ملاحظات الإصدار</a> · <a href="https://github.com/AMRZueib/LREC-Converter/issues/new">إبلاغ عن مشكلة</a> · <a href="#privacy">الخصوصية</a> · <a href="README.md">English</a>
</p>

<div dir="rtl">

## 📱 جولة في التطبيق

<p align="center" dir="rtl">
  <a href="docs/images/welcome-ar.png"><img src="docs/images/welcome-ar.png" width="31%" alt="شاشة الترحيب وشرح التحويل دون اتصال"></a>
  <a href="docs/images/home-ar.png"><img src="docs/images/home-ar.png" width="31%" alt="الرئيسية بعد تحديد صيغة الفيديو"></a>
  <a href="docs/images/settings-ar.png"><img src="docs/images/settings-ar.png" width="31%" alt="إعدادات اللغة والمظهر والإشعارات والتحديث"></a>
</p>

الترحيب، اختيار الصيغة، والإعدادات. اضغط على أي صورة لتكبيرها.

## 🎧 أيّ صيغة تناسبك؟

| اختيارك | ما تحصل عليه لكل تسجيل | متى تختاره؟ |
| --- | --- | --- |
| **MP4** | فيديو يجمع صورة الشاشة والصوت | لمتابعة الشرائح أو الشرح المرئي |
| **MP3** | ملف صوتي مستقل | للاستماع دون مشاهدة الشاشة |
| **MP4 + MP3** | ملف فيديو وملف صوتي منفصلان | للاحتفاظ بالنسختين في عملية واحدة |

1. اضغط **اختيار ملفات LREC** وحدّد تسجيلًا واحدًا أو أكثر. تنطبق الصيغة المختارة على جميع التسجيلات المحددة.
2. اضغط **بدء التحويل**. يمكنك متابعة التقدّم في **قائمة الانتظار** وإلغاء أي عملية لم تكتمل.
3. شغّل النتيجة من **السجل**. لحفظ نسخة خارج التطبيق، اضغط **حفظ النتائج** أو افتح إشعار الاكتمال، ثم أدخل اسم الملف واضغط **حفظ**.

على **Android 10 فأحدث**، تجد النتائج في مجلد **LREC** داخل التنزيلات. على **Android 8 و9**، اختر المجلد من منتقي الملفات. اضغط **فتح المجلد** بعد الحفظ للوصول إلى ملفاتك.

## 📦 التثبيت والتحديث

يدعم التطبيق العربية والإنجليزية والمظهرين الفاتح والداكن. افتح ملف APK من التنزيلات بعد اكتماله واتّبع تعليمات Android. للتحقق من صدور نسخة جديدة، افتح **الإعدادات** واضغط **التحقق من تحديث**. إذا فعّلت التحقق التلقائي، يتصل التطبيق بموقع GitHub عند الفتح مرة واحدة يوميًا على الأكثر.

<details>
<summary>ماذا أفعل إذا توقّف التنزيل أو رفض النظام التثبيت؟</summary>

إذا عرض المتصفح نسبة 100% ولم يظهر خيار الفتح، انتظر حتى يكتمل حفظ الملف. إذا ظلّ التنزيل معلّقًا، افتح [صفحة الإصدار](https://github.com/AMRZueib/LREC-Converter/releases/latest) في تبويب كامل بالمتصفّح وأعد المحاولة. يمكنك مقارنة بصمة الملف المكتمل مع [البصمة المنشورة](https://amrzueib.github.io/LREC-Converter/?sha256).

إذا رفض Android التثبيت، أرسل [بلاغًا بالمشكلة](https://github.com/AMRZueib/LREC-Converter/issues/new) يتضمن نص الرسالة وطراز الجهاز وإصدار Android والمتصفّح، واذكر إن كان هذا أول تثبيت أو تحديثًا لنسخة سابقة. تجنّب إرفاق تسجيلاتك أو الملفات الناتجة عنها.

</details>

<a name="privacy"></a>

## 🔒 الخصوصية

تُفكّ تسجيلاتك وتُحوّل على الجهاز. عند فحص التحديثات، تتصل نسخة GitHub بخدمة GitHub عبر HTTPS لمعرفة أحدث إصدار، دون إرسال تسجيلاتك أو أسماء ملفاتك. يمكنك إيقاف الفحص التلقائي من الإعدادات.

## 🗓 سجل الإصدارات

| الإصدار | أبرز التغييرات |
| --- | --- |
| [1.0.2](https://github.com/AMRZueib/LREC-Converter/releases/tag/v1.0.2) | أُصلح خطأ تسجيل إضافات Flutter عند تشغيل التطبيق. تتحقق عملية البناء الآن من استبعاد إضافة اختبارات التكامل. |
| [1.0.1](https://github.com/AMRZueib/LREC-Converter/releases/tag/v1.0.1) | عولج اختلاف في ملفات المكتبات الأصلية كان ينتج عن بناء المشروع في مجلدات مختلفة. |
| [1.0.0](https://github.com/AMRZueib/LREC-Converter/releases/tag/v1.0.0) | أول إصدار عام لأجهزة Android، مع التحويل دون اتصال وتشغيل النتائج وحفظها والتحقق الاختياري من التحديثات. |

## 🛠 البناء من المصدر

تستخدم الواجهة Flutter وRiverpod. يدير كود Kotlin الوصول إلى الملفات وقائمة الانتظار وخدمات الوسائط في Android. تستخدم نسخة GitHub مكتبة FFmpeg لفك صوت TrueSpeech ومكتبة Shine لترميز MP3.

- **نسخة GitHub** · `io.github.amrzueib.lrecconverter` · [تعليمات البناء ومصادر المكتبات](THIRD_PARTY_NOTICES.md#github-release-build) · [آلية التحديث](Release-GitHub-Updates.ar-en.md#العربية)
- **النسخة المرشّحة لـ F-Droid** · `io.github.amrzueib.lrecconverter.fdroid` · [خطوات بناء حزمة غير موقّعة](tools/fdroid/README.md). لهذه النسخة بيانات مستقلة وتعمل دون إذن الإنترنت. لم يُقدَّم طلب إدراجها بعد.

<details>
<summary>إعداد بيئة التطوير وإجراء الاختبارات</summary>

استخدم Linux أو WSL مع Flutter 3.47.9 وOpenJDK 21 وAndroid SDK 36 وNDK 28.2.13676358 وCMake 3.22.1. لبناء نسخة التطوير الافتراضية، فكّ ضغط LAME 3.100 في `android/vendor/lame-3.100`. اضبط `ANDROID_NDK_HOME` على مسار NDK و`FFMPEG_TARBALL` على مسار أرشيف مصدر FFmpeg 8.1.4 بعد التحقق من بصمته.

<div dir="ltr">

```sh
bash tools/codec/build_ffmpeg_android.sh
flutter pub get
flutter analyze
flutter test
flutter build apk --debug
```

</div>

استخدم عينات اصطناعية في الاختبارات وبلاغات الأعطال. لنسخة GitHub الموقّعة [خطوات بناء مستقلة](THIRD_PARTY_NOTICES.md#github-release-build).

</details>

---

## رسالة من صاحب المشروع

> استعمل البرنامج فيما يرضي الله.

[ترخيص الكود Apache 2.0](LICENSE) · [شعار التطبيق](assets/branding/README.md) · [تراخيص المكتبات](THIRD_PARTY_NOTICES.md)

</div>

<p align="center">
  <a href="https://github.com/AMRZueib"><img src="docs/images/amr.svg" width="96" height="96" alt="زيارة حساب AMRZueib على GitHub"></a>
</p>
