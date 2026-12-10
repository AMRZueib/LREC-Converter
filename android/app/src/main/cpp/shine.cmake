if(NOT SHINE_SOURCE_DIR OR NOT EXISTS "${SHINE_SOURCE_DIR}/src/lib/shine.h")
    message(FATAL_ERROR
        "LREC_MP3_ENCODER=shine requires SHINE_SOURCE_DIR pointing to upstream Shine 4.0.0 (missing src/lib/shine.h)")
endif()

if(NOT EXISTS "${SHINE_SOURCE_DIR}/COPYING")
    message(FATAL_ERROR "Upstream Shine COPYING license file not found in ${SHINE_SOURCE_DIR}")
endif()

# Preserve exact upstream COPYING in the build output directory
configure_file("${SHINE_SOURCE_DIR}/COPYING" "${CMAKE_CURRENT_BINARY_DIR}/SHINE_COPYING" COPYONLY)

# Exact official Shine 4.0.0 Makefile.am library sources (no CLI sources)
set(SHINE_LIB_SOURCES
    "${SHINE_SOURCE_DIR}/src/lib/bitstream.c"
    "${SHINE_SOURCE_DIR}/src/lib/huffman.c"
    "${SHINE_SOURCE_DIR}/src/lib/kernels.c"
    "${SHINE_SOURCE_DIR}/src/lib/kernels_arm.c"
    "${SHINE_SOURCE_DIR}/src/lib/kernels_x86.c"
    "${SHINE_SOURCE_DIR}/src/lib/l3bitstream.c"
    "${SHINE_SOURCE_DIR}/src/lib/l3loop.c"
    "${SHINE_SOURCE_DIR}/src/lib/l3mdct.c"
    "${SHINE_SOURCE_DIR}/src/lib/info.c"
    "${SHINE_SOURCE_DIR}/src/lib/l3subband.c"
    "${SHINE_SOURCE_DIR}/src/lib/layer3.c"
    "${SHINE_SOURCE_DIR}/src/lib/resample.c"
    "${SHINE_SOURCE_DIR}/src/lib/reservoir.c"
    "${SHINE_SOURCE_DIR}/src/lib/tables.c"
    "${SHINE_SOURCE_DIR}/src/lib/precomputed_tables.c"
    "${SHINE_SOURCE_DIR}/src/lib/psy.c"
)

add_library(shine SHARED ${SHINE_LIB_SOURCES})
target_include_directories(shine PUBLIC "${SHINE_SOURCE_DIR}/src/lib")
# Upstream CFLAGS include -fsigned-char; kernel/NDK compatibility C configuration
set_target_properties(shine PROPERTIES
    C_STANDARD 99
    C_STANDARD_REQUIRED ON
    C_EXTENSIONS OFF
)
target_compile_options(shine PRIVATE -fsigned-char)
target_link_libraries(shine PRIVATE m)

# Same JNI soname (liblrec_mp3_jni.so) with no LAME compiled in
add_library(lrec_mp3_jni SHARED
    "${CMAKE_CURRENT_SOURCE_DIR}/shine_mp3_jni.c"
)
set_target_properties(lrec_mp3_jni PROPERTIES
    C_STANDARD 99
    C_STANDARD_REQUIRED ON
    C_EXTENSIONS OFF
)
target_compile_options(lrec_mp3_jni PRIVATE -fsigned-char)
target_include_directories(lrec_mp3_jni PRIVATE "${SHINE_SOURCE_DIR}/src/lib")
target_link_libraries(lrec_mp3_jni PRIVATE shine m)
if(ANDROID)
    target_link_libraries(lrec_mp3_jni PRIVATE log)
endif()
