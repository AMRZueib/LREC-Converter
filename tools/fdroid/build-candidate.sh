#!/usr/bin/env bash
set -euo pipefail

# Run from a disposable checkout of the reviewed public source.
: "${ANDROID_HOME:?Set the Android SDK path}"
: "${ANDROID_NDK_HOME:?Set the Android NDK 28.2.13676358 path}"
: "${FFMPEG_TARBALL:?Set the path to the verified FFmpeg 8.1.4 archive}"
: "${SHINE_TARBALL:?Set the path to the verified Shine 4.0.0 archive}"
export FFMPEG_TARBALL

test -f pubspec.yaml
test -x tools/codec/build_ffmpeg_android.sh
test ! -e android/vendor/shine-4.0.0
test ! -e android/vendor/ffmpeg-8.1.4
[[ "$(git -C "$(dirname "$(readlink -f "$(command -v flutter)")")" rev-parse HEAD)" == c197ca5199e9ee5661e865596c9c07294dfab51c ]]
printf '%s  %s\n' \
  8a36bfe394a5ed427a2f88baae34ebdff8c9bc3df4e1d7558af422ad2a977e8c "$SHINE_TARBALL" \
  8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac "$FFMPEG_TARBALL" |
  sha256sum -c -

mkdir -p android/vendor/shine-4.0.0
tar -xzf "$SHINE_TARBALL" -C android/vendor/shine-4.0.0 --strip-components=1
ABIS='arm64-v8a armeabi-v7a x86_64' API_LEVEL=26 FFMPEG_VERSION=8.1.4 \
  FFMPEG_SHA256=8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac \
  LREC_FFMPEG_DIR="$PWD/android/vendor/ffmpeg-8.1.4" bash tools/codec/build_ffmpeg_android.sh

# The review checkout retains its original manifest. This disposable build excludes
# the Android instrumentation plugin from the release plugin registrant.
sed -i 's/\r$//' pubspec.yaml
sed -i '/^  integration_test:$/,+1d' pubspec.yaml
# Carry the notices for the libraries actually in this variant.
sed -i 's|licenses/LAME-LGPL-2.0.txt|licenses/SHINE-LIBRARY-GPL-2.0.txt|' pubspec.yaml lib/app/license_notices.dart
sed -i "s/lamePackageName = 'LAME'/lamePackageName = 'Shine'/" lib/app/license_notices.dart
pub_options=()
if [[ "${LREC_PUB_OFFLINE:-}" == "1" ]]; then
  pub_options+=(--offline)
fi
flutter pub get "${pub_options[@]}"
rm -f android/app/src/main/java/io/flutter/plugins/GeneratedPluginRegistrant.java
export ORG_GRADLE_PROJECT_LREC_MP3_ENCODER=shine
export ORG_GRADLE_PROJECT_lrecUnsignedLocalBundle=true
if [[ "${LREC_GITHUB_DISTRIBUTION:-}" == "1" ]]; then
  export ORG_GRADLE_PROJECT_lrecGithubDistribution=true
fi
flutter build apk --release --no-pub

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
build_tools="$ANDROID_HOME/build-tools/36.0.0"
if "$build_tools/apksigner" verify "$apk" >/dev/null 2>&1; then
  echo 'Unexpected APK signature' >&2
  exit 1
fi
"$build_tools/zipalign" -c -P 16 4 "$apk"
sha256sum "$apk"
