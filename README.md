# LREC Converter · محوّل LREC

LREC Converter converts supported LREC screen recordings on Android to MP4 video, MP3 audio, or both. It uses Flutter for the interface and Android's native media APIs for video encoding and playback.

يعمل محوّل LREC على Android ويحوّل التسجيلات المدعومة على الجهاز إلى MP4 أو MP3 أو الصيغتين معًا.

## Saving results

Open the completion notification or use **Save results** in History to name and save the converted files. Android 10 and newer saves to `Downloads/LREC`. Android 8 and 9 ask you to choose a folder. The **Open folder** action opens the saved location.

## Development status

Synthetic tests cover document import, TrueSpeech decoding, MP4 and MP3 conversion, playback, cancellation, and queue recovery. The dual-format save flow and folder access were verified on Android 8 and 9 emulators and a physical Android 17 device. The Android package identifier is provisional.

## Build locally

The development build uses Flutter 3.47.9, Android SDK 36, NDK r28c, CMake 3.22.1 and the project's Gradle wrapper. Use an OpenJDK compatible with the Android Gradle plugin. Run the native source build from Linux or WSL, and use an Android emulator or device on API 26 or later.

1. Prepare the verified upstream archives listed in [Third-party notices](THIRD_PARTY_NOTICES.md). Extract LAME 3.100 to `android/vendor/lame-3.100` or set `LAME_SOURCE_DIR`.
2. Set `ANDROID_NDK_HOME` and `FFMPEG_TARBALL`, then run `bash tools/codec/build_ffmpeg_android.sh` to build the needed FFmpeg libraries from source.
3. Run `flutter pub get`, `flutter analyze` and `flutter test`. Run `flutter build apk --debug` to produce a local test APK.

Use generated fixtures when reporting issues or adding tests. Keep personal recordings and their outputs off public issue trackers.

## License

Project source is under [Apache License 2.0](LICENSE). See [Third-party notices](THIRD_PARTY_NOTICES.md) for the separately licensed dependencies and release checks.
