# Third-party notices for Android

## GitHub release build

The GitHub APK includes Shine 4.0.0 and FFmpeg 8.1.4 as shared libraries. The APK's **Settings → Licenses** screen includes their license notices. The project permits modification of these libraries and reverse engineering to debug those modifications as provided by their licenses.

The immutable GitHub release tag identifies the application source. The same release includes the two exact upstream source archives used by the build. Their SHA-256 values are listed below and verified by the build script.

Use a disposable checkout of the release tag with Flutter 3.47.9, OpenJDK, Android SDK 36, NDK 28.2.13676358 and CMake 3.22.1. Copy the two source archives to a local directory and set `SHINE_TARBALL` and `FFMPEG_TARBALL` to their absolute paths. Set `ANDROID_HOME` and `ANDROID_NDK_HOME`, then run:

```bash
LREC_GITHUB_DISTRIBUTION=1 bash tools/fdroid/build-candidate.sh
```

The script produces an unsigned APK in `build/app/outputs/flutter-apk/`. To rebuild with a modified library, extract the matching source into the clean checkout using the procedure in the script, apply your changes and run the same native configuration and Flutter build. Use Android's `apksigner` with your own key to install your build on a separate device or test profile. Android verifies that in-place updates carry the installed app's signing certificate.

The project's own code uses Apache License 2.0. Third-party components retain their own terms. The Flutter license screen is accessible offline from Settings. The default local build includes Flutter's generated `NOTICES.Z` and the upstream LAME `COPYING` text. [Project license](./LICENSE)

| Component | Source and notice |
|---|---|
| Flutter SDK | BSD 3-Clause for the framework. The Flutter engine and its bundled components retain their individual notices. [Framework license at the build revision](https://github.com/flutter/flutter/blob/c197ca5199e9ee5661e865596c9c07294dfab51c/LICENSE) |
| Riverpod and flutter_riverpod | MIT. The exact installed versions and dependency identifiers are in the component inventory and `pubspec.lock`. [flutter_riverpod license](https://pub.dev/packages/flutter_riverpod/license) |
| Android and Kotlin dependencies | See the resolved Gradle graph in the component inventory. Each artifact carries its own terms. Android supplies `MediaCodec` and `MediaMuxer` for the H.264/AAC path. |
| FFmpeg 8.1.4 | The LREC import build uses `libavcodec.so` and `libavutil.so` to decode TrueSpeech. The Android build enables the TrueSpeech decoder and disables GPL, nonfree, autodetected external libraries, command-line programs and networking. The upstream LGPL 2.1 text is included in the app. [FFmpeg releases](https://ffmpeg.org/download.html) · [FFmpeg licensing](https://ffmpeg.org/legal.html) · [Bundled text](./licenses/FFmpeg-LGPL-2.1.txt) |
| LAME 3.100 | The bundled library is `libmp3lame.so`, built from selected upstream library sources. `liblrec_mp3_jni.so` links against it. The original GNU Library General Public License version 2 text is preserved verbatim. Preserve the file-level copyright and license notices in the corresponding source. [Bundled LAME copying text](./licenses/LAME-LGPL-2.0.txt) · [Upstream source archive](https://sourceforge.net/projects/lame/files/lame/3.100/lame-3.100.tar.gz/download) |

## Corresponding LAME source for this build

- The upstream `lame-3.100.tar.gz` used locally has SHA-256 `ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e`. The build expects the extracted source at `android/vendor/lame-3.100` or at the explicit Gradle property `LAME_SOURCE_DIR`.
- The selected upstream C source files were used unchanged. The local configuration, selected source list and JNI build are under [android/app/src/main/cpp](./android/app/src/main/cpp). The CLI and `mpglib` are outside this build. The packaged text has SHA-256 `bfe4a52dc4645385f356a8e83cc54216a293e3b6f1cb4f79f5fc0277abf937fd`, matching the local copy.
- To point the local bundle build at a separate source directory, use `flutter build appbundle --release '-PlrecUnsignedLocalBundle=true' '-PLAME_SOURCE_DIR=C:/path/to/lame-3.100'`. An independent rebuild and install using a modified library, and the corresponding source and relinking materials suitable for distribution, remain release requirements.
- The compiled upstream `libmp3lame/fft.c` carries historical rights, patent and GPL caveats. A LAME maintainer reported in November 2026 that a substantial portion of the original code remained and that he was seeking clarification from its author. Distribution of builds containing this file stays open pending a documented resolution or a separately reviewed replacement. Distribution obligations for the signed package still require review. [LAME maintainer's message](https://sourceforge.net/p/lame/mailman/message/59436779/) · [GNU LGPL 2.1 reference](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html)

## Corresponding Shine source

Shine builds link to `libshine.so` from Shine 4.0.0. The archive SHA-256 is `8a36bfe394a5ed427a2f88baae34ebdff8c9bc3df4e1d7558af422ad2a977e8c`. The upstream `COPYING` text is the GNU Library General Public License version 2. Preserve copyright and license notices in each upstream source file. [Upstream Shine release](https://github.com/toots/shine/releases/tag/4.0.0) · [Upstream COPYING text](./licenses/SHINE-LIBRARY-GPL-2.0.txt) · [Evaluation report](./Release-MP3-Encoder-Evaluation.ar.md)

## Corresponding FFmpeg source

- The build uses the unmodified upstream `ffmpeg-8.1.4.tar.xz` with SHA-256 `8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac`. FFmpeg provides signatures alongside the archive. [Official archive](https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz) · [Official signature](https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz.asc)
- The build configuration is in [build_ffmpeg_android.sh](./tools/codec/build_ffmpeg_android.sh). The app links to separate FFmpeg shared libraries through its own C/JNI sources. A distribution requires a matching source delivery and a verified replacement and rebuild procedure for the release. The previous Batch 08 SBOM corresponds to its original AAB hash and predates the FFmpeg import change.
