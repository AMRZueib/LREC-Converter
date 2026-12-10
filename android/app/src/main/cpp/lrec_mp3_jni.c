#include <errno.h>
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "lame.h"

#define LREC_CTX_MAGIC 0x4C524543u /* 'LREC' */
#define LREC_PCM_CHUNK_SAMPLES 8192
/* Worst-case LAME output buffer size: 1.25 * num_samples + 7200 = 17440; round up safely. */
#define LREC_MP3_BUF_BYTES 20480

typedef struct LrecMp3Context {
    uint32_t magic;
    lame_global_flags *gfp;
    FILE *fp;
    int16_t *pcm_buf;
    unsigned char *mp3_buf;
    size_t mp3_buf_cap;
    int64_t total_input_samples;
    int64_t total_bytes_written;
    int finished;
} LrecMp3Context;

static void throw_java_exception(JNIEnv *env, const char *class_name, const char *message) {
    jclass ex_cls = (*env)->FindClass(env, class_name);
    if (ex_cls == NULL) {
        (*env)->ExceptionClear(env);
        ex_cls = (*env)->FindClass(env, "java/lang/RuntimeException");
    }
    if (ex_cls != NULL) {
        (*env)->ThrowNew(env, ex_cls, message != NULL ? message : "Native MP3 error");
    }
}

static LrecMp3Context *unwrap_context(JNIEnv *env, jlong handle) {
    if (handle == 0) {
        throw_java_exception(env, "java/lang/IllegalStateException", "Native MP3 handle is null");
        return NULL;
    }
    LrecMp3Context *ctx = (LrecMp3Context *)(intptr_t)handle;
    if (ctx->magic != LREC_CTX_MAGIC) {
        throw_java_exception(env, "java/lang/IllegalStateException", "Native MP3 handle is invalid or closed");
        return NULL;
    }
    return ctx;
}

static void destroy_context(LrecMp3Context *ctx) {
    if (ctx == NULL) {
        return;
    }
    if (ctx->fp != NULL) {
        fclose(ctx->fp);
        ctx->fp = NULL;
    }
    if (ctx->gfp != NULL) {
        lame_close(ctx->gfp);
        ctx->gfp = NULL;
    }
    free(ctx->pcm_buf);
    ctx->pcm_buf = NULL;
    free(ctx->mp3_buf);
    ctx->mp3_buf = NULL;
    ctx->magic = 0;
    free(ctx);
}

