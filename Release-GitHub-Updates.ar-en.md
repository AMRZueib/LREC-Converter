# تحديثات GitHub / GitHub updates

## العربية

الكود موجود في [المستودع العام](https://github.com/AMRZueib/LREC-Converter). رابط «إصدارات GitHub» داخل التطبيق يفتح [صفحة الإصدارات](https://github.com/AMRZueib/LREC-Converter/releases) في المتصفح، ومنها يمكن تنزيل ملف APK المرقّم.

يستخدم إصدار GitHub معرّف التطبيق `io.github.amrzueib.lrecconverter`. لكل إصدار مستقر وسم يطابق رقمه، وملف `LREC-Converter-Android.apk` موقّع مع بصمته. يتوفر «التحقق من تحديث» داخل الإعدادات. يمكن للمستخدم تفعيل الفحص التلقائي عند فتح التطبيق، مرة كل 24 ساعة على الأكثر. يعرض التطبيق تنبيهًا عند توفر إصدار مستقر برقم أعلى من النسخة المثبتة ووجود ملف التثبيت المتوقع.

بدءًا من 1.0.2، انشر الملف الموقّع أيضًا باسم `LREC-Converter-Android-vX.Y.Z.apk` مع ملف `.sha256` مطابق. يستخدم قسم About والدليلان [رابطًا ثابتًا للتنزيل](https://amrzueib.github.io/LREC-Converter/) و[رابطًا للبصمة](https://amrzueib.github.io/LREC-Converter/?sha256). عند فتح الرابط تقرأ صفحة `gh-pages` أحدث إصدار مستقر من GitHub وتختار المرفق المرقّم المطابق للوسم. إذا تعذّر ذلك، يستطيع الزائر فتح صفحة الإصدار يدويًا. حدّث سجل التغييرات لكل إصدار. احتفظ بالاسم الثابت لفحص التحديث في النسخ السابقة وتأكد من تطابق بصمتي الملفين.

يظل التحويل خارج الاتصال. يذهب الفحص إلى GitHub عبر HTTPS دون إرسال تسجيلات أو أسماء ملفات أو معرفات مستخدم. يتعامل مع غياب الإصدار وانقطاع الإنترنت وحدود الطلبات من دون تعطيل بدء التطبيق. يفتح زر التحديث صفحة الإصدار ليقرر المستخدم تنزيل APK وتثبيته. تتولى قناة F-Droid التنبيه والتحديث من خلال عميل F-Droid.

يُختبر الفحص بردود اصطناعية تغطي إصدارًا أحدث، وإصدارًا قديمًا أو مساويًا، وإصدارًا تجريبيًا، وإصدارًا بلا APK، وانقطاع الشبكة. يتطلب نجاح التحديث فوق النسخة المثبتة أن يطابق التطبيق الجديد معرّفها وتوقيعها وأن يرتفع رقم البناء.

[واجهة GitHub للإصدارات](https://docs.github.com/en/rest/releases/releases#get-the-latest-release) · [تحديثات وتوقيع F-Droid](https://f-droid.org/en/docs/FAQ_-_App_Developers/)

## English

The source is in the [public repository](https://github.com/AMRZueib/LREC-Converter). The app’s GitHub Releases link opens the [Releases page](https://github.com/AMRZueib/LREC-Converter/releases) in the browser, where users can download the versioned APK.

The GitHub distribution uses the app ID `io.github.amrzueib.lrecconverter`. Each stable release has a matching version tag, a signed `LREC-Converter-Android.apk` asset and its checksum. Settings offers a manual check and an opt-in launch check limited to once every 24 hours. The app shows an update only when the latest stable release is newer than the installed version and includes the expected installer asset.

Starting with 1.0.2, also publish the signed APK as `LREC-Converter-Android-vX.Y.Z.apk` with a matching `.sha256` file. About and both guides use permanent [APK](https://amrzueib.github.io/LREC-Converter/) and [checksum](https://amrzueib.github.io/LREC-Converter/?sha256) links. The [download page](https://github.com/AMRZueib/LREC-Converter/tree/gh-pages) resolves the latest stable GitHub release in the browser and selects the uploaded asset matching its tag. If JavaScript or the API is unavailable, follow the latest release link on the page. Keep the release history up to date separately. Keep the stable filename for existing update clients and verify that both APK hashes match.

Conversion remains offline. The update check uses HTTPS to GitHub and sends no recordings, filenames, or user identifiers. A missing release, offline device, or rate limit must leave startup and conversion usable. The update action opens the release page for the user to choose when to download and install. The F-Droid client handles updates for the F-Droid distribution.

Test the checker with synthetic responses for newer, equal, older, and prerelease versions, missing installers, and network failures. An in-place upgrade requires the same app ID and signing identity and a higher Android version code.

[GitHub Releases API](https://docs.github.com/en/rest/releases/releases#get-the-latest-release) · [F-Droid updates and signing](https://f-droid.org/en/docs/FAQ_-_App_Developers/)
