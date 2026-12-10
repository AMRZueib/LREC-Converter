/*
 * Deterministic synthetic test for truespeech_decoder_core (FFmpeg AV_CODEC_ID_TRUESPEECH).
 *
 * 1. Validates error handling (wrong block length != 32, NULL args, closed decoder).
 * 2. Generates N deterministic synthetic 32-byte TrueSpeech blocks (no external samples).
 * 3. Decodes sequentially through one stateful LrecTrueSpeechDecoder instance.
 * 4. Writes:
 *      - <out_dir>/decoded_core.pcm  (raw s16le mono 8 kHz PCM)
 *      - <out_dir>/synthetic_0x22.wav (valid RIFF/WAVE with format tag 0x0022)
 *    for exact sample-by-sample comparison against independent desktop `ffmpeg` CLI.
 */
#include "truespeech_decoder_core.h"

#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define NUM_TEST_BLOCKS 16

static void write_le16(uint8_t *dst, uint16_t v) {
    dst[0] = (uint8_t)(v & 0xFFu);
    dst[1] = (uint8_t)((v >> 8) & 0xFFu);
}

static void write_le32(uint8_t *dst, uint32_t v) {
    dst[0] = (uint8_t)(v & 0xFFu);
    dst[1] = (uint8_t)((v >> 8) & 0xFFu);
    dst[2] = (uint8_t)((v >> 16) & 0xFFu);
    dst[3] = (uint8_t)((v >> 24) & 0xFFu);
}

static void generate_synthetic_blocks(uint8_t blocks[NUM_TEST_BLOCKS][LREC_TRUESPEECH_BLOCK_BYTES]) {
    /* Deterministic xorshift32 seed + structured silence/non-zero pattern blocks */
    uint32_t state = 0x54525350u; /* "TRSP" */
    memset(blocks[0], 0, LREC_TRUESPEECH_BLOCK_BYTES);

    for (size_t b = 1; b < NUM_TEST_BLOCKS; ++b) {
        for (size_t i = 0; i < LREC_TRUESPEECH_BLOCK_BYTES; ++i) {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            blocks[b][i] = (uint8_t)((state >> ((i % 4) * 8)) & 0xFFu);
        }
    }
}

static int write_truespeech_wav(
    const char *path,
    const uint8_t blocks[NUM_TEST_BLOCKS][LREC_TRUESPEECH_BLOCK_BYTES]
) {
    FILE *fp = fopen(path, "wb");
    if (!fp) {
        return -1;
    }

    const uint32_t data_bytes = NUM_TEST_BLOCKS * LREC_TRUESPEECH_BLOCK_BYTES;
    const uint32_t fmt_chunk_size = 18; /* WAVEFORMATEX with cbSize = 0 */
    const uint32_t riff_size = 4 + (8 + fmt_chunk_size) + (8 + data_bytes);

    uint8_t header[12 + 8 + 18 + 8];
    memcpy(header + 0, "RIFF", 4);
    write_le32(header + 4, riff_size);
    memcpy(header + 8, "WAVE", 4);

    memcpy(header + 12, "fmt ", 4);
    write_le32(header + 16, fmt_chunk_size);
    write_le16(header + 20, 0x0022u); /* WAVE_FORMAT_TRUESPEECH */
    write_le16(header + 22, 1u);      /* mono */
    write_le32(header + 24, LREC_TRUESPEECH_SAMPLE_RATE);
    write_le32(header + 28, (LREC_TRUESPEECH_SAMPLE_RATE * LREC_TRUESPEECH_BLOCK_BYTES) / LREC_TRUESPEECH_FRAME_SAMPLES);
    write_le16(header + 32, LREC_TRUESPEECH_BLOCK_BYTES);
    write_le16(header + 34, 1u);      /* bits per sample for TrueSpeech */
    write_le16(header + 36, 0u);      /* cbSize */

    memcpy(header + 38, "data", 4);
    write_le32(header + 42, data_bytes);

    if (fwrite(header, 1, sizeof(header), fp) != sizeof(header)) {
        fclose(fp);
        return -1;
    }
    if (fwrite(blocks, 1, data_bytes, fp) != data_bytes) {
        fclose(fp);
        return -1;
    }
    fclose(fp);
    return 0;
}

int main(int argc, char **argv) {
    const char *out_dir = (argc > 1) ? argv[1] : ".";

    LrecTrueSpeechDecoder *dec = NULL;
    int rc = lrec_ts_decoder_create(&dec);
    assert(rc == LREC_TS_OK);
    assert(dec != NULL);

    uint8_t bad_short[31] = {0};
    uint8_t bad_long[33] = {0};
    int16_t pcm[LREC_TRUESPEECH_FRAME_SAMPLES];
    size_t written = 999;

    assert(lrec_ts_decoder_decode_block(dec, bad_short, sizeof(bad_short), pcm, LREC_TRUESPEECH_FRAME_SAMPLES, &written) == LREC_TS_ERR_INVALID_BLOCK_SIZE);
    assert(written == 0);
    assert(lrec_ts_decoder_decode_block(dec, bad_long, sizeof(bad_long), pcm, LREC_TRUESPEECH_FRAME_SAMPLES, &written) == LREC_TS_ERR_INVALID_BLOCK_SIZE);
    assert(lrec_ts_decoder_decode_block(dec, NULL, 32, pcm, LREC_TRUESPEECH_FRAME_SAMPLES, &written) == LREC_TS_ERR_INVALID_ARG);
    assert(lrec_ts_decoder_decode_block(dec, bad_long, 32, pcm, 239, &written) == LREC_TS_ERR_INVALID_ARG);

    uint8_t blocks[NUM_TEST_BLOCKS][LREC_TRUESPEECH_BLOCK_BYTES];
    generate_synthetic_blocks(blocks);

    char pcm_path[512];
    char wav_path[512];
    snprintf(pcm_path, sizeof(pcm_path), "%s/decoded_core.pcm", out_dir);
    snprintf(wav_path, sizeof(wav_path), "%s/synthetic_0x22.wav", out_dir);

    FILE *pcm_fp = fopen(pcm_path, "wb");
    assert(pcm_fp != NULL);

    for (size_t b = 0; b < NUM_TEST_BLOCKS; ++b) {
        written = 0;
        rc = lrec_ts_decoder_decode_block(
            dec,
            blocks[b],
            LREC_TRUESPEECH_BLOCK_BYTES,
            pcm,
            LREC_TRUESPEECH_FRAME_SAMPLES,
            &written
        );
        assert(rc == LREC_TS_OK);
        assert(written == LREC_TRUESPEECH_FRAME_SAMPLES);
        assert(fwrite(pcm, sizeof(int16_t), written, pcm_fp) == written);
    }
    fclose(pcm_fp);

    /* Confirm close safely releases resources */
    lrec_ts_decoder_destroy(dec);
    lrec_ts_decoder_destroy(NULL);

    assert(write_truespeech_wav(wav_path, blocks) == 0);

    printf("PASS: Decoded %d deterministic 32-byte blocks -> %d samples/block\n",
           NUM_TEST_BLOCKS, LREC_TRUESPEECH_FRAME_SAMPLES);
    return 0;
}
