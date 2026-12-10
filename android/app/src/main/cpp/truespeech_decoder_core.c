#include "truespeech_decoder_core.h"

#include <stdlib.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/frame.h>
#include <libavutil/samplefmt.h>

struct LrecTrueSpeechDecoder {
    AVCodecContext *ctx;
    AVPacket *pkt;
    AVFrame *frame;
    int closed;
};

int lrec_ts_decoder_create(LrecTrueSpeechDecoder **out_decoder) {
    if (out_decoder == NULL) {
        return LREC_TS_ERR_INVALID_ARG;
    }
    *out_decoder = NULL;

    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_TRUESPEECH);
    if (codec == NULL) {
        return LREC_TS_ERR_CODEC_NOT_FOUND;
    }

    LrecTrueSpeechDecoder *dec =
        (LrecTrueSpeechDecoder *)calloc(1, sizeof(LrecTrueSpeechDecoder));
    if (dec == NULL) {
        return LREC_TS_ERR_ALLOC;
    }

    dec->ctx = avcodec_alloc_context3(codec);
    dec->pkt = av_packet_alloc();
    dec->frame = av_frame_alloc();
    if (dec->ctx == NULL || dec->pkt == NULL || dec->frame == NULL) {
        lrec_ts_decoder_destroy(dec);
        return LREC_TS_ERR_ALLOC;
    }

    dec->ctx->sample_rate = LREC_TRUESPEECH_SAMPLE_RATE;
    dec->ctx->block_align = LREC_TRUESPEECH_BLOCK_BYTES;
#if LIBAVCODEC_VERSION_INT >= AV_VERSION_INT(59, 24, 100)
    av_channel_layout_default(&dec->ctx->ch_layout, LREC_TRUESPEECH_CHANNELS);
#else
    dec->ctx->channels = LREC_TRUESPEECH_CHANNELS;
    dec->ctx->channel_layout = AV_CH_LAYOUT_MONO;
#endif

    if (avcodec_open2(dec->ctx, codec, NULL) < 0) {
        lrec_ts_decoder_destroy(dec);
        return LREC_TS_ERR_OPEN;
    }

    *out_decoder = dec;
    return LREC_TS_OK;
}

int lrec_ts_decoder_decode_block(
    LrecTrueSpeechDecoder *dec,
    const uint8_t *block,
    size_t block_len,
    int16_t *out_pcm,
    size_t out_capacity_samples,
    size_t *out_samples_written
) {
    if (out_samples_written != NULL) {
        *out_samples_written = 0;
    }
    if (dec == NULL || block == NULL || out_pcm == NULL) {
        return LREC_TS_ERR_INVALID_ARG;
    }
    if (dec->closed || dec->ctx == NULL || dec->pkt == NULL || dec->frame == NULL) {
        return LREC_TS_ERR_CLOSED;
    }
    if (block_len != LREC_TRUESPEECH_BLOCK_BYTES) {
        return LREC_TS_ERR_INVALID_BLOCK_SIZE;
    }
    if (out_capacity_samples < LREC_TRUESPEECH_FRAME_SAMPLES) {
        return LREC_TS_ERR_INVALID_ARG;
    }

    /* av_new_packet allocates size + AV_INPUT_BUFFER_PADDING_SIZE zeroed padding bytes. */
    if (av_new_packet(dec->pkt, LREC_TRUESPEECH_BLOCK_BYTES) < 0) {
        return LREC_TS_ERR_ALLOC;
    }
    memcpy(dec->pkt->data, block, LREC_TRUESPEECH_BLOCK_BYTES);

    int send_rc = avcodec_send_packet(dec->ctx, dec->pkt);
    av_packet_unref(dec->pkt);
    if (send_rc < 0) {
        return LREC_TS_ERR_SEND_PACKET;
    }

    int recv_rc = avcodec_receive_frame(dec->ctx, dec->frame);
    if (recv_rc < 0) {
        av_frame_unref(dec->frame);
        return LREC_TS_ERR_RECEIVE_FRAME;
    }

#if LIBAVCODEC_VERSION_INT >= AV_VERSION_INT(59, 24, 100)
    int nb_channels = dec->frame->ch_layout.nb_channels;
#else
    int nb_channels = dec->frame->channels;
#endif

    if (dec->frame->format != AV_SAMPLE_FMT_S16 ||
        nb_channels != LREC_TRUESPEECH_CHANNELS ||
        dec->frame->data[0] == NULL) {
        av_frame_unref(dec->frame);
        return LREC_TS_ERR_UNEXPECTED_FORMAT;
    }

    if (dec->frame->nb_samples != LREC_TRUESPEECH_FRAME_SAMPLES) {
        av_frame_unref(dec->frame);
        return LREC_TS_ERR_UNEXPECTED_SAMPLES;
    }

    memcpy(
        out_pcm,
        dec->frame->data[0],
        (size_t)LREC_TRUESPEECH_FRAME_SAMPLES * sizeof(int16_t)
    );
    av_frame_unref(dec->frame);

    if (out_samples_written != NULL) {
        *out_samples_written = LREC_TRUESPEECH_FRAME_SAMPLES;
    }
    return LREC_TS_OK;
}

void lrec_ts_decoder_destroy(LrecTrueSpeechDecoder *dec) {
    if (dec == NULL) {
        return;
    }
    dec->closed = 1;
    if (dec->pkt != NULL) {
        av_packet_free(&dec->pkt);
    }
    if (dec->frame != NULL) {
        av_frame_free(&dec->frame);
    }
    if (dec->ctx != NULL) {
        avcodec_free_context(&dec->ctx);
    }
    free(dec);
}

const char *lrec_ts_error_string(int error_code) {
    switch (error_code) {
        case LREC_TS_OK:
            return "OK";
        case LREC_TS_ERR_INVALID_ARG:
            return "INVALID_ARG";
        case LREC_TS_ERR_CODEC_NOT_FOUND:
            return "TRUESPEECH_CODEC_NOT_FOUND";
        case LREC_TS_ERR_ALLOC:
            return "ALLOC_FAILED";
        case LREC_TS_ERR_OPEN:
            return "CODEC_OPEN_FAILED";
        case LREC_TS_ERR_INVALID_BLOCK_SIZE:
            return "INVALID_BLOCK_SIZE";
        case LREC_TS_ERR_SEND_PACKET:
            return "SEND_PACKET_FAILED";
        case LREC_TS_ERR_RECEIVE_FRAME:
            return "RECEIVE_FRAME_FAILED";
        case LREC_TS_ERR_UNEXPECTED_FORMAT:
            return "UNEXPECTED_SAMPLE_FORMAT";
        case LREC_TS_ERR_UNEXPECTED_SAMPLES:
            return "UNEXPECTED_SAMPLE_COUNT";
        case LREC_TS_ERR_CLOSED:
            return "DECODER_CLOSED";
        default:
            return "UNKNOWN_NATIVE_ERROR";
    }
}
