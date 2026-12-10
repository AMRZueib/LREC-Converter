# F-Droid build / بناء F-Droid

Use a disposable checkout with Flutter 3.47.9 (`c197ca5199e9ee5661e865596c9c07294dfab51c`), OpenJDK 21, Android SDK 36, NDK `28.2.13676358`, and CMake 3.22.1. Set `ANDROID_HOME` and `ANDROID_NDK_HOME`, and point `FFMPEG_TARBALL` and `SHINE_TARBALL` to the upstream source archives. The script verifies their SHA-256 hashes. [Source archive and license details](../../THIRD_PARTY_NOTICES.md)

```sh
bash tools/fdroid/build-candidate.sh prepare
# Run the F-Droid source scan here when building with fdroidserver.
bash tools/fdroid/build-candidate.sh build
```

The unsigned APK is written to `build/app/outputs/flutter-apk/app-release.apk` with package ID `io.github.amrzueib.lrecconverter.fdroid`. It installs independently of the GitHub variant once signed. F-Droid will manage its signing key and updates upon inclusion. Store text is maintained in Fastlane in Arabic and English. [Signing model](https://f-droid.org/docs/Security_Model/) · [Store metadata](../../fastlane/metadata/android)

نفّذ أوامر البناء في نسخة عمل منفصلة. تتحقق خطوة الإعداد من بصمتي أرشيفَي FFmpeg وShine، ثم تفكّهما قبل فحص المصدر. ينتج البناء APK غير موقّع بمعرّف `io.github.amrzueib.lrecconverter.fdroid`. يتولى F-Droid توقيعه وتحديثه عند الإدراج، وتبقى بيانات تخزينه مستقلة عن نسخة GitHub. [إشعارات التبعيات](../../THIRD_PARTY_NOTICES.md) · [نموذج توقيع F-Droid](https://f-droid.org/docs/Security_Model/)
