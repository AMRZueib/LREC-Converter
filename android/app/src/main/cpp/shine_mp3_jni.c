/*
 * shine_mp3_jni.c
 *
 * Opt-in experimental Shine 4.0.0 MP3 native JNI backend for
 * com.example.lrecconverter.engine.encoding.LameMp3Jni.
 *
 * Implements the same JNI symbols as the default LAME backend, using the
 * official Shine 4.0.0 public API (shine.h) and a streaming 3x polyphase
 * windowed-sinc anti-imaging upsampler for 8 kHz -> 24 kHz conversions.
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <math.h>
#include <errno.h>

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_TAG "ShineMp3Jni"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#else
#define LOGE(...) fprintf(stderr, "[ShineMp3Jni ERROR] " __VA_ARGS__)
#define LOGW(...) fprintf(stderr, "[ShineMp3Jni WARN] "  __VA_ARGS__)
#endif

#include "shine.h"

/* Bound per-call PCM read chunks (heap-allocated in context, <= 16 KiB total). */
#define MAX_PCM_CHUNK_SAMPLES 2048

/*
 * 3x polyphase windowed-sinc anti-imaging filter for 8 kHz -> 24 kHz.
 * Cutoff at pi/3 rad/sample (4 kHz at 24 kHz output rate), Blackman window.
 * 8 taps per phase (24 total taps), group delay = 12 samples at 24 kHz.
 * We trim the first 12 output samples at start and flush with 4 zero input
 * samples at finish, yielding exact 3*N output samples for N input samples.
 */
#define UPSAMPLE_FACTOR 3
#define TAPS_PER_PHASE  8
#define TOTAL_TAPS      (UPSAMPLE_FACTOR * TAPS_PER_PHASE)
#define UPSAMPLE_DELAY_24K 12
#define UPSAMPLE_FLUSH_ZEROS 4

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

typedef struct {
    float coeffs[UPSAMPLE_FACTOR][TAPS_PER_PHASE];
    float history[TAPS_PER_PHASE];
    int   trim_remaining;
} Upsampler3x;

static void upsampler_init(Upsampler3x *u) {
    memset(u, 0, sizeof(*u));
    const int N = TOTAL_TAPS;
    const double fc = 1.0 / 6.0; /* Normalized cutoff: 4 kHz / 24 kHz = 1/6 */
    const double mid = (N - 1) / 2.0;

    double phase_sum[UPSAMPLE_FACTOR] = {0.0, 0.0, 0.0};
    double raw[TOTAL_TAPS];

    for (int n = 0; n < N; n++) {
        double x = n - mid;
        double sinc_val = (fabs(x) < 1e-9)
            ? (2.0 * fc)
            : (sin(2.0 * M_PI * fc * x) / (M_PI * x));
        double w = 0.42
                 - 0.50 * cos(2.0 * M_PI * n / (N - 1))
                 + 0.08 * cos(4.0 * M_PI * n / (N - 1));
        raw[n] = sinc_val * w;
        phase_sum[n % UPSAMPLE_FACTOR] += raw[n];
    }

    for (int n = 0; n < N; n++) {
        int p = n % UPSAMPLE_FACTOR;
        int k = n / UPSAMPLE_FACTOR;
        if (phase_sum[p] > 0.0) {
            u->coeffs[p][k] = (float)(raw[n] / phase_sum[p]);
        }
    }
    u->trim_remaining = UPSAMPLE_DELAY_24K;
}

static int16_t clamp_pcm16(float v) {
    if (v >= 32767.0f) return 32767;
    if (v <= -32768.0f) return -32768;
    return (int16_t)lrintf(v);
}

/*
 * Process `in_len` 8 kHz samples into `out` (capacity >= in_len * 3).
 * Returns the number of output samples written after trimming initial delay.
 */
static int upsampler_process(Upsampler3x *u, const int16_t *in, int in_len, int16_t *out) {
    int out_count = 0;
    for (int i = 0; i < in_len; i++) {
        for (int k = TAPS_PER_PHASE - 1; k > 0; k--) {
            u->history[k] = u->history[k - 1];
        }
        u->history[0] = (float)in[i];

        for (int p = 0; p < UPSAMPLE_FACTOR; p++) {
            float acc = 0.0f;
            for (int k = 0; k < TAPS_PER_PHASE; k++) {
                acc += u->coeffs[p][k] * u->history[k];
            }
            if (u->trim_remaining > 0) {
                u->trim_remaining--;
            } else {
                out[out_count++] = clamp_pcm16(acc);
            }
        }
    }
    return out_count;
}

/*
 * Parse emitted MPEG Layer III frames to count exact legal frames.
 */
