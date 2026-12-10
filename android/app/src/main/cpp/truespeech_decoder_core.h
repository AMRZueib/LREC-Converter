#ifndef LREC_TRUESPEECH_DECODER_CORE_H
#define LREC_TRUESPEECH_DECODER_CORE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LREC_TRUESPEECH_BLOCK_BYTES 32
#define LREC_TRUESPEECH_FRAME_SAMPLES 240
#define LREC_TRUESPEECH_SAMPLE_RATE 8000
#define LREC_TRUESPEECH_CHANNELS 1

typedef enum LrecTrueSpeechError {
    LREC_TS_OK = 0,
    LREC_TS_ERR_INVALID_ARG = -1,
    LREC_TS_ERR_CODEC_NOT_FOUND = -2,
    LREC_TS_ERR_ALLOC = -3,
    LREC_TS_ERR_OPEN = -4,
    LREC_TS_ERR_INVALID_BLOCK_SIZE = -5,
    LREC_TS_ERR_SEND_PACKET = -6,
    LREC_TS_ERR_RECEIVE_FRAME = -7,
    LREC_TS_ERR_UNEXPECTED_FORMAT = -8,
    LREC_TS_ERR_UNEXPECTED_SAMPLES = -9,
    LREC_TS_ERR_CLOSED = -10
} LrecTrueSpeechError;

typedef struct LrecTrueSpeechDecoder LrecTrueSpeechDecoder;

/**
 * Allocates and opens an LGPL FFmpeg AV_CODEC_ID_TRUESPEECH decoder context.
 * State is preserved across consecutive blocks until [lrec_ts_decoder_destroy].
 */
int lrec_ts_decoder_create(LrecTrueSpeechDecoder **out_decoder);

/**
 * Decodes exactly one 32-byte TrueSpeech block into 240 mono 8 kHz signed 16-bit PCM samples.
 * Both [block_len == 32] and [out_capacity_samples >= 240] are strictly enforced.
 */
int lrec_ts_decoder_decode_block(
    LrecTrueSpeechDecoder *decoder,
    const uint8_t *block,
    size_t block_len,
    int16_t *out_pcm,
    size_t out_capacity_samples,
    size_t *out_samples_written
);

/**
 * Frees all FFmpeg resources associated with [decoder]. Safe on NULL.
 */
void lrec_ts_decoder_destroy(LrecTrueSpeechDecoder *decoder);

/**
 * Maps an error code to a static non-PII diagnostic string.
 */
const char *lrec_ts_error_string(int error_code);

#ifdef __cplusplus
}
#endif

#endif /* LREC_TRUESPEECH_DECODER_CORE_H */
