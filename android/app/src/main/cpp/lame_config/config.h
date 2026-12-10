/*
 * Minimal portable Android configuration header for LAME 3.100 (libmp3lame).
 *
 * Intentionally excludes:
 * - HAVE_MPGLIB / DECODE_ON_THE_FLY (no embedded MP3 decoder)
 * - HAVE_XMMINTRIN_H / HAVE_NASM (portable C only across arm64-v8a, armeabi-v7a, x86, x86_64)
 * - CLI frontend macros (no frontend/ sources compiled)
 */
#ifndef LREC_LAME_ANDROID_CONFIG_H
#define LREC_LAME_ANDROID_CONFIG_H

#define PACKAGE "lame"
#define VERSION "3.100"

#define STDC_HEADERS 1
#define HAVE_ALLOCA 1
#define HAVE_ALLOCA_H 1
#define HAVE_ERRNO_H 1
#define HAVE_FCNTL_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_LIMITS_H 1
#define HAVE_MATH_H 1
#define HAVE_MEMCPY 1
#define HAVE_MEMORY_H 1
#define HAVE_STDINT_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRCHR 1
#define HAVE_STRING_H 1
#define HAVE_STRINGS_H 1
#define HAVE_STRTOL 1
#define HAVE_SYS_TIME_H 1
#define HAVE_UNISTD_H 1
#define TIME_WITH_SYS_TIME 1

#define HAVE_INT8_T 1
#define HAVE_UINT8_T 1
#define HAVE_INT16_T 1
#define HAVE_UINT16_T 1
#define HAVE_INT32_T 1
#define HAVE_UINT32_T 1
#define HAVE_INT64_T 1
#define HAVE_UINT64_T 1

#define SIZEOF_SHORT 2
#define SIZEOF_INT 4
#define SIZEOF_LONG_LONG 8
#define SIZEOF_FLOAT 4
#define SIZEOF_DOUBLE 8

#if defined(__LP64__) || defined(_LP64)
# define SIZEOF_LONG 8
# define SIZEOF_UNSIGNED_LONG 8
#else
# define SIZEOF_LONG 4
# define SIZEOF_UNSIGNED_LONG 4
#endif

typedef float ieee754_float32_t;
typedef double ieee754_float64_t;

#endif /* LREC_LAME_ANDROID_CONFIG_H */
