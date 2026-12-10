#include "truespeech_decoder_core.h"

#include <jni.h>
#include <stdint.h>

static void throw_runtime_exception(JNIEnv *env, const char *class_name, const char *msg) {
    jclass ex_class = (*env)->FindClass(env, class_name);
    if (ex_class != NULL) {
        (*env)->ThrowNew(env, ex_class, msg);
        (*env)->DeleteLocalRef(env, ex_class);
    }
}

JNIEXPORT jlong JNICALL
Java_com_example_lrecconverter_engine_FfmpegTrueSpeechNative_nativeCreate(
    JNIEnv *env,
    jobject thiz
) {
    (void)thiz;
    LrecTrueSpeechDecoder *dec = NULL;
    int rc = lrec_ts_decoder_create(&dec);
    if (rc != LREC_TS_OK || dec == NULL) {
        throw_runtime_exception(
            env,
            "java/lang/IllegalStateException",
            lrec_ts_error_string(rc)
        );
        return 0;
    }
    return (jlong)(uintptr_t)dec;
}

JNIEXPORT jshortArray JNICALL
Java_com_example_lrecconverter_engine_FfmpegTrueSpeechNative_nativeDecodeBlock(
    JNIEnv *env,
    jobject thiz,
    jlong handle,
    jbyteArray block
) {
    (void)thiz;
    if (handle == 0) {
        throw_runtime_exception(
            env,
            "java/lang/IllegalStateException",
            lrec_ts_error_string(LREC_TS_ERR_CLOSED)
        );
        return NULL;
    }
    if (block == NULL) {
        throw_runtime_exception(
            env,
            "java/lang/IllegalArgumentException",
            lrec_ts_error_string(LREC_TS_ERR_INVALID_ARG)
        );
        return NULL;
    }

    jsize len = (*env)->GetArrayLength(env, block);
    if (len != LREC_TRUESPEECH_BLOCK_BYTES) {
        throw_runtime_exception(
            env,
            "java/lang/IllegalArgumentException",
            lrec_ts_error_string(LREC_TS_ERR_INVALID_BLOCK_SIZE)
        );
        return NULL;
    }

    uint8_t block_buf[LREC_TRUESPEECH_BLOCK_BYTES];
    (*env)->GetByteArrayRegion(env, block, 0, LREC_TRUESPEECH_BLOCK_BYTES, (jbyte *)block_buf);
    if ((*env)->ExceptionCheck(env)) {
        return NULL;
    }

    int16_t pcm_buf[LREC_TRUESPEECH_FRAME_SAMPLES];
    size_t written = 0;
    LrecTrueSpeechDecoder *dec = (LrecTrueSpeechDecoder *)(uintptr_t)handle;

    int rc = lrec_ts_decoder_decode_block(
        dec,
        block_buf,
        LREC_TRUESPEECH_BLOCK_BYTES,
        pcm_buf,
        LREC_TRUESPEECH_FRAME_SAMPLES,
        &written
    );
    if (rc != LREC_TS_OK || written != LREC_TRUESPEECH_FRAME_SAMPLES) {
        throw_runtime_exception(
            env,
            "java/lang/IllegalStateException",
            lrec_ts_error_string(rc)
        );
        return NULL;
    }

    jshortArray result = (*env)->NewShortArray(env, LREC_TRUESPEECH_FRAME_SAMPLES);
    if (result == NULL) {
        return NULL;
    }
    (*env)->SetShortArrayRegion(
        env,
        result,
        0,
        LREC_TRUESPEECH_FRAME_SAMPLES,
        (const jshort *)pcm_buf
    );
    return result;
}

JNIEXPORT void JNICALL
Java_com_example_lrecconverter_engine_FfmpegTrueSpeechNative_nativeDestroy(
    JNIEnv *env,
    jobject thiz,
    jlong handle
) {
    (void)env;
    (void)thiz;
    if (handle != 0) {
        LrecTrueSpeechDecoder *dec = (LrecTrueSpeechDecoder *)(uintptr_t)handle;
        lrec_ts_decoder_destroy(dec);
    }
}
