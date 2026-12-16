![LREC Converter for Android](docs/images/lrec-header.svg)

<p align="center" dir="ltr">
  <strong>Convert LREC recordings to MP4, MP3 or both.</strong><br>
  Conversion runs offline on your device and keeps the original file intact.
</p>

<p align="center" dir="ltr">
  <a href="https://github.com/AMRZueib/LREC-Converter/releases/latest"><img alt="Latest stable release" src="https://img.shields.io/github/v/release/AMRZueib/LREC-Converter?label=Release&amp;color=3949ab"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-13795b?logo=android&amp;logoColor=white">
  <a href="LICENSE"><img alt="Apache 2.0" src="https://img.shields.io/badge/License-Apache%202.0-48576b"></a>
</p>

<p align="center" dir="ltr">
  <strong><a href="https://amrzueib.github.io/LREC-Converter/">Download signed Android APK</a></strong> · <a href="https://amrzueib.github.io/LREC-Converter/?sha256">SHA-256</a><br>
  <a href="https://github.com/AMRZueib/LREC-Converter/releases/latest">Release notes</a> · <a href="https://github.com/AMRZueib/LREC-Converter/issues/new">Report an issue</a> · <a href="#privacy">Privacy</a> · <a href="README.ar.md">العربية</a>
</p>

## 📱 Inside the app

<p align="center" dir="ltr">
  <a href="docs/images/welcome-en.png"><img src="docs/images/welcome-en.png" width="31%" alt="Welcome screen explaining offline conversion"></a>
  <a href="docs/images/home-en.png"><img src="docs/images/home-en.png" width="31%" alt="Home screen with MP4 selected"></a>
  <a href="docs/images/settings-en.png"><img src="docs/images/settings-en.png" width="31%" alt="Language, theme, notifications and update settings"></a>
</p>

Welcome, output selection and settings. Select an image to enlarge it.

## 🎧 Choose your files

| Select | What you get | Best for |
| --- | --- | --- |
| **MP4** | One video with the recorded screen and audio | Following slides or a demo |
| **MP3** | One audio file | Listening without the screen |
| **MP4 + MP3** | A video and a separate audio file per recording | Keeping both versions in one pass |

1. Tap **Select LREC files** and choose one or more recordings. The format applies to the entire selection.
2. Tap **Start conversion**. Follow progress in **Queue** or cancel a pending conversion.
3. Play the result in **History**. To keep a copy outside the app, tap **Save results** or open the completion notification, enter a name and tap **Save**.

On **Android 10 and later**, look in the **LREC** folder under Downloads. On **Android 8 and 9**, choose a folder in the system picker. Tap **Open folder** after saving to find your files.

## 📦 Install and update

The app supports Arabic and English and offers light and dark themes. Open the completed APK in Downloads and follow the Android installer. To check for a newer GitHub release, use **Settings → Check for updates**. The optional launch check contacts GitHub at most once a day.

<details>
<summary>Download stuck or installation refused?</summary>

If the browser still shows 100% without offering **Open**, wait for the download to finish. If it stays pending, retry from the [release page](https://github.com/AMRZueib/LREC-Converter/releases/latest) in a full browser tab. Compare the finished file with the [published SHA-256](https://amrzueib.github.io/LREC-Converter/?sha256).

If Android refuses the file, [report the exact message](https://github.com/AMRZueib/LREC-Converter/issues/new) with your device model, Android version, browser and whether this was a new install or an update. Leave out personal recordings and converted files.

</details>

<a name="privacy"></a>

## 🔒 Privacy

Your recordings are decoded and converted on your device. When you check for updates, the GitHub edition requests the latest release over HTTPS without sending recordings or file names. You can turn off automatic checks in Settings.

## 🗓 Release history

| Version | What changed |
| --- | --- |
| [1.0.2](https://github.com/AMRZueib/LREC-Converter/releases/tag/v1.0.2) | Restored Flutter’s plugin registration at startup. The release build checks that the registry excludes the integration test plugin. |
| [1.0.1](https://github.com/AMRZueib/LREC-Converter/releases/tag/v1.0.1) | Removed a source of differences between native builds made in different directories. |
| [1.0.0](https://github.com/AMRZueib/LREC-Converter/releases/tag/v1.0.0) | First public Android release with offline conversion, in-app playback, export and optional GitHub update checks. |

## 🛠 Build from source

The interface uses Flutter and Riverpod. Kotlin handles document access, the conversion queue and Android media services. The GitHub build uses FFmpeg for TrueSpeech decoding and Shine for MP3 encoding.

- **GitHub** · `io.github.amrzueib.lrecconverter` · [Build instructions and dependency sources](THIRD_PARTY_NOTICES.md#github-release-build) · [Update checks](Release-GitHub-Updates.ar-en.md#english)
- **F-Droid candidate** · `io.github.amrzueib.lrecconverter.fdroid` · [Unsigned build recipe](tools/fdroid/README.md). This variant has separate app data and omits the internet permission. It has not been submitted to F-Droid.

<details>
<summary>Local development and tests</summary>

Use Linux or WSL with Flutter 3.47.9, OpenJDK 21, Android SDK 36, NDK 28.2.13676358 and CMake 3.22.1. For the default debug build, extract LAME 3.100 into `android/vendor/lame-3.100`. Set `ANDROID_NDK_HOME` to the NDK directory and `FFMPEG_TARBALL` to the verified FFmpeg 8.1.4 source archive.

```sh
bash tools/codec/build_ffmpeg_android.sh
flutter pub get
flutter analyze
flutter test
flutter build apk --debug
```

Use synthetic fixtures for tests and bug reports. The signed GitHub release uses a [separate build procedure](THIRD_PARTY_NOTICES.md#github-release-build).

</details>

---

[Apache 2.0 source license](LICENSE) · [App logo](assets/branding/README.md) · [Third-party notices](THIRD_PARTY_NOTICES.md)

<p align="center">
  <a href="https://github.com/AMRZueib"><img src="docs/images/amr.svg" width="96" height="96" alt="Visit AMRZueib on GitHub"></a>
</p>
