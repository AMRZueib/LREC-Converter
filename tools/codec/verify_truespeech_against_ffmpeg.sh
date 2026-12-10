#!/usr/bin/env bash
set -euo pipefail

# Compiles the native TrueSpeech decoder core + deterministic synthetic test against
# host FFmpeg libraries (libavcodec, libavutil), then compares sample-for-sample against
# independent desktop `ffmpeg` CLI decoding a generated RIFF/WAVE file (tag 0x0022).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
WORK_OUT="$(mktemp -d "${TMPDIR:-/tmp}/lrec-truespeech-ref.XXXXXX")"
mkdir -p "${WORK_OUT}"

CC="${CC:-cc}"
PKG_CFLAGS="$(pkg-config --cflags libavcodec libavutil)"
PKG_LIBS="$(pkg-config --libs ${PKG_CONFIG_LINK_MODE:-} libavcodec libavutil)"

"${CC}" -std=c99 -Wall -Wextra -Werror \
  -I"${REPO_ROOT}/android/app/src/main/cpp" \
  ${PKG_CFLAGS} \
  "${REPO_ROOT}/android/app/src/main/cpp/truespeech_decoder_core.c" \
  "${REPO_ROOT}/tools/codec/native_truespeech_test.c" \
  -o "${WORK_OUT}/native_truespeech_test" \
  ${PKG_LIBS}

"${WORK_OUT}/native_truespeech_test" "${WORK_OUT}"

ffmpeg -y -v error \
  -i "${WORK_OUT}/synthetic_0x22.wav" \
  -f s16le -acodec pcm_s16le -ac 1 -ar 8000 \
  "${WORK_OUT}/decoded_ffmpeg_cli.pcm"

cmp -s "${WORK_OUT}/decoded_core.pcm" "${WORK_OUT}/decoded_ffmpeg_cli.pcm"
echo "PASS: decoded_core.pcm matches independent ffmpeg CLI output byte-for-byte."

# Optional: also compile the thin JNI wrapper against host JDK + host FFmpeg if JAVA_HOME is set.
if [[ -n "${JAVA_HOME:-}" && -d "${JAVA_HOME}/include" ]]; then
  JNI_OS_DIR="${JAVA_HOME}/include/linux"
  [[ -d "${JAVA_HOME}/include/darwin" ]] && JNI_OS_DIR="${JAVA_HOME}/include/darwin"
  "${CC}" -std=c99 -shared -fPIC -Wall -Wextra -Werror \
    -I"${REPO_ROOT}/android/app/src/main/cpp" \
    -I"${JAVA_HOME}/include" \
    -I"${JNI_OS_DIR}" \
    ${PKG_CFLAGS} \
    "${REPO_ROOT}/android/app/src/main/cpp/truespeech_decoder_core.c" \
    "${REPO_ROOT}/android/app/src/main/cpp/truespeech_jni.c" \
    -o "${WORK_OUT}/liblrec_truespeech_jni.so" \
    ${PKG_LIBS}
  echo "PASS: Built host JNI test shared library at ${WORK_OUT}/liblrec_truespeech_jni.so"
fi
