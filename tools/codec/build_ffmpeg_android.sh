#!/usr/bin/env bash
set -euo pipefail

# Repeatable minimal LGPL FFmpeg 8.1 build recipe for Android NDK 28.2 (minSdk 26).
# Builds ONLY libavutil.so and libavcodec.so with AV_CODEC_ID_TRUESPEECH enabled.
#
# Required environment variables:
#   ANDROID_NDK_HOME   Path to Android NDK 28.2 (e.g. .../ndk/28.2.13676358)
# Optional environment variables:
#   FFMPEG_VERSION     Default: 8.1.4
#   FFMPEG_TARBALL     Path to local verified ffmpeg-${FFMPEG_VERSION}.tar.xz
#   FFMPEG_SOURCE_DIR  Pre-extracted source verified by the packaging recipe
#   FFMPEG_SHA256      Optional SHA-256 override, required for a different version
#   API_LEVEL          Default: 26 (matches Android minSdk 26)
#   ABIS               Default: "arm64-v8a armeabi-v7a x86_64"

FFMPEG_VERSION="${FFMPEG_VERSION:-8.1.4}"
API_LEVEL="${API_LEVEL:-26}"
if [[ "${FFMPEG_VERSION}" == "8.1.4" ]]; then
  FFMPEG_SHA256="${FFMPEG_SHA256:-8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac}"
fi
ABIS="${ABIS:-arm64-v8a armeabi-v7a x86_64}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
BUILD_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/lrec-ffmpeg.XXXXXX")"
SRC_DIR="${BUILD_ROOT}/src"
ANDROID_LIBS_OUT="${LREC_FFMPEG_DIR:-${REPO_ROOT}/android/vendor/ffmpeg-${FFMPEG_VERSION}}"
echo "FFmpeg work directory: ${BUILD_ROOT}"

if [[ -z "${ANDROID_NDK_HOME:-}" || ! -d "${ANDROID_NDK_HOME}" ]]; then
  echo "ERROR: Set ANDROID_NDK_HOME to a valid Android NDK 28.2 installation." >&2
  exit 1
fi

if [[ -z "${FFMPEG_SOURCE_DIR:-}" && ( -z "${FFMPEG_TARBALL:-}" || ! -f "${FFMPEG_TARBALL}" ) ]]; then
  cat >&2 <<EOF
ERROR: Provide FFMPEG_TARBALL pointing to the locally downloaded official tarball:
  https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.xz
Verify its official PGP signature (ffmpeg-${FFMPEG_VERSION}.tar.xz.asc) against
FFmpeg's release key (https://ffmpeg.org/ffmpeg-devel.asc) and pass FFMPEG_SHA256.
EOF
  exit 1
fi

if [[ -n "${FFMPEG_SOURCE_DIR:-}" ]]; then
  SRC_DIR="$(cd "${FFMPEG_SOURCE_DIR}" && pwd)"
  test -f "${SRC_DIR}/configure"
  test "$(<"${SRC_DIR}/RELEASE")" = "${FFMPEG_VERSION}"
elif [[ -n "${FFMPEG_SHA256:-}" ]]; then
  echo "${FFMPEG_SHA256}  ${FFMPEG_TARBALL}" | sha256sum -c -
else
  echo "Set FFMPEG_SHA256 for the selected FFmpeg release." >&2
  exit 1
fi

HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
HOST_ARCH="$(uname -m)"
if [[ "${HOST_OS}" == "linux" && "${HOST_ARCH}" == "x86_64" ]]; then
  HOST_TAG="linux-x86_64"
elif [[ "${HOST_OS}" == "darwin" ]]; then
  HOST_TAG="darwin-x86_64"
else
  HOST_TAG="${HOST_OS}-${HOST_ARCH}"
fi

TOOLCHAIN="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}"
if [[ ! -d "${TOOLCHAIN}" ]]; then
  echo "ERROR: NDK LLVM toolchain not found at ${TOOLCHAIN}" >&2
  exit 1
fi

if [[ -z "${FFMPEG_SOURCE_DIR:-}" ]]; then
  mkdir -p "${SRC_DIR}"
  tar -xf "${FFMPEG_TARBALL}" -C "${SRC_DIR}" --strip-components=1
fi

build_abi() {
  local abi="$1"
  local arch cpu target_triple extra_cflags=""

  case "${abi}" in
    arm64-v8a)
      arch="aarch64"
      cpu="armv8-a"
      target_triple="aarch64-linux-android${API_LEVEL}"
      ;;
    armeabi-v7a)
      arch="arm"
      cpu="armv7-a"
      target_triple="armv7a-linux-androideabi${API_LEVEL}"
      extra_cflags="-mfloat-abi=softfp"
      ;;
    x86_64)
      arch="x86_64"
      cpu="x86-64"
      target_triple="x86_64-linux-android${API_LEVEL}"
      ;;
    *)
      echo "ERROR: Unsupported ABI: ${abi}" >&2
      exit 1
      ;;
  esac

  local cc="${TOOLCHAIN}/bin/${target_triple}-clang"
  local cxx="${TOOLCHAIN}/bin/${target_triple}-clang++"
  local ar="${TOOLCHAIN}/bin/llvm-ar"
  local ranlib="${TOOLCHAIN}/bin/llvm-ranlib"
  local strip="${TOOLCHAIN}/bin/llvm-strip"
  local nm="${TOOLCHAIN}/bin/llvm-nm"

  local abi_build="${BUILD_ROOT}/build-${abi}"
  local abi_prefix="${BUILD_ROOT}/prefix-${abi}"
  mkdir -p "${abi_build}" "${abi_prefix}"

  pushd "${abi_build}" >/dev/null

  "${SRC_DIR}/configure" \
    --prefix=/ \
    --target-os=android \
    --arch="${arch}" \
    --cpu="${cpu}" \
    --enable-cross-compile \
    --cc="${cc}" \
    --cxx="${cxx}" \
    --ar="${ar}" \
    --ranlib="${ranlib}" \
    --strip="${strip}" \
    --nm="${nm}" \
    --enable-pic \
    --enable-shared \
    --disable-static \
    --disable-symver \
    --disable-gpl \
    --disable-nonfree \
    --disable-programs \
    --disable-doc \
    --disable-debug \
    --disable-autodetect \
    --disable-x86asm \
    --disable-network \
    --disable-avdevice \
    --disable-avformat \
    --disable-swresample \
    --disable-swscale \
    --disable-avfilter \
    --disable-everything \
    --enable-avutil \
    --enable-avcodec \
    --enable-decoder=truespeech \
    --extra-cflags="-O2 -fPIC ${extra_cflags}" \
    --extra-ldflags="-Wl,-z,max-page-size=16384"

  make -j"${JOBS:-6}"
  make install DESTDIR="${abi_prefix}"
  popd >/dev/null

  local output="${ANDROID_LIBS_OUT}/${abi}"
  mkdir -p "${output}/lib" "${output}/include"
  for library in avcodec avutil; do
    local shared_lib="${output}/lib/lib${library}.so"
    cp -f "${abi_prefix}/lib/lib${library}.so" "${shared_lib}"
    "${strip}" --strip-unneeded "${shared_lib}"
    cp -R "${abi_prefix}/include/lib${library}" "${output}/include/"
  done

  echo "Built LGPL FFmpeg ${FFMPEG_VERSION} (TrueSpeech only) for ${abi}"
}

for abi in ${ABIS}; do
  build_abi "${abi}"
done

echo "Shared libraries and matching headers prepared in ${ANDROID_LIBS_OUT}."