JNIEXPORT jlong JNICALL
Java_com_example_lrecconverter_engine_encoding_LameMp3Jni_nativeCreate(
    JNIEnv *env,
    jclass clazz,
    jstring j_temp_path,
    jint input_sample_rate_hz,
    jint bitrate_kbps,
    jint output_sample_rate_hz
) {
    (void)clazz;

    if (j_temp_path == NULL) {
        throw_java_exception(env, "java/lang/IllegalArgumentException", "Output path cannot be null");
        return 0;
    }
    if (input_sample_rate_hz <= 0) {
        throw_java_exception(env, "java/lang/IllegalArgumentException", "Input sample rate must be positive");
        return 0;
    }
    if (bitrate_kbps != 32 && bitrate_kbps != 64 && bitrate_kbps != 128) {
        throw_java_exception(env, "java/lang/IllegalArgumentException", "Supported bitrates are 32, 64, and 128 kbit/s");
        return 0;
    }
    if (output_sample_rate_hz < 0) {
        throw_java_exception(env, "java/lang/IllegalArgumentException", "Output sample rate cannot be negative");
        return 0;
    }

    const char *temp_path = (*env)->GetStringUTFChars(env, j_temp_path, NULL);
    if (temp_path == NULL) {
        return 0;
    }
    if (temp_path[0] == '\0') {
        (*env)->ReleaseStringUTFChars(env, j_temp_path, temp_path);
        throw_java_exception(env, "java/lang/IllegalArgumentException", "Output path cannot be empty");
        return 0;
    }

    LrecMp3Context *ctx = (LrecMp3Context *)calloc(1, sizeof(LrecMp3Context));
    if (ctx == NULL) {
        (*env)->ReleaseStringUTFChars(env, j_temp_path, temp_path);
        throw_java_exception(env, "java/lang/OutOfMemoryError", "Failed to allocate native MP3 context");
        return 0;
    }
    ctx->magic = LREC_CTX_MAGIC;
    ctx->mp3_buf_cap = LREC_MP3_BUF_BYTES;
    ctx->pcm_buf = (int16_t *)malloc((size_t)LREC_PCM_CHUNK_SAMPLES * sizeof(int16_t));
    ctx->mp3_buf = (unsigned char *)malloc(ctx->mp3_buf_cap);
    if (ctx->pcm_buf == NULL || ctx->mp3_buf == NULL) {
        (*env)->ReleaseStringUTFChars(env, j_temp_path, temp_path);
        destroy_context(ctx);
        throw_java_exception(env, "java/lang/OutOfMemoryError", "Failed to allocate native MP3 buffers");
        return 0;
    }

    ctx->fp = fopen(temp_path, "w+b");
    if (ctx->fp == NULL) {
        char msg[256];
        snprintf(msg, sizeof(msg), "Failed to open temporary MP3 file: %s", strerror(errno));
        (*env)->ReleaseStringUTFChars(env, j_temp_path, temp_path);
        destroy_context(ctx);
        throw_java_exception(env, "java/io/IOException", msg);
        return 0;
    }
    (*env)->ReleaseStringUTFChars(env, j_temp_path, temp_path);

    ctx->gfp = lame_init();
    if (ctx->gfp == NULL) {
        destroy_context(ctx);
        throw_java_exception(env, "java/lang/IllegalStateException", "lame_init failed");
        return 0;
    }

    if (lame_set_num_channels(ctx->gfp, 1) < 0 ||
        lame_set_mode(ctx->gfp, MONO) < 0 ||
        lame_set_in_samplerate(ctx->gfp, (int)input_sample_rate_hz) < 0 ||
        lame_set_VBR(ctx->gfp, vbr_off) < 0 ||
        lame_set_brate(ctx->gfp, (int)bitrate_kbps) < 0 ||
        lame_set_bWriteVbrTag(ctx->gfp, 1) < 0) {
        destroy_context(ctx);
        throw_java_exception(env, "java/lang/IllegalStateException", "Failed to configure LAME parameters");
        return 0;
    }

    if (output_sample_rate_hz > 0 &&
        lame_set_out_samplerate(ctx->gfp, (int)output_sample_rate_hz) < 0) {
        destroy_context(ctx);
        throw_java_exception(env, "java/lang/IllegalStateException", "Failed to configure LAME output sample rate");
        return 0;
    }

    int init_rc = lame_init_params(ctx->gfp);
    if (init_rc < 0) {
        char msg[128];
        snprintf(msg, sizeof(msg), "lame_init_params failed with code %d", init_rc);
        destroy_context(ctx);
        throw_java_exception(env, "java/lang/IllegalStateException", msg);
        return 0;
    }

    int actual_brate = lame_get_brate(ctx->gfp);
    if (actual_brate != (int)bitrate_kbps) {
        char msg[160];
        snprintf(
            msg,
            sizeof(msg),
            "LAME substituted bitrate: requested=%d kbit/s actual=%d kbit/s (out_samplerate=%d Hz)",
            (int)bitrate_kbps,
            actual_brate,
            lame_get_out_samplerate(ctx->gfp)
        );
        destroy_context(ctx);
        throw_java_exception(env, "java/lang/IllegalStateException", msg);
        return 0;
    }

    if (output_sample_rate_hz > 0 &&
        lame_get_out_samplerate(ctx->gfp) != (int)output_sample_rate_hz) {
        char msg[160];
        snprintf(
            msg,
            sizeof(msg),
            "LAME substituted output sample rate: requested=%d Hz actual=%d Hz",
            (int)output_sample_rate_hz,
            lame_get_out_samplerate(ctx->gfp)
        );
        destroy_context(ctx);
        throw_java_exception(env, "java/lang/IllegalStateException", msg);
        return 0;
    }

    return (jlong)(intptr_t)ctx;
}

