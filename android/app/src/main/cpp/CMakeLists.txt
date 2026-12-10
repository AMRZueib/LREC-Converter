cmake_minimum_required(VERSION 3.22.1)
project(lrec_mp3 LANGUAGES C)

if(ANDROID)
    # Build IDs include debug paths before Gradle strips the libraries.
    get_filename_component(LREC_SOURCE_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
    add_compile_options(
        "-ffile-prefix-map=${LREC_SOURCE_ROOT}=/lrec-source"
        "-fdebug-compilation-dir=/lrec-build"
    )
endif()

set(LREC_MP3_ENCODER "lame" CACHE STRING "MP3 encoder for this local build")
if(LREC_MP3_ENCODER STREQUAL "shine")
    include(shine.cmake)
elseif(LREC_MP3_ENCODER STREQUAL "lame")
# External pinned LAME 3.100 source tree (never downloaded or bundled here).
if(NOT DEFINED LAME_SOURCE_DIR OR LAME_SOURCE_DIR STREQUAL "")
    message(FATAL_ERROR "LAME_SOURCE_DIR must be passed to CMake (path to extracted lame-3.100 sources).")
endif()

get_filename_component(LAME_SOURCE_ABS "${LAME_SOURCE_DIR}" ABSOLUTE)

if(NOT EXISTS "${LAME_SOURCE_ABS}/include/lame.h")
    message(FATAL_ERROR "LAME header not found at ${LAME_SOURCE_ABS}/include/lame.h")
endif()
if(NOT EXISTS "${LAME_SOURCE_ABS}/libmp3lame/lame.c")
    message(FATAL_ERROR "LAME library sources not found at ${LAME_SOURCE_ABS}/libmp3lame/lame.c")
endif()

# Explicit portable upstream libmp3lame encoder C sources only:
# - Excludes mpglib_interface.c and mpglib/ (no embedded decoder)
# - Excludes vector/xmm_quantize_sub.c (portable C across all Android ABIs)
# - Excludes frontend/ (no CLI)
set(LAME_PORTABLE_SOURCES
    "${LAME_SOURCE_ABS}/libmp3lame/VbrTag.c"
    "${LAME_SOURCE_ABS}/libmp3lame/bitstream.c"
    "${LAME_SOURCE_ABS}/libmp3lame/encoder.c"
    "${LAME_SOURCE_ABS}/libmp3lame/fft.c"
    "${LAME_SOURCE_ABS}/libmp3lame/gain_analysis.c"
    "${LAME_SOURCE_ABS}/libmp3lame/id3tag.c"
    "${LAME_SOURCE_ABS}/libmp3lame/lame.c"
    "${LAME_SOURCE_ABS}/libmp3lame/newmdct.c"
    "${LAME_SOURCE_ABS}/libmp3lame/presets.c"
    "${LAME_SOURCE_ABS}/libmp3lame/psymodel.c"
    "${LAME_SOURCE_ABS}/libmp3lame/quantize.c"
    "${LAME_SOURCE_ABS}/libmp3lame/quantize_pvt.c"
    "${LAME_SOURCE_ABS}/libmp3lame/reservoir.c"
    "${LAME_SOURCE_ABS}/libmp3lame/set_get.c"
    "${LAME_SOURCE_ABS}/libmp3lame/tables.c"
    "${LAME_SOURCE_ABS}/libmp3lame/takehiro.c"
    "${LAME_SOURCE_ABS}/libmp3lame/util.c"
    "${LAME_SOURCE_ABS}/libmp3lame/vbrquantize.c"
    "${LAME_SOURCE_ABS}/libmp3lame/version.c"
)

# Independent shared library: libmp3lame.so (LGPL-2.0+ replaceable shared library)
add_library(mp3lame SHARED ${LAME_PORTABLE_SOURCES})

set_target_properties(mp3lame PROPERTIES
    OUTPUT_NAME "mp3lame"
    C_STANDARD 99
    C_STANDARD_REQUIRED ON
    C_VISIBILITY_PRESET default
)

target_include_directories(mp3lame
    PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/lame_config"
        "${LAME_SOURCE_ABS}/libmp3lame"
    PUBLIC
        "${LAME_SOURCE_ABS}/include"
)

target_compile_definitions(mp3lame
    PRIVATE
        HAVE_CONFIG_H=1
)

target_compile_options(mp3lame
    PRIVATE
        -O2
        -Wno-deprecated-declarations
        -Wno-unused-function
)

target_link_libraries(mp3lame PRIVATE m)

# Application JNI bridge linking against independent libmp3lame.so
add_library(lrec_mp3_jni SHARED
    "${CMAKE_CURRENT_SOURCE_DIR}/lrec_mp3_jni.c"
)

set_target_properties(lrec_mp3_jni PROPERTIES
    OUTPUT_NAME "lrec_mp3_jni"
    C_STANDARD 99
    C_STANDARD_REQUIRED ON
)

target_compile_options(lrec_mp3_jni
    PRIVATE
        -O2
        -Wall
        -Wextra
        -Werror
)

target_link_libraries(lrec_mp3_jni PRIVATE mp3lame)
else()
    message(FATAL_ERROR "Unknown LREC_MP3_ENCODER: ${LREC_MP3_ENCODER}")
endif()

# The prebuilt shared libraries come from tools/codec/build_ffmpeg_android.sh.
# They live outside jniLibs so AGP packages each imported library just once.
get_filename_component(FFMPEG_DEFAULT_DIR
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../vendor/ffmpeg-8.1.4" ABSOLUTE)
set(LREC_FFMPEG_DIR "${FFMPEG_DEFAULT_DIR}" CACHE PATH "Local FFmpeg Android build root")
set(FFMPEG_ABI_DIR "${LREC_FFMPEG_DIR}/${ANDROID_ABI}")

foreach(component IN ITEMS avutil avcodec)
    set(library_file "${FFMPEG_ABI_DIR}/lib/lib${component}.so")
    if(NOT EXISTS "${library_file}")
        message(FATAL_ERROR
            "Missing ${library_file}. Prepare FFmpeg with tools/codec/build_ffmpeg_android.sh.")
    endif()
    add_library(ffmpeg_${component} SHARED IMPORTED)
    set_target_properties(ffmpeg_${component} PROPERTIES IMPORTED_LOCATION "${library_file}")
endforeach()

add_library(lrec_truespeech_jni SHARED truespeech_decoder_core.c truespeech_jni.c)
target_compile_features(lrec_truespeech_jni PRIVATE c_std_99)
set_target_properties(lrec_truespeech_jni PROPERTIES C_VISIBILITY_PRESET hidden)
target_include_directories(lrec_truespeech_jni SYSTEM PRIVATE "${FFMPEG_ABI_DIR}/include")
target_compile_options(lrec_truespeech_jni PRIVATE -Wall -Wextra -Werror)
target_link_libraries(lrec_truespeech_jni PRIVATE ffmpeg_avcodec ffmpeg_avutil)
