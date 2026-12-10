package com.example.lrecconverter.bridge

/**
 * Stateful, bounded 3x causal linear upsampler from 8 kHz mono PCM16 to 24 kHz mono PCM16
 * for LREC MP4 AAC encoding.
 *
 * Reduces time-domain AAC-LC priming (2 x 1024-sample access units) from ~256 ms at 8 kHz
 * to ~85.33 ms at 24 kHz without altering stream clocks, chunk PTS values, or speech content.
 */
class LrecMp4PcmUpsampler {

    private var hasPrevious = false
    private var previousSample = 0
    private var expectedNextPtsUs = 0L

    /**
     * Upsamples a contiguous slice of 8 kHz mono PCM16 samples by 3x to 24 kHz.
     *
     * Causal linear interpolation from previous to current sample with relative weights
     * 1/3, 2/3, 1. Initial previous sample equals the first input sample; state resets
     * automatically on PTS discontinuity.
     *
     * @param pcmMono Source 8 kHz mono PCM16 buffer.
     * @param offset Start index in [pcmMono].
     * @param length Number of input samples to process (0..[MAX_INPUT_SAMPLES]).
     * @param ptsUs Presentation timestamp of the first sample in this slice, in microseconds.
     * @return Newly allocated [ShortArray] of size `length * 3`.
     */
    fun upsample(
        pcmMono: ShortArray,
        offset: Int,
        length: Int,
        ptsUs: Long,
    ): ShortArray {
        require(offset >= 0) { "offset must be non-negative: $offset" }
        require(length >= 0) { "length must be non-negative: $length" }
        require(length <= MAX_INPUT_SAMPLES) {
            "length ($length) exceeds MAX_INPUT_SAMPLES ($MAX_INPUT_SAMPLES)"
        }
        require(offset <= pcmMono.size - length) {
            "offset ($offset) + length ($length) exceeds array size (${pcmMono.size})"
        }

        if (length == 0) {
            return ShortArray(0)
        }

        val firstSample = pcmMono[offset].toInt()
        if (!hasPrevious || ptsUs != expectedNextPtsUs) {
            previousSample = firstSample
            hasPrevious = true
        }

        val output = ShortArray(length * UPSAMPLE_FACTOR)
        var prev = previousSample
        for (i in 0 until length) {
            val curr = pcmMono[offset + i].toInt()
            val diff = curr - prev
            val outIdx = i * UPSAMPLE_FACTOR
            output[outIdx] = (prev + diff / 3).toShort()
            output[outIdx + 1] = (prev + (diff * 2) / 3).toShort()
            output[outIdx + 2] = curr.toShort()
            prev = curr
        }
        previousSample = prev

        val chunkDurationUs = length.toLong() * INPUT_SAMPLE_DURATION_US
        if (ptsUs <= Long.MAX_VALUE - chunkDurationUs) {
            expectedNextPtsUs = ptsUs + chunkDurationUs
        } else {
            // Overflow guard: cannot represent next contiguous PTS in Long.
            hasPrevious = false
            expectedNextPtsUs = 0L
        }

        return output
    }

    companion object {
        const val INPUT_SAMPLE_RATE_HZ = 8000
        const val OUTPUT_SAMPLE_RATE_HZ = 24000
        const val UPSAMPLE_FACTOR = 3
        const val MAX_INPUT_SAMPLES = 8192
        const val INPUT_SAMPLE_DURATION_US = 125L
    }
}

/**
 * Pure helper for computing the bounded MP4 end timestamp in microseconds.
 *
 * Preserves trailing container extent when a genuinely later packet timestamp exists,
 * and applies a nominal 240 ms final held video interval when audio is enabled,
 * subject to the 4-hour relative timeline and 10-minute gap bounds.
 */
object LrecMp4EndTime {

    const val MAX_RELATIVE_TIMELINE_US = 4L * 60L * 60L * 1_000_000L
    const val MAX_GAP_US = 10L * 60L * 1_000_000L
    const val NOMINAL_FINAL_HOLD_US = 240_000L
    private const val UNMARKED_END_HOLD_US = 2_000_000L
    private const val MAX_RELATIVE_TIMELINE_MS = MAX_RELATIVE_TIMELINE_US / 1_000L

    /**
     * Computes the final MP4 end timestamp in microseconds.
     *
     * @param measuredMediaEndUs `max(lastMappedVideoPtsUs, consumedAudioExtentUs)`.
     * @param lastAbsolutePacketTimestampMs Nullable `inspection.maxTimestampMs`.
     * @param originMs `anchor.originMs` in milliseconds.
     * @param includeAudio Whether audio is enabled in the output MP4.
     * @return Bounded end timestamp in microseconds for `mp4Encoder.finish(endPtsUs)`.
     */
    fun computeEndPtsUs(
        measuredMediaEndUs: Long,
        lastAbsolutePacketTimestampMs: Long?,
        originMs: Long,
        includeAudio: Boolean,
        latestPacketIsMedia: Boolean = false,
    ): Long {
        val safeMediaEndUs = measuredMediaEndUs.coerceAtLeast(0L)
        if (lastAbsolutePacketTimestampMs == null) {
            return safeMediaEndUs
        }

        if (lastAbsolutePacketTimestampMs <= originMs) {
            return safeMediaEndUs
        }

        // Overflow guard for (lastAbsolutePacketTimestampMs - originMs).
        if (originMs < 0L && lastAbsolutePacketTimestampMs > Long.MAX_VALUE + originMs) {
            return safeMediaEndUs
        }

        val relativeMs = lastAbsolutePacketTimestampMs - originMs
        if (relativeMs > MAX_RELATIVE_TIMELINE_MS) {
            return safeMediaEndUs
        }

        val containerEndUs = relativeMs * 1_000L
        if (containerEndUs <= safeMediaEndUs) {
            // An audio-enabled stream ending on media has no separate closing interval.
            return if (includeAudio && latestPacketIsMedia && safeMediaEndUs < MAX_RELATIVE_TIMELINE_US) {
                minOf(safeMediaEndUs + UNMARKED_END_HOLD_US, MAX_RELATIVE_TIMELINE_US)
            } else {
                safeMediaEndUs
            }
        }

        val gapUs = containerEndUs - safeMediaEndUs
        if (gapUs > MAX_GAP_US) {
            return safeMediaEndUs
        }

        if (!includeAudio) {
            return containerEndUs
        }

        val holdUs = minOf(NOMINAL_FINAL_HOLD_US, MAX_RELATIVE_TIMELINE_US - containerEndUs, MAX_GAP_US - gapUs)
        return containerEndUs + holdUs
    }
}