static int64_t count_mpeg_frames(const unsigned char *buf, int len) {
    static const int bitrates_v1_l3[16] = {
        0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0
    };
    static const int bitrates_v2_l3[16] = {
        0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0
    };
    static const int srates_v1[4]  = {44100, 48000, 32000, 0};
    static const int srates_v2[4]  = {22050, 24000, 16000, 0};
    static const int srates_v25[4] = {11025, 12000,  8000, 0};

    int64_t frames = 0;
    int pos = 0;
    while (pos + 4 <= len) {
        if (buf[pos] != 0xFF || (buf[pos + 1] & 0xE0) != 0xE0) {
            pos++;
            continue;
        }
        int ver = (buf[pos + 1] >> 3) & 0x03;
        int layer = (buf[pos + 1] >> 1) & 0x03;
        int br_idx = (buf[pos + 2] >> 4) & 0x0F;
        int sr_idx = (buf[pos + 2] >> 2) & 0x03;
        int pad = (buf[pos + 2] >> 1) & 0x01;

        if (ver == 1 || layer != 1 || br_idx == 0 || br_idx == 15 || sr_idx == 3) {
            pos++;
            continue;
        }

        int bitrate = (ver == 3) ? bitrates_v1_l3[br_idx] * 1000 : bitrates_v2_l3[br_idx] * 1000;
        int srate = (ver == 3) ? srates_v1[sr_idx] : (ver == 2 ? srates_v2[sr_idx] : srates_v25[sr_idx]);
        int frame_len = (ver == 3)
            ? ((144 * bitrate) / srate + pad)
            : ((72 * bitrate) / srate + pad);

        if (frame_len < 4 || pos + frame_len > len) {
            break;
        }
        frames++;
        pos += frame_len;
    }
    return frames;
}

/*
 * Extract exact encoder delay and padding from the rewritten monophonic
 * Xing/LAME Info frame. Returns 1 on success, 0 if tag not found.
 */
static int parse_mono_info_delay_padding(
        const unsigned char *info_frame,
        int info_len,
        int64_t *out_delay,
        int64_t *out_padding) {
    if (info_frame == NULL || info_len < 4) return 0;
    int ver = (info_frame[1] >> 3) & 0x03;
    int side_info_size = (ver == 3) ? 17 : 9;
    int xing_off = 4 + side_info_size;

    /* The 116-byte Xing fields precede the LAME extension's delay at byte 21. */
    const int delay_offset = xing_off + 116 + 21;
    if (delay_offset + 3 > info_len) return 0;
    if (memcmp(info_frame + xing_off, "Xing", 4) != 0 &&
        memcmp(info_frame + xing_off, "Info", 4) != 0) {
        return 0;
    }

    const unsigned char *dp = info_frame + delay_offset;
    *out_delay   = ((int64_t)dp[0] << 4) | ((int64_t)dp[1] >> 4);
    *out_padding = (((int64_t)dp[1] & 0x0F) << 8) | (int64_t)dp[2];
    return 1;
}

typedef struct {
    shine_t      shine;
    FILE        *fp;
    int          in_sample_rate;
    int          out_sample_rate;
    int          bitrate_kbps;
    int          frame_size_samples;
    int          encoder_delay_samples;
    int          upsample_8_to_24;
    Upsampler3x  upsampler;

    int16_t     *chunk_in;
    int16_t     *chunk_up;
    int16_t     *frame_buf;
    int          frame_buf_fill;

    int64_t      total_in_samples;
    int64_t      total_out_samples_fed;
    int64_t      bytes_written;
    int64_t      frames_written;

    long         info_tag_offset;
    int          info_tag_size;
    int          info_tag_written;
    int          finished;
} ShineEncoderCtx;

static int resolve_output_sample_rate(int in_rate, int req_out_rate, int bitrate_kbps) {
    if (req_out_rate > 0) {
        return req_out_rate;
    }
    if (in_rate == 8000) {
        if (bitrate_kbps == 32) return 8000;
        if (bitrate_kbps == 64 || bitrate_kbps == 128) return 24000;
    }
    return in_rate;
}

static int write_all(FILE *fp, const unsigned char *data, int len) {
    if (len < 0) return 0;
    if (len == 0) return 1;
    if (data == NULL) return 0;
    return fwrite(data, 1, (size_t)len, fp) == (size_t)len;
}

