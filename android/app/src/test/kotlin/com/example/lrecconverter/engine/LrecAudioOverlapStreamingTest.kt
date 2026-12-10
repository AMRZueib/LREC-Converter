package com.example.lrecconverter.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LrecAudioOverlapStreamingTest {

    private companion object {
        const val SAMPLES_PER_BLOCK = 240
        const val BLOCKS_PER_CANDIDATE = 8
        const val SAMPLES_PER_CANDIDATE = SAMPLES_PER_BLOCK * BLOCKS_PER_CANDIDATE // 1920
        const val AUDIO_CHANNEL = 2
        const val AUDIO_SUBTYPE = 0x8004
    }

    private fun syntheticAudioPacket(
        index: Int,
        byteOffset: Long,
        timestampMs: Long,
        markerByte: Byte = index.toByte(),
    ): LrecPacket {
        val payload = ByteArray(293)
        payload[16] = 16
        payload[17] = 4
        payload[18] = markerByte
        return LrecPacket(
            index = index,
            byteOffset = byteOffset,
            timestampMs = timestampMs,
            channel = AUDIO_CHANNEL,
            subtype = AUDIO_SUBTYPE,
            payload = payload,
        )
    }

    private class StatefulRecordingDecoder : CandidateBlockDecoder {
        val observedCalls = mutableListOf<Pair<Long, Int>>()
        var stateCounter = 0
            private set

        override fun decodeBlock(block: ByteArray, metadata: CandidateBlockMetadata): ShortArray {
            observedCalls.add(metadata.candidateIndex to metadata.blockIndex)
            stateCounter += 1
            val baseValue = (metadata.candidateIndex.toInt() + 1) * 100 + metadata.blockIndex
            return ShortArray(SAMPLES_PER_BLOCK) { sampleIdx ->
                (baseValue + (sampleIdx % 10)).toShort()
            }
        }

        override fun close() {
            // no-op
        }
    }

    @Test
    fun partialOverlapInTrimLaterModeEmitsOnlyUncoveredSuffixAndPreservesEarlierSamples() {
        val clock = LrecTimelineClock(originMs = 1000L)
        val config = LrecAudioTimelineConfig(
            clock = clock,
            timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
            overlapPolicy = AudioOverlapPolicy.TRIM_LATER,
        )
        // Packet 0: 1000ms -> [0, 1920)
        // Packet 1: 1120ms -> [960, 2880) -> overlaps 960 samples, emits [1920, 2880)
        val packets = sequenceOf(
            syntheticAudioPacket(index = 0, byteOffset = 100L, timestampMs = 1000L),
            syntheticAudioPacket(index = 1, byteOffset = 400L, timestampMs = 1120L),
        )
        val decoder = StatefulRecordingDecoder()
        val chunks = mutableListOf<LrecAudioChunk>()

        val summary = LrecAudioTimeline.stream(packets, config, decoder) { chunk ->
            chunks.add(chunk)
        }

        assertEquals(2, chunks.size)
        assertEquals(0L, chunks[0].startSample)
        assertEquals(SAMPLES_PER_CANDIDATE, chunks[0].samples.size)
        assertFalse(chunks[0].isSilence)
        assertEquals(100L, chunks[0].sourcePacketByteOffset)

        assertEquals(1920L, chunks[1].startSample)
        assertEquals(960, chunks[1].samples.size)
        assertFalse(chunks[1].isSilence)
        assertEquals(400L, chunks[1].sourcePacketByteOffset)

        // Verify suffix matches the second half of candidate 1's decoded blocks (blocks 4..7)
        val expectedBlock4Sample0 = ((1 + 1) * 100 + 4).toShort()
        assertEquals(expectedBlock4Sample0, chunks[1].samples[0])

        assertEquals(3840L, summary.decodedAudioSamples)
        assertEquals(0L, summary.silenceSamples)
        assertEquals(960L, summary.trimmedOverlapSamples)
        assertEquals(2880L, summary.totalSamples)
        assertEquals(
            summary.totalSamples,
            summary.decodedAudioSamples + summary.silenceSamples - summary.trimmedOverlapSamples,
        )
    }

    @Test
    fun equalTimestampFullyCoveredCandidateDecodesAllBlocksButEmitsNothing() {
        val clock = LrecTimelineClock(originMs = 1000L)
        val config = LrecAudioTimelineConfig(
            clock = clock,
            timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
            overlapPolicy = AudioOverlapPolicy.TRIM_LATER,
        )
        // Packet 0: 1000ms -> [0, 1920)
        // Packet 1: 1000ms -> [0, 1920) -> fully covered
        // Packet 2: 1240ms -> [1920, 3840) -> non-overlapping, starts at original 1920
        val packets = sequenceOf(
            syntheticAudioPacket(index = 0, byteOffset = 100L, timestampMs = 1000L),
            syntheticAudioPacket(index = 1, byteOffset = 400L, timestampMs = 1000L),
            syntheticAudioPacket(index = 2, byteOffset = 700L, timestampMs = 1240L),
        )
        val decoder = StatefulRecordingDecoder()
        val chunks = mutableListOf<LrecAudioChunk>()

        val summary = LrecAudioTimeline.stream(packets, config, decoder) { chunk ->
            chunks.add(chunk)
        }

        // All 3 candidates * 8 blocks = 24 stateful decode calls in exact order
        assertEquals(24, decoder.stateCounter)
        val candidate1Blocks = decoder.observedCalls.filter { it.first == 1L }.map { it.second }
        assertEquals((0 until BLOCKS_PER_CANDIDATE).toList(), candidate1Blocks)

        // Only packet 0 and packet 2 emit chunks
        assertEquals(2, chunks.size)
        assertEquals(0L, chunks[0].startSample)
        assertEquals(100L, chunks[0].sourcePacketByteOffset)
        assertEquals(1920L, chunks[1].startSample)
        assertEquals(700L, chunks[1].sourcePacketByteOffset)

        assertEquals(5760L, summary.decodedAudioSamples)
        assertEquals(0L, summary.silenceSamples)
        assertEquals(1920L, summary.trimmedOverlapSamples)
        assertEquals(3840L, summary.totalSamples)
        assertEquals(
            summary.totalSamples,
            summary.decodedAudioSamples + summary.silenceSamples - summary.trimmedOverlapSamples,
        )
    }

    @Test
    fun gapAfterOverlapEmitsSilenceAndResumesAtOriginalMappedPosition() {
        val clock = LrecTimelineClock(originMs = 1000L)
        val config = LrecAudioTimelineConfig(
            clock = clock,
            timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
            overlapPolicy = AudioOverlapPolicy.TRIM_LATER,
        )
        // Packet 0: 1000ms -> [0, 1920)
        // Packet 1: 1120ms -> [960, 2880) -> trimmed to [1920, 2880)
        // Packet 2: 1480ms -> [3840, 5760) -> gap of 960 samples [2880, 3840)
        val packets = sequenceOf(
            syntheticAudioPacket(index = 0, byteOffset = 100L, timestampMs = 1000L),
            syntheticAudioPacket(index = 1, byteOffset = 400L, timestampMs = 1120L),
            syntheticAudioPacket(index = 2, byteOffset = 700L, timestampMs = 1480L),
        )
        val decoder = StatefulRecordingDecoder()
        val chunks = mutableListOf<LrecAudioChunk>()

        val summary = LrecAudioTimeline.stream(packets, config, decoder) { chunk ->
            chunks.add(chunk)
        }

        assertEquals(4, chunks.size)
        assertFalse(chunks[0].isSilence)
        assertFalse(chunks[1].isSilence)
        assertTrue(chunks[2].isSilence)
        assertEquals(2880L, chunks[2].startSample)
        assertEquals(960, chunks[2].samples.size)
        assertArrayEquals(ShortArray(960) { 0 }, chunks[2].samples)

        assertFalse(chunks[3].isSilence)
        assertEquals(3840L, chunks[3].startSample)
        assertEquals(1920, chunks[3].samples.size)

        assertEquals(5760L, summary.decodedAudioSamples)
        assertEquals(960L, summary.silenceSamples)
        assertEquals(960L, summary.trimmedOverlapSamples)
        assertEquals(5760L, summary.totalSamples)
        assertEquals(
            summary.totalSamples,
            summary.decodedAudioSamples + summary.silenceSamples - summary.trimmedOverlapSamples,
        )
    }

    @Test
    fun strictDefaultPolicyRejectsOverlappingTimestampsWithPacketByteOffset() {
        val clock = LrecTimelineClock(originMs = 1000L)
        val config = LrecAudioTimelineConfig(
            clock = clock,
            timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
            // default overlapPolicy = AudioOverlapPolicy.STRICT
        )
        val packets = sequenceOf(
            syntheticAudioPacket(index = 0, byteOffset = 100L, timestampMs = 1000L),
            syntheticAudioPacket(index = 1, byteOffset = 400L, timestampMs = 1120L),
        )
        val decoder = StatefulRecordingDecoder()

        try {
            LrecAudioTimeline.stream(packets, config, decoder) {}
            fail("Expected LrecException in STRICT mode for overlapping timestamp")
        } catch (ex: LrecException) {
            assertEquals(400L, ex.byteOffset)
        }
    }

    @Test
    fun trimLaterModeStillRejectsStrictTimestampRegression() {
        val clock = LrecTimelineClock(originMs = 1000L)
        val config = LrecAudioTimelineConfig(
            clock = clock,
            timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
            overlapPolicy = AudioOverlapPolicy.TRIM_LATER,
        )
        // Packet 0: 1240ms
        // Packet 1: 1120ms -> raw start regresses (< 1240ms)
        val packets = sequenceOf(
            syntheticAudioPacket(index = 0, byteOffset = 100L, timestampMs = 1240L),
            syntheticAudioPacket(index = 1, byteOffset = 400L, timestampMs = 1120L),
        )
        val decoder = StatefulRecordingDecoder()

        try {
            LrecAudioTimeline.stream(packets, config, decoder) {}
            fail("Expected LrecException for raw timestamp regression in TRIM_LATER mode")
        } catch (ex: LrecException) {
            assertEquals(400L, ex.byteOffset)
        }
    }
}