JNIEXPORT jlong JNICALL
Java_com_example_lrecconverter_engine_encoding_LameMp3Jni_nativeEncodeMonoPcm16(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jshortArray pcm,
    jint offset,
    jint length
) {
    (void)clazz;

    LrecMp3Context *ctx = unwrap_context(env, handle);
    if (ctx == NULL) {
        return -1;
    }
    if (ctx->finished || ctx->gfp == NULL || ctx->fp == NULL) {
        throw_java_exception(env, "java/lang/IllegalStateException", "MP3 encoder already finished or closed");
        return -1;
    }
    if (pcm == NULL) {
        throw_java_exception(env, "java/lang/IllegalArgumentException", "PCM array cannot be null");
        return -1;
    }

    jsize array_len = (*env)->GetArrayLength(env, pcm);
    if (offset < 0 || length < 0 || offset > array_len || length > (array_len - offset)) {
        char msg[128];
        snprintf(
            msg,
            sizeof(msg),
            "Invalid PCM slice: offset=%d length=%d arraySize=%d",
            (int)offset,
            (int)length,
            (int)array_len
        );
        throw_java_exception(env, "java/lang/IllegalArgumentException", msg);
        return -1;
    }

    if (length == 0) {
        return 0;
    }

    int64_t bytes_this_call = 0;
    jint remaining = length;
    jint cur_offset = offset;

    while (remaining > 0) {
        jint chunk = remaining > LREC_PCM_CHUNK_SAMPLES ? LREC_PCM_CHUNK_SAMPLES : remaining;
        (*env)->GetShortArrayRegion(env, pcm, cur_offset, chunk, (jshort *)ctx->pcm_buf);
        if ((*env)->ExceptionCheck(env)) {
            return -1;
        }

        int encoded = lame_encode_buffer(
            ctx->gfp,
            ctx->pcm_buf,
            NULL,
            (int)chunk,
            ctx->mp3_buf,
            (int)ctx->mp3_buf_cap
        );
        if (encoded < 0) {
            char msg[128];
            snprintf(msg, sizeof(msg), "lame_encode_buffer failed with code %d", encoded);
            throw_java_exception(env, "java/lang/IllegalStateException", msg);
            return -1;
        }
        if (encoded > 0) {
            size_t written = fwrite(ctx->mp3_buf, 1, (size_t)encoded, ctx->fp);
            if (written != (size_t)encoded) {
                char msg[256];
                snprintf(msg, sizeof(msg), "Failed writing MP3 bytes: %s", strerror(errno));
                throw_java_exception(env, "java/io/IOException", msg);
                return -1;
            }
            bytes_this_call += (int64_t)encoded;
            ctx->total_bytes_written += (int64_t)encoded;
        }

        ctx->total_input_samples += (int64_t)chunk;
        cur_offset += chunk;
        remaining -= chunk;
    }

    return (jlong)bytes_this_call;
}