static int feed_encoded_rate_pcm(ShineEncoderCtx *ctx, const int16_t *pcm, int count) {
    int idx = 0;
    while (idx < count) {
        int space = ctx->frame_size_samples - ctx->frame_buf_fill;
        int take = count - idx;
        if (take > space) take = space;

        memcpy(ctx->frame_buf + ctx->frame_buf_fill, pcm + idx, (size_t)take * sizeof(int16_t));
        ctx->frame_buf_fill += take;
        ctx->total_out_samples_fed += take;
        idx += take;

        if (ctx->frame_buf_fill == ctx->frame_size_samples) {
            int written = 0;
            unsigned char *mp3 = shine_encode_buffer_interleaved(ctx->shine, ctx->frame_buf, &written);
            if (written < 0) {
                LOGE("shine_encode_buffer_interleaved returned negative (%d)", written);
                return 0;
            }
            if (written > 0) {
                if (!write_all(ctx->fp, mp3, written)) {
                    LOGE("Failed to write MP3 frame (%d bytes)", written);
                    return 0;
                }
                ctx->bytes_written += written;
                ctx->frames_written += count_mpeg_frames(mp3, written);
            }
            ctx->frame_buf_fill = 0;
        }
    }
    return 1;
}

JNIEXPORT jlong JNICALL
Java_com_example_lrecconverter_engine_encoding_LameMp3Jni_nativeCreate(
        JNIEnv *env,
        jclass clazz,
        jstring tempOutputPath,
        jint inputSampleRateHz,
        jint bitrateKbps,
        jint outputSampleRateHz) {
    (void)clazz;
    if (tempOutputPath == NULL || inputSampleRateHz <= 0 || bitrateKbps <= 0) {
        LOGE("Invalid arguments to nativeCreate: inRate=%d, bitrate=%d",
             (int)inputSampleRateHz, (int)bitrateKbps);
        return 0L;
    }

    int out_rate = resolve_output_sample_rate(
        (int)inputSampleRateHz, (int)outputSampleRateHz, (int)bitrateKbps);

    int upsample_8_to_24 = 0;
    if (inputSampleRateHz == 8000 && out_rate == 24000) {
        upsample_8_to_24 = 1;
    } else if (inputSampleRateHz != out_rate) {
        LOGE("Unsupported sample rate conversion: %d Hz -> %d Hz",
             (int)inputSampleRateHz, out_rate);
        return 0L;
    }

    if (shine_check_config(out_rate, (int)bitrateKbps) < 0) {
        LOGE("Unsupported Shine config: outRate=%d Hz, bitrate=%d kbps",
             out_rate, (int)bitrateKbps);
        return 0L;
    }

    const char *path = (*env)->GetStringUTFChars(env, tempOutputPath, NULL);
    if (path == NULL) return 0L;

    FILE *fp = fopen(path, "wb");
    if (fp == NULL) {
        LOGE("Failed to open temp output path '%s': %s", path, strerror(errno));
        (*env)->ReleaseStringUTFChars(env, tempOutputPath, path);
        return 0L;
    }
    (*env)->ReleaseStringUTFChars(env, tempOutputPath, path);

    ShineEncoderCtx *ctx = (ShineEncoderCtx *)calloc(1, sizeof(ShineEncoderCtx));
    if (ctx == NULL) {
        fclose(fp);
        return 0L;
    }

    shine_config_t config;
    shine_set_config_mpeg_defaults(&config.mpeg);
    config.wave.channels = 1;
    config.wave.samplerate = out_rate;
    config.mpeg.mode = SHINE_MONO;
    config.mpeg.bitrate = (int)bitrateKbps;

    ctx->shine = shine_initialise(&config);
    if (ctx->shine == NULL) {
        LOGE("shine_initialise failed for %d Hz @ %d kbps", out_rate, (int)bitrateKbps);
        fclose(fp);
        free(ctx);
        return 0L;
    }

    ctx->fp = fp;
    ctx->in_sample_rate = (int)inputSampleRateHz;
    ctx->out_sample_rate = out_rate;
    ctx->bitrate_kbps = (int)bitrateKbps;
    ctx->frame_size_samples = shine_samples_per_pass(ctx->shine);
    ctx->encoder_delay_samples = shine_encoder_delay(ctx->shine);
    ctx->upsample_8_to_24 = upsample_8_to_24;
    if (upsample_8_to_24) {
        upsampler_init(&ctx->upsampler);
    }

    ctx->chunk_in = (int16_t *)malloc(MAX_PCM_CHUNK_SAMPLES * sizeof(int16_t));
    ctx->chunk_up = (int16_t *)malloc(MAX_PCM_CHUNK_SAMPLES * UPSAMPLE_FACTOR * sizeof(int16_t));
    ctx->frame_buf = (int16_t *)calloc((size_t)ctx->frame_size_samples, sizeof(int16_t));
    if (ctx->chunk_in == NULL || ctx->chunk_up == NULL || ctx->frame_buf == NULL) {
        free(ctx->chunk_in);
        free(ctx->chunk_up);
        free(ctx->frame_buf);
        shine_close(ctx->shine);
        fclose(fp);
        free(ctx);
        return 0L;
    }

    ctx->info_tag_offset = ftell(fp);
    if (ctx->info_tag_offset < 0) {
        free(ctx->chunk_in);
        free(ctx->chunk_up);
        free(ctx->frame_buf);
        shine_close(ctx->shine);
        fclose(fp);
        free(ctx);
        return 0L;
    }

    int info_written = 0;
    unsigned char *info_frame = shine_info_frame(ctx->shine, NULL, 0, &info_written);
    if (info_written < 0) {
        free(ctx->chunk_in);
        free(ctx->chunk_up);
        free(ctx->frame_buf);
        shine_close(ctx->shine);
        fclose(fp);
        free(ctx);
        return 0L;
    }
    if (info_frame != NULL && info_written > 0) {
        if (!write_all(fp, info_frame, info_written)) {
            LOGE("Failed to write initial Xing/Info frame");
            free(ctx->chunk_in);
            free(ctx->chunk_up);
            free(ctx->frame_buf);
            shine_close(ctx->shine);
            fclose(fp);
            free(ctx);
            return 0L;
        }
        ctx->info_tag_size = info_written;
        ctx->info_tag_written = 1;
        ctx->bytes_written += info_written;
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
        jint length) {
    (void)clazz;
    ShineEncoderCtx *ctx = (ShineEncoderCtx *)(intptr_t)handle;
    if (ctx == NULL || ctx->finished || pcm == NULL || offset < 0 || length < 0) {
        return -1L;
    }
    if (length == 0) {
        return 0L;
    }

    jsize arr_len = (*env)->GetArrayLength(env, pcm);
    if (offset > arr_len || length > (arr_len - offset)) {
        LOGE("PCM array bounds exceeded: offset=%d, length=%d, arr_len=%d",
             (int)offset, (int)length, (int)arr_len);
        return -1L;
    }

    int64_t bytes_before = ctx->bytes_written;
    int remaining = (int)length;
    int cur_off = (int)offset;

    while (remaining > 0) {
        int batch = remaining > MAX_PCM_CHUNK_SAMPLES ? MAX_PCM_CHUNK_SAMPLES : remaining;
        (*env)->GetShortArrayRegion(env, pcm, cur_off, batch, ctx->chunk_in);
        if ((*env)->ExceptionCheck(env)) {
            return -1L;
        }

        ctx->total_in_samples += batch;
        if (ctx->upsample_8_to_24) {
            int out_n = upsampler_process(&ctx->upsampler, ctx->chunk_in, batch, ctx->chunk_up);
            if (out_n > 0 && !feed_encoded_rate_pcm(ctx, ctx->chunk_up, out_n)) {
                return -1L;
            }
        } else {
            if (!feed_encoded_rate_pcm(ctx, ctx->chunk_in, batch)) {
                return -1L;
            }
        }

        cur_off += batch;
        remaining -= batch;
    }

    return (jlong)(ctx->bytes_written - bytes_before);
}

JNIEXPORT jlongArray JNICALL
Java_com_example_lrecconverter_engine_encoding_LameMp3Jni_nativeFinish(
        JNIEnv *env,
        jclass clazz,
        jlong handle) {
    (void)clazz;
    ShineEncoderCtx *ctx = (ShineEncoderCtx *)(intptr_t)handle;
    if (ctx == NULL || ctx->finished) {
        return NULL;
    }
    ctx->finished = 1;

    /* Flush 8->24 kHz FIR tail with exactly 4 zero input samples. */
    if (ctx->upsample_8_to_24) {
        int16_t zeros[UPSAMPLE_FLUSH_ZEROS] = {0, 0, 0, 0};
        int16_t tail[UPSAMPLE_FLUSH_ZEROS * UPSAMPLE_FACTOR];
        int tail_n = upsampler_process(&ctx->upsampler, zeros, UPSAMPLE_FLUSH_ZEROS, tail);
        if (tail_n > 0 && !feed_encoded_rate_pcm(ctx, tail, tail_n)) {
            return NULL;
        }
    }

    /* Encode remaining partial frame with zero-padding. */
    if (ctx->frame_buf_fill > 0) {
        int pad = ctx->frame_size_samples - ctx->frame_buf_fill;
        memset(ctx->frame_buf + ctx->frame_buf_fill, 0, (size_t)pad * sizeof(int16_t));
        int written = 0;
        unsigned char *mp3 = shine_encode_buffer_interleaved(ctx->shine, ctx->frame_buf, &written);
        if (written < 0) {
            LOGE("shine_encode_buffer_interleaved failed during finish (%d)", written);
            return NULL;
        }
        if (written > 0) {
            if (!write_all(ctx->fp, mp3, written)) {
                LOGE("Failed to write final padded MP3 frame");
                return NULL;
            }
            ctx->bytes_written += written;
            ctx->frames_written += count_mpeg_frames(mp3, written);
        }
        ctx->frame_buf_fill = 0;
    }

    /* Drain Shine internal delay/reservoir. */
    int flush_written = 0;
    unsigned char *flush_mp3 = shine_flush(ctx->shine, &flush_written);
    if (flush_written < 0) {
        LOGE("shine_flush returned negative (%d)", flush_written);
        return NULL;
    }
    if (flush_written > 0) {
        if (!write_all(ctx->fp, flush_mp3, flush_written)) {
            LOGE("Failed to write shine_flush output");
            return NULL;
        }
        ctx->bytes_written += flush_written;
        ctx->frames_written += count_mpeg_frames(flush_mp3, flush_written);
    }

    /* Original source samples converted to encoded rate (excluding padding). */
    int64_t actual_samples = ctx->upsample_8_to_24
        ? (ctx->total_in_samples * UPSAMPLE_FACTOR)
        : ctx->total_in_samples;

    int64_t delay_samples = (int64_t)ctx->encoder_delay_samples;
    int64_t total_frame_samples = ctx->frames_written * (int64_t)ctx->frame_size_samples;
    int64_t padding_samples = total_frame_samples - actual_samples - delay_samples;
    if (padding_samples < 0) {
        padding_samples = 0;
    }

    /* Rewrite Xing/Info tag at offset 0 with the final sample count. */
    if (ctx->info_tag_written) {
        int info_written = 0;
        unsigned char *info_frame = shine_info_frame(
            ctx->shine, NULL, (unsigned long)actual_samples, &info_written);
        if (info_frame == NULL || info_written != ctx->info_tag_size) {
            LOGE("shine_info_frame rewrite failed (written=%d, expected=%d)",
                 info_written, ctx->info_tag_size);
            return NULL;
        }
        if (fseek(ctx->fp, ctx->info_tag_offset, SEEK_SET) != 0) {
            LOGE("fseek to Xing/Info offset failed: %s", strerror(errno));
            return NULL;
        }
        if (!write_all(ctx->fp, info_frame, info_written)) {
            LOGE("Failed to rewrite Xing/Info frame");
            return NULL;
        }
        /* Read exact delay/padding from the rewritten monophonic Info metadata. */
        int64_t tag_delay = 0, tag_padding = 0;
        if (parse_mono_info_delay_padding(info_frame, info_written, &tag_delay, &tag_padding)) {
            delay_samples = tag_delay;
            padding_samples = tag_padding;
        }
    }

    if (fflush(ctx->fp) != 0) {
        LOGE("fflush failed during nativeFinish: %s", strerror(errno));
        return NULL;
    }

    jlong stats[7];
    stats[0] = (jlong)ctx->bytes_written;
    stats[1] = (jlong)ctx->out_sample_rate;
    stats[2] = (jlong)ctx->bitrate_kbps;
    stats[3] = (jlong)delay_samples;
    stats[4] = (jlong)padding_samples;
    stats[5] = (jlong)ctx->frame_size_samples;
    stats[6] = (jlong)(ctx->info_tag_written ? 1 : 0);

    jlongArray out = (*env)->NewLongArray(env, 7);
    if (out != NULL) {
        (*env)->SetLongArrayRegion(env, out, 0, 7, stats);
    }
    return out;
}

JNIEXPORT void JNICALL
Java_com_example_lrecconverter_engine_encoding_LameMp3Jni_nativeClose(
        JNIEnv *env,
        jclass clazz,
        jlong handle) {
    (void)env;
    (void)clazz;
    ShineEncoderCtx *ctx = (ShineEncoderCtx *)(intptr_t)handle;
    if (ctx == NULL) {
        return;
    }
    if (ctx->fp != NULL) {
        fclose(ctx->fp);
        ctx->fp = NULL;
    }
    if (ctx->shine != NULL) {
        shine_close(ctx->shine);
        ctx->shine = NULL;
    }
    free(ctx->chunk_in);
    ctx->chunk_in = NULL;
    free(ctx->chunk_up);
    ctx->chunk_up = NULL;
    free(ctx->frame_buf);
    ctx->frame_buf = NULL;
    free(ctx);
}
