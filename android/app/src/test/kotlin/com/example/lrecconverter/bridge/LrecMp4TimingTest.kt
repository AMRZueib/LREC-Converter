package com.example.lrecconverter.bridge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class LrecMp4TimingTest {

    @Test
    fun upsampler_zeroLength_returnsEmptyAndPreservesContinuity() {
        val upsampler = LrecMp4PcmUpsampler()
        val input = shortArrayOf(0, 300, 600)

        val first = upsampler.upsample(input, offset = 0, length = 1, ptsUs = 1_000L)
        val empty = upsampler.upsample(input, offset = 1, length = 0, ptsUs = 1_125L)
        val rest = upsampler.upsample(input, offset = 1, length = 2, ptsUs = 1_125L)

        assertEquals(0, empty.size)
        assertArrayEquals(shortArrayOf(0, 0, 0), first)
        assertArrayEquals(shortArrayOf(100, 200, 300, 400, 500, 600), rest)
    }

    @Test
    fun upsampler_arbitraryContiguousPartitions_areBitIdentical() {
        val totalSamples = 513
        val source = ShortArray(totalSamples) { i ->
            ((i * 137) % 10000 - 5000).toShort()
        }

        val singleShot = LrecMp4PcmUpsampler()
        val expected = singleShot.upsample(source, offset = 0, length = totalSamples, ptsUs = 0L)

        val partitioned = LrecMp4PcmUpsampler()
        val chunkSizes = intArrayOf(1, 2, 7, 13, 64, 128, 250, 48)
        val actual = ShortArray(totalSamples * 3)
        var offset = 0
        var chunkIdx = 0
        while (offset < totalSamples) {
            val len = minOf(chunkSizes[chunkIdx % chunkSizes.size], totalSamples - offset)
            val ptsUs = offset.toLong() * 125L
            val out = partitioned.upsample(source, offset = offset, length = len, ptsUs = ptsUs)
            System.arraycopy(out, 0, actual, offset * 3, out.size)
            offset += len
            chunkIdx++
        }

        assertArrayEquals(expected, actual)
    }

    @Test
    fun upsampler_discontinuity_resetsPreviousSampleState() {
        val upsampler = LrecMp4PcmUpsampler()
        val chunk1 = shortArrayOf(0, 300)
        val chunk2 = shortArrayOf(900, 1200)

        upsampler.upsample(chunk1, offset = 0, length = 2, ptsUs = 0L)
        // Expected next PTS is 250L; pass 500L to trigger discontinuity reset.
        val out2 = upsampler.upsample(chunk2, offset = 0, length = 2, ptsUs = 500L)

        // First sample after reset uses itself as previous: (900, 900, 900), then (1000, 1100, 1200).
        assertArrayEquals(shortArrayOf(900, 900, 900, 1000, 1100, 1200), out2)
    }

    @Test
    fun upsampler_arithmeticExtrema_andMaxLength8192_doNotOverflow() {
        val upsampler = LrecMp4PcmUpsampler()
        val extrema = shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE, Short.MIN_VALUE)
        val out = upsampler.upsample(extrema, offset = 0, length = extrema.size, ptsUs = 0L)

        assertEquals(9, out.size)
        assertEquals(Short.MIN_VALUE, out[0])
        assertEquals(Short.MIN_VALUE, out[1])
        assertEquals(Short.MIN_VALUE, out[2])
        assertEquals(Short.MAX_VALUE, out[5])
        assertEquals(Short.MIN_VALUE, out[8])

        val maxBatch = ShortArray(LrecMp4PcmUpsampler.MAX_INPUT_SAMPLES) { 42 }
        val maxOut = upsampler.upsample(
            maxBatch,
            offset = 0,
            length = LrecMp4PcmUpsampler.MAX_INPUT_SAMPLES,
            ptsUs = Long.MAX_VALUE - 100L, // Triggers PTS overflow guard safely
        )
        assertEquals(LrecMp4PcmUpsampler.MAX_INPUT_SAMPLES * 3, maxOut.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun upsampler_lengthAbove8192_throws() {
        val upsampler = LrecMp4PcmUpsampler()
        val tooLarge = ShortArray(LrecMp4PcmUpsampler.MAX_INPUT_SAMPLES + 1)
        upsampler.upsample(tooLarge, offset = 0, length = tooLarge.size, ptsUs = 0L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun upsampler_negativeOffset_throws() {
        val upsampler = LrecMp4PcmUpsampler()
        upsampler.upsample(ShortArray(4), offset = -1, length = 2, ptsUs = 0L)
    }

    @Test
    fun endTime_nullOrUnvalidatedTimestamp_returnsMeasuredMediaEnd() {
        val mediaEndUs = 5_000_000L
        assertEquals(
            mediaEndUs,
            LrecMp4EndTime.computeEndPtsUs(
                measuredMediaEndUs = mediaEndUs,
                lastAbsolutePacketTimestampMs = null,
                originMs = 1_000L,
                includeAudio = true,
            ),
        )
        assertEquals(
            mediaEndUs,
            LrecMp4EndTime.computeEndPtsUs(
                measuredMediaEndUs = mediaEndUs,
                lastAbsolutePacketTimestampMs = 500L, // Before origin
                originMs = 1_000L,
                includeAudio = true,
            ),
        )
    }

    @Test
    fun endTime_mediaReachesOrExceedsContainerEnd_noExtraHold() {
        val mediaEndUs = 10_000_000L
        val endUs = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = mediaEndUs,
            lastAbsolutePacketTimestampMs = 11_000L, // 10_000 ms relative == 10_000_000 us
            originMs = 1_000L,
            includeAudio = true,
        )
        assertEquals(mediaEndUs, endUs)
    }

    @Test
    fun endTime_genuinelyLaterContainerEnd_adds240msHoldOnlyWhenAudioEnabled() {
        val mediaEndUs = 10_000_000L
        val originMs = 1_000L
        val lastPacketMs = 12_000L // 11_000_000 us relative

        val audioEnabledEnd = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = mediaEndUs,
            lastAbsolutePacketTimestampMs = lastPacketMs,
            originMs = originMs,
            includeAudio = true,
        )
        assertEquals(11_240_000L, audioEnabledEnd)

        val videoOnlyEnd = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = mediaEndUs,
            lastAbsolutePacketTimestampMs = lastPacketMs,
            originMs = originMs,
            includeAudio = false,
        )
        assertEquals(11_000_000L, videoOnlyEnd)
    }

    @Test
    fun endTime_implausiblyLargeTail_isIgnored() {
        val mediaEndUs = 10_000_000L
        val originMs = 1_000L

        // Gap > 10 minutes
        val largeGapEnd = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = mediaEndUs,
            lastAbsolutePacketTimestampMs = originMs + 10_000L + 600_001L,
            originMs = originMs,
            includeAudio = true,
        )
        assertEquals(mediaEndUs, largeGapEnd)

        // Relative timeline > 4 hours
        val overFourHoursEnd = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = mediaEndUs,
            lastAbsolutePacketTimestampMs = originMs + (4L * 60L * 60L * 1_000L) + 1L,
            originMs = originMs,
            includeAudio = true,
        )
        assertEquals(mediaEndUs, overFourHoursEnd)
    }

    @Test
    fun endTime_finalHoldExceedingLimit_isBoundedToLimit() {
        val fourHoursMs = 4L * 60L * 60L * 1_000L
        val originMs = 1_000L
        val mediaEndUs = (fourHoursMs - 200L) * 1_000L
        val lastPacketMs = originMs + fourHoursMs - 100L // 100 ms before 4h limit

        val boundedEnd = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = mediaEndUs,
            lastAbsolutePacketTimestampMs = lastPacketMs,
            originMs = originMs,
            includeAudio = true,
        )
        assertEquals(LrecMp4EndTime.MAX_RELATIVE_TIMELINE_US, boundedEnd)
    }

    @Test
    fun endTime_negativeOriginOverflow_isHandledSafely() {
        val mediaEndUs = 1_000_000L
        val endUs = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = mediaEndUs,
            lastAbsolutePacketTimestampMs = Long.MAX_VALUE,
            originMs = -10L,
            includeAudio = true,
        )
        assertEquals(mediaEndUs, endUs)
    }
}
