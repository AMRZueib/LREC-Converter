#!/usr/bin/env bash
set -euo pipefail

# Run from a disposable checkout. Prepare downloads before the F-Droid scan.
mode=${1:-all}
case "$mode" in all|prepare|build) ;; *) echo "Usage: $0 [prepare|build]" >&2; exit 2 ;; esac
: "${ANDROID_HOME:?Set the Android SDK path}"
: "${ANDROID_NDK_HOME:?Set the Android NDK 28.2.13676358 path}"
test -f pubspec.yaml
test -x tools/codec/build_ffmpeg_android.sh
[[ "$(git -C "$(dirname "$(readlink -f "$(command -v flutter)")")" rev-parse HEAD)" == c197ca5199e9ee5661e865596c9c07294dfab51c ]]

ffmpeg_hash=8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac
shine_hash=8a36bfe394a5ed427a2f88baae34ebdff8c9bc3df4e1d7558af422ad2a977e8c
ffmpeg_sources="$PWD/android/vendor/ffmpeg-source-8.1.4"

if [[ "$mode" != build ]]; then
  : "${FFMPEG_TARBALL:?Set the path to the verified FFmpeg 8.1.4 archive}"
  : "${SHINE_TARBALL:?Set the path to the verified Shine 4.0.0 archive}"
  test ! -e android/vendor/shine-4.0.0
  test ! -e android/vendor/ffmpeg-8.1.4
  printf '%s  %s\n' "$shine_hash" "$SHINE_TARBALL" "$ffmpeg_hash" "$FFMPEG_TARBALL" |
    sha256sum -c -
  test ! -e "$ffmpeg_sources"
  mkdir -p "$ffmpeg_sources" android/vendor/shine-4.0.0
  tar -xJf "$FFMPEG_TARBALL" -C "$ffmpeg_sources" --strip-components=1
  tar -xzf "$SHINE_TARBALL" -C android/vendor/shine-4.0.0 --strip-components=1

  # The release registrant must exclude the Android instrumentation plugin.
  sed -i 's/\r$//' pubspec.yaml
  sed -i '/^  integration_test:$/,+1d' pubspec.yaml
  sed -i 's|licenses/LAME-LGPL-2.0.txt|licenses/SHINE-LIBRARY-GPL-2.0.txt|' pubspec.yaml lib/app/license_notices.dart
  sed -i "s/lamePackageName = 'LAME'/lamePackageName = 'Shine'/" lib/app/license_notices.dart
  pub_options=()
  if [[ "${LREC_PUB_OFFLINE:-}" == "1" ]]; then
    pub_options+=(--offline)
  fi
  flutter pub get "${pub_options[@]}"
  # Keep Flutter's release registry for engine startup, without test plugins.
  registry=android/app/src/main/java/io/flutter/plugins/GeneratedPluginRegistrant.java
  test -s "$registry"
  if grep -Eq 'integration_test|IntegrationTestPlugin' "$registry"; then
    echo 'Test plugin in Android release registry' >&2
    exit 1
  fi
fi
[[ "$mode" != prepare ]] || exit 0

test -f .dart_tool/package_config.json
test -f android/vendor/shine-4.0.0/COPYING
ABIS='arm64-v8a armeabi-v7a x86_64' API_LEVEL=26 FFMPEG_VERSION=8.1.4 \
  FFMPEG_SOURCE_DIR="$ffmpeg_sources" \
  LREC_FFMPEG_DIR="$PWD/android/vendor/ffmpeg-8.1.4" bash tools/codec/build_ffmpeg_android.sh
export ORG_GRADLE_PROJECT_LREC_MP3_ENCODER=shine
export ORG_GRADLE_PROJECT_lrecUnsignedLocalBundle=true
flutter_args=()
if [[ "${LREC_GITHUB_DISTRIBUTION:-}" == "1" ]]; then
  export ORG_GRADLE_PROJECT_lrecGithubDistribution=true
  export ORG_GRADLE_PROJECT_lrecFdroidDistribution=false
else
  export ORG_GRADLE_PROJECT_lrecGithubDistribution=false
  export ORG_GRADLE_PROJECT_lrecFdroidDistribution=true
  flutter_args+=(--dart-define=LREC_FDROID=true)
fi
flutter build apk --release --no-pub "${flutter_args[@]}"

apk=build/app/outputs/flutter-apk/app-release.apk
test -f "$apk"
entries=$(unzip -Z1 "$apk")
for abi in arm64-v8a armeabi-v7a x86_64; do
  for library in libshine libavcodec libavutil liblrec_mp3_jni liblrec_truespeech_jni; do
    grep -Fxq "lib/$abi/$library.so" <<< "$entries"
  done
done
if grep -Eq '/libmp3lame\.so$|^META-INF/.*\.(RSA|DSA|EC|SF)$' <<< "$entries"; then
  echo 'Unexpected LAME library or APK signature entry' >&2
  exit 1
fi
grep -Fxq 'assets/flutter_assets/licenses/SHINE-LIBRARY-GPL-2.0.txt' <<< "$entries"
grep -Fxq 'assets/flutter_assets/licenses/FFmpeg-LGPL-2.1.txt' <<< "$entries"
build_tools="$ANDROID_HOME/build-tools/36.0.0"
if "$build_tools/apksigner" verify "$apk" >/dev/null 2>&1; then
  echo 'Unexpected APK signature' >&2
  exit 1
fi
"$build_tools/zipalign" -c -P 16 4 "$apk"
if [[ "${LREC_GITHUB_DISTRIBUTION:-}" != "1" ]]; then
  identity=$("$build_tools/aapt" dump badging "$apk")
  grep -Fq "package: name='io.github.amrzueib.lrecconverter.fdroid'" <<< "$identity"
  if grep -Eq 'android.permission.(INTERNET|MANAGE_EXTERNAL_STORAGE|(READ|WRITE)_EXTERNAL_STORAGE)|^application-debuggable' <<< "$identity"; then
    echo 'Unexpected permission or debug flag in the F-Droid release' >&2
    exit 1
  fi
fi
sha256sum "$apk"