JNIEXPORT jlongArray JNICALL
Java_com_example_lrecconverter_engine_encoding_LameMp3Jni_nativeFinish(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)clazz;

    LrecMp3Context *ctx = unwrap_context(env, handle);
    if (ctx == NULL) {
        return NULL;
    }
    if (ctx->finished || ctx->gfp == NULL || ctx->fp == NULL) {
        throw_java_exception(env, "java/lang/IllegalStateException", "MP3 encoder already finished or closed");
        return NULL;
    }
    if (ctx->total_input_samples <= 0) {
        throw_java_exception(env, "java/lang/IllegalStateException", "Cannot finish MP3 without input PCM samples");
        return NULL;
    }

    int flushed = lame_encode_flush(ctx->gfp, ctx->mp3_buf, (int)ctx->mp3_buf_cap);
    if (flushed < 0) {
        char msg[128];
        snprintf(msg, sizeof(msg), "lame_encode_flush failed with code %d", flushed);
        throw_java_exception(env, "java/lang/IllegalStateException", msg);
        return NULL;
    }
    if (flushed > 0) {
        size_t written = fwrite(ctx->mp3_buf, 1, (size_t)flushed, ctx->fp);
        if (written != (size_t)flushed) {
            char msg[256];
            snprintf(msg, sizeof(msg), "Failed writing flushed MP3 bytes: %s", strerror(errno));
            throw_java_exception(env, "java/io/IOException", msg);
            return NULL;
        }
        ctx->total_bytes_written += (int64_t)flushed;
    }

    if (fflush(ctx->fp) != 0) {
        char msg[256];
        snprintf(msg, sizeof(msg), "Failed flushing MP3 file: %s", strerror(errno));
        throw_java_exception(env, "java/io/IOException", msg);
        return NULL;
    }

    int out_samplerate = lame_get_out_samplerate(ctx->gfp);
    int brate = lame_get_brate(ctx->gfp);
    int encoder_delay = lame_get_encoder_delay(ctx->gfp);
    int encoder_padding = lame_get_encoder_padding(ctx->gfp);
    int frame_size = lame_get_framesize(ctx->gfp);

    /* Write seekable Info/Xing frame (containing delay/padding + TOC) at offset 0. */
    jlong xing_written = 0;
    size_t needed = lame_get_lametag_frame(ctx->gfp, NULL, 0);
    if (needed > 0) {
        unsigned char *tag_buf = (unsigned char *)malloc(needed);
        if (tag_buf == NULL) {
            throw_java_exception(env, "java/lang/OutOfMemoryError", "Failed to allocate LAME tag buffer");
            return NULL;
        }
        size_t tag_bytes = lame_get_lametag_frame(ctx->gfp, tag_buf, needed);
        if (tag_bytes > 0 && tag_bytes <= needed) {
            if (fseek(ctx->fp, 0L, SEEK_SET) != 0 ||
                fwrite(tag_buf, 1, tag_bytes, ctx->fp) != tag_bytes ||
                fflush(ctx->fp) != 0) {
                char msg[256];
                snprintf(msg, sizeof(msg), "Failed writing LAME Xing/Info tag: %s", strerror(errno));
                free(tag_buf);
                throw_java_exception(env, "java/io/IOException", msg);
                return NULL;
            }
            xing_written = 1;
        }
        free(tag_buf);
    }

    if (fclose(ctx->fp) != 0) {
        ctx->fp = NULL;
        char msg[256];
        snprintf(msg, sizeof(msg), "Failed closing MP3 file: %s", strerror(errno));
        throw_java_exception(env, "java/io/IOException", msg);
        return NULL;
    }
    ctx->fp = NULL;

    lame_close(ctx->gfp);
    ctx->gfp = NULL;
    ctx->finished = 1;

    jlong values[7] = {
        (jlong)ctx->total_bytes_written,
        (jlong)out_samplerate,
        (jlong)brate,
        (jlong)encoder_delay,
        (jlong)encoder_padding,
        (jlong)frame_size,
        xing_written
    };
    jlongArray out_array = (*env)->NewLongArray(env, 7);
    if (out_array == NULL) {
        return NULL;
    }
    (*env)->SetLongArrayRegion(env, out_array, 0, 7, values);
    return out_array;
}

JNIEXPORT void JNICALL
Java_com_example_lrecconverter_engine_encoding_LameMp3Jni_nativeClose(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    if (handle == 0) {
        return;
    }
    LrecMp3Context *ctx = (LrecMp3Context *)(intptr_t)handle;
    if (ctx->magic != LREC_CTX_MAGIC) {
        return;
    }
    destroy_context(ctx);
}
