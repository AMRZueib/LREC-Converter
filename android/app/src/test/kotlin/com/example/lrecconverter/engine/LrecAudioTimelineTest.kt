package com.example.lrecconverter.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LrecAudioTimelineTest {

    private companion object {
        const val TEST_AUDIO_CHANNEL = 2
        const val TEST_AUDIO_SUBTYPE = 0x8004
        const val TEST_MARKER_0: Byte = 0x10
        const val TEST_MARKER_1: Byte = 0x04
        const val TEST_BYTES_FROM_MARKER_TO_END = 277
        const val TEST_MARKER_TO_AUDIO_OFFSET = 21
    }

    /**
     * Test-only deterministic, stateful synthetic block decoder.
     * Does not model or substitute for production TrueSpeech decoding.
     */
    private inner class SyntheticDeterministicDecoder(
        private val badSizeAtBlockCall: Int? = null,
        private val badSizeCount: Int = LrecAudioFormat.SAMPLES_PER_BLOCK - 1,
        private val onBlockCall: ((Int) -> Unit)? = null
    ) : CandidateBlockDecoder {
        var blockCalls: Int = 0
            private set
        var closed: Boolean = false
            private set

        override fun decodeBlock(block: ByteArray, metadata: CandidateBlockMetadata): ShortArray {
            assertEquals(LrecAudioFormat.BLOCK_BYTES, block.size)
            val callIndex = blockCalls++
            onBlockCall?.invoke(callIndex)
            if (badSizeAtBlockCall != null && callIndex == badSizeAtBlockCall) {
                return ShortArray(badSizeCount) { 7 }
            }
            return expectedPcmForBlock(
                block = block,
                blockCallIndex = callIndex,
                blockIndex = metadata.blockIndex
            )
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun candidateVsNonCandidateAndControlPackets() {
        val candidateMinOffset = makeCandidatePacket(
            index = 0,
            timestampMs = 1000L,
            prefixLen = 16,
            seed = 1,
            byteOffset = 100L
        )
        val candidateLargerOffset = makeCandidatePacket(
            index = 1,
            timestampMs = 1240L,
            prefixLen = 24,
            seed = 2,
            byteOffset = 500L
        )
        val wrongChannel = makePacket(
            index = 2,
            byteOffset = 200L,
            timestampMs = 1050L,
            channel = 1,
            subtype = TEST_AUDIO_SUBTYPE,
            payload = candidateMinOffset.payload.copyOf()
        )
        val wrongSubtype = makePacket(
            index = 3,
            byteOffset = 300L,
            timestampMs = 1100L,
            channel = TEST_AUDIO_CHANNEL,
            subtype = 0x8003,
            payload = candidateMinOffset.payload.copyOf()
        )
        val controlPacket = makePacket(
            index = 4,
            byteOffset = 350L,
            timestampMs = 1150L,
            channel = TEST_AUDIO_CHANNEL,
            subtype = 0x0001,
            payload = ByteArray(32) { 0x55 }
        )
        val markerTooEarly = makePacket(
            index = 5,
            byteOffset = 400L,
            timestampMs = 1200L,
            channel = TEST_AUDIO_CHANNEL,
            subtype = TEST_AUDIO_SUBTYPE,
            payload = ByteArray(292).apply {
                this[15] = TEST_MARKER_0
                this[16] = TEST_MARKER_1
            }
        )
        val wrongRemaining = makePacket(
            index = 6,
            byteOffset = 450L,
            timestampMs = 1210L,
            channel = TEST_AUDIO_CHANNEL,
            subtype = TEST_AUDIO_SUBTYPE,
            payload = ByteArray(295).apply {
                this[16] = TEST_MARKER_0
                this[17] = TEST_MARKER_1
            }
        )

        val extractedMin = LrecAudioTimeline.extractCandidateAudio(candidateMinOffset)
        assertNotNull(extractedMin)
        assertEquals(LrecAudioFormat.CANDIDATE_AUDIO_BYTES, extractedMin!!.size)
        assertArrayEquals(
            candidateMinOffset.payload.copyOfRange(37, 293),
            extractedMin
        )

        val extractedLarge = LrecAudioTimeline.extractCandidateAudio(candidateLargerOffset)
        assertNotNull(extractedLarge)
        assertArrayEquals(
            candidateLargerOffset.payload.copyOfRange(45, 301),
            extractedLarge
        )

        assertNull(LrecAudioTimeline.extractCandidateAudio(wrongChannel))
        assertNull(LrecAudioTimeline.extractCandidateAudio(wrongSubtype))
        assertNull(LrecAudioTimeline.extractCandidateAudio(controlPacket))
        assertNull(LrecAudioTimeline.extractCandidateAudio(markerTooEarly))
        assertNull(LrecAudioTimeline.extractCandidateAudio(wrongRemaining))

        val decoder = SyntheticDeterministicDecoder()
        val emitted = mutableListOf<LrecAudioChunk>()
        val summary = LrecAudioTimeline.stream(
            packets = sequenceOf(
                wrongChannel,
                candidateMinOffset,
                wrongSubtype,
                controlPacket,
                markerTooEarly,
                wrongRemaining,
                candidateLargerOffset
            ),
            config = LrecAudioTimelineConfig(
                clock = LrecTimelineClock(originMs = 1000L),
                timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE
            ),
            decoder = decoder,
            onChunk = { emitted.add(it) }
        )

        assertFalse(decoder.closed)
        assertEquals(16, decoder.blockCalls)
        assertEquals(7L, summary.totalPackets)
        assertEquals(2L, summary.candidatePacketCount)
        assertEquals(5L, summary.nonCandidatePacketCount)
        assertEquals(3840L, summary.decodedAudioSamples)
        assertEquals(0L, summary.silenceSamples)
        assertEquals(2, emitted.size)
    }

    @Test
    fun syntheticSignalIdentityAndPreservedLeadingAndInternalSilence() {
        val earlyControl = makePacket(
            index = 0,
            byteOffset = 10L,
            timestampMs = 500L,
            channel = TEST_AUDIO_CHANNEL,
            subtype = 0x0001,
            payload = ByteArray(16)
        )
        val cand1 = makeCandidatePacket(index = 1, timestampMs = 1100L, prefixLen = 16, seed = 10, byteOffset = 100L)
        val midControl = makePacket(
            index = 2,
            byteOffset = 500L,
            timestampMs = 1400L,
            channel = 1,
            subtype = 0x0002,
            payload = ByteArray(20)
        )
        val cand2 = makeCandidatePacket(index = 3, timestampMs = 1640L, prefixLen = 20, seed = 25, byteOffset = 900L)

        val decoder = SyntheticDeterministicDecoder()
        val chunks = mutableListOf<LrecAudioChunk>()
        val summary = LrecAudioTimeline.stream(
            packets = sequenceOf(earlyControl, cand1, midControl, cand2),
            config = LrecAudioTimelineConfig(
                clock = LrecTimelineClock(originMs = 1000L),
                timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                limits = LrecAudioResourceLimits(maxSilenceChunkSamples = 350)
            ),
            decoder = decoder,
            onChunk = { chunks.add(it) }
        )

        // Leading gap: 100 ms = 800 samples -> 350 + 350 + 100
        // Candidate 1: [800, 2720) = 1920 samples
        // Internal gap: 300 ms = 2400 samples -> 6 * 350 + 300
        // Candidate 2: [5120, 7040) = 1920 samples
        assertEquals(7040L, summary.totalSamples)
        assertEquals(3840L, summary.decodedAudioSamples)
        assertEquals(3200L, summary.silenceSamples)
        assertEquals(800L, summary.firstCandidateStartSample)
        assertEquals(7040L, summary.lastAudioEndSample)
        assertEquals(7040L, summary.timelineEndSample)
        assertTrue(summary.hasAudio)

        var expectedCursor = 0L
        for (chunk in chunks) {
            assertEquals(expectedCursor, chunk.startSample)
            if (chunk.isSilence) {
                assertTrue(chunk.sampleCount in 1..350)
            } else {
                assertEquals(LrecAudioFormat.SAMPLES_PER_CANDIDATE, chunk.sampleCount)
            }
            expectedCursor = chunk.endSample
        }
        assertEquals(7040L, expectedCursor)

        val combined = ShortArray(7040)
        for (chunk in chunks) {
            chunk.samples.copyInto(combined, destinationOffset = chunk.startSample.toInt())
        }

        val expected = ShortArray(7040)
        expectedCandidatePcm(cand1, startBlockCallIndex = 0).copyInto(expected, destinationOffset = 800)
        expectedCandidatePcm(cand2, startBlockCallIndex = 8).copyInto(expected, destinationOffset = 5120)
        assertArrayEquals(expected, combined)
    }

    @Test
    fun startAndEndAnchorEquivalenceAndInvalidEndAnchor() {
        val cand1Payload = makeCandidatePayload(prefixLen = 16, seed = 33)
        val cand2Payload = makeCandidatePayload(prefixLen = 18, seed = 44)

        val startPackets = sequenceOf(
            makePacket(0, 100L, 2100L, TEST_AUDIO_CHANNEL, TEST_AUDIO_SUBTYPE, cand1Payload.copyOf()),
            makePacket(1, 500L, 2640L, TEST_AUDIO_CHANNEL, TEST_AUDIO_SUBTYPE, cand2Payload.copyOf())
        )
        val endPackets = sequenceOf(
            makePacket(0, 100L, 2340L, TEST_AUDIO_CHANNEL, TEST_AUDIO_SUBTYPE, cand1Payload.copyOf()),
            makePacket(1, 500L, 2880L, TEST_AUDIO_CHANNEL, TEST_AUDIO_SUBTYPE, cand2Payload.copyOf())
        )

        val clock = LrecTimelineClock(originMs = 2000L)
        val limits = LrecAudioResourceLimits(maxSilenceChunkSamples = 500)

        val startChunks = mutableListOf<LrecAudioChunk>()
        val startSummary = LrecAudioTimeline.stream(
            packets = startPackets,
            config = LrecAudioTimelineConfig(
                clock = clock,
                timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                recordingEndMs = 3000L,
                limits = limits
            ),
            decoder = SyntheticDeterministicDecoder(),
            onChunk = { startChunks.add(it) }
        )

        val endChunks = mutableListOf<LrecAudioChunk>()
        val endSummary = LrecAudioTimeline.stream(
            packets = endPackets,
            config = LrecAudioTimelineConfig(
                clock = clock,
                timestampAnchor = AudioTimestampAnchor.END_OF_CANDIDATE,
                recordingEndMs = 3000L,
                limits = limits
            ),
            decoder = SyntheticDeterministicDecoder(),
            onChunk = { endChunks.add(it) }
        )

        assertEquals(startChunks.size, endChunks.size)
        for (i in startChunks.indices) {
            val expectedChunk = startChunks[i]
            val actualChunk = endChunks[i]
            assertEquals(expectedChunk.startSample, actualChunk.startSample)
            assertEquals(expectedChunk.isSilence, actualChunk.isSilence)
            assertEquals(expectedChunk.sourcePacketByteOffset, actualChunk.sourcePacketByteOffset)
            assertArrayEquals(expectedChunk.samples, actualChunk.samples)
        }
        assertEquals(startSummary.totalSamples, endSummary.totalSamples)
        assertEquals(startSummary.decodedAudioSamples, endSummary.decodedAudioSamples)
        assertEquals(startSummary.silenceSamples, endSummary.silenceSamples)
        assertEquals(startSummary.firstCandidateStartSample, endSummary.firstCandidateStartSample)
        assertEquals(startSummary.lastAudioEndSample, endSummary.lastAudioEndSample)
        assertEquals(startSummary.timelineEndSample, endSummary.timelineEndSample)

        val invalidEndPacket = makeCandidatePacket(
            index = 0,
            timestampMs = 2239L,
            prefixLen = 16,
            seed = 1,
            byteOffset = 777L
        )
        val ex = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(invalidEndPacket),
                config = LrecAudioTimelineConfig(
                    clock = clock,
                    timestampAnchor = AudioTimestampAnchor.END_OF_CANDIDATE
                ),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, ex.code)
        assertEquals(777L, ex.byteOffset)
    }

    @Test
    fun fixed8000HzClockSharedBetweenScreenAndAudio() {
        val sharedClock = LrecTimelineClock(originMs = 5000L)
        assertEquals(LrecAudioFormat.SAMPLE_RATE_HZ, sharedClock.sampleRateHz)
        assertEquals(8000, sharedClock.sampleRateHz)

        val screen0 = makePacket(0, 0L, 5000L, 1, 0x0010, ByteArray(8))
        val screen1 = makePacket(1, 64L, 5125L, 1, 0x0010, ByteArray(8))
        val screen2 = makePacket(2, 128L, 5240L, 1, 0x0010, ByteArray(8))
        val audioAtScreen2 = makeCandidatePacket(index = 3, timestampMs = 5240L, prefixLen = 16, seed = 7, byteOffset = 256L)
        val screenAtAudioEnd = makePacket(4, 512L, 5480L, 1, 0x0010, ByteArray(8))

        val pos0 = sharedClock.mapScreenPacket(screen0)
        val pos1 = sharedClock.mapScreenPacket(screen1)
        val pos2 = sharedClock.mapScreenPacket(screen2)
        val posEnd = sharedClock.mapScreenPacket(screenAtAudioEnd)

        assertEquals(0L, pos0.offsetMs)
        assertEquals(0L, pos0.samplePosition)
        assertEquals(125L, pos1.offsetMs)
        assertEquals(125_000L, pos1.offsetUs)
        assertEquals(1000L, pos1.samplePosition)
        assertEquals(240L, pos2.offsetMs)
        assertEquals(1920L, pos2.samplePosition)
        assertEquals(480L, posEnd.offsetMs)
        assertEquals(3840L, posEnd.samplePosition)

        val chunks = mutableListOf<LrecAudioChunk>()
        val summary = LrecAudioTimeline.stream(
            packets = sequenceOf(screen0, screen1, screen2, audioAtScreen2, screenAtAudioEnd),
            config = LrecAudioTimelineConfig(
                clock = sharedClock,
                timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE
            ),
            decoder = SyntheticDeterministicDecoder(),
            onChunk = { chunks.add(it) }
        )

        assertEquals(pos2.samplePosition, summary.firstCandidateStartSample)
        assertEquals(posEnd.samplePosition, summary.lastAudioEndSample)
        assertEquals(2, chunks.size)
        assertTrue(chunks[0].isSilence)
        assertEquals(1920, chunks[0].sampleCount)
        assertFalse(chunks[1].isSilence)
        assertEquals(1920L, chunks[1].startSample)
        assertEquals(3840L, chunks[1].endSample)

        val preOriginScreen = makePacket(5, 999L, 4999L, 1, 0x0010, ByteArray(4))
        val ex = expectLrecException { sharedClock.mapScreenPacket(preOriginScreen) }
        assertEquals(LrecErrorCode.CORRUPT_LREC, ex.code)
        assertEquals(999L, ex.byteOffset)
    }

    @Test
    fun overlapBackwardAndPreOriginAudioAreRejected() {
        val clock = LrecTimelineClock(originMs = 1000L)

        // Overlap in START_OF_CANDIDATE: [1000, 1240) followed by 1200
        val overlapEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makeCandidatePacket(0, 1000L, 16, 1, 100L),
                    makeCandidatePacket(1, 1200L, 16, 2, 450L)
                ),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, overlapEx.code)
        assertEquals(450L, overlapEx.byteOffset)

        // Overlap in END_OF_CANDIDATE: [1000, 1240) followed by end=1479 -> [1239, 1479)
        val endOverlapEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makeCandidatePacket(0, 1240L, 16, 1, 100L),
                    makeCandidatePacket(1, 1479L, 16, 2, 460L)
                ),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.END_OF_CANDIDATE),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, endOverlapEx.code)
        assertEquals(460L, endOverlapEx.byteOffset)

        // Backward timing
        val backwardEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makeCandidatePacket(0, 1500L, 16, 1, 100L),
                    makeCandidatePacket(1, 1200L, 16, 2, 470L)
                ),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, backwardEx.code)
        assertEquals(470L, backwardEx.byteOffset)

        // Candidate preceding clock origin
        val preOriginEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(makeCandidatePacket(0, 999L, 16, 1, 480L)),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, preOriginEx.code)
        assertEquals(480L, preOriginEx.byteOffset)

        // Negative packet timestamp
        val negativeEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makePacket(0, 490L, -1L, 1, 0x0001, ByteArray(4))
                ),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, negativeEx.code)
        assertEquals(490L, negativeEx.byteOffset)
    }

    @Test
    fun outOfRangeArithmeticAndConfiguredBoundsAreRejected() {
        val zeroClock = LrecTimelineClock(originMs = 0L)

        val mulOverflowEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(makeCandidatePacket(0, Long.MAX_VALUE, 16, 1, 88L)),
                config = LrecAudioTimelineConfig(zeroClock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.DECODER_LIMIT_EXCEEDED, mulOverflowEx.code)
        assertEquals(88L, mulOverflowEx.byteOffset)

        val nearMaxMs = Long.MAX_VALUE / LrecAudioFormat.SAMPLES_PER_MS
        val usOverflowEx = expectLrecException {
            zeroClock.mapTimestampMs(nearMaxMs)
        }
        assertEquals(LrecErrorCode.DECODER_LIMIT_EXCEEDED, usOverflowEx.code)

        // maxPackets bound
        val maxPacketsEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makePacket(0, 1L, 0L, 1, 1, ByteArray(4)),
                    makePacket(1, 2L, 10L, 1, 1, ByteArray(4)),
                    makePacket(2, 3L, 20L, 1, 1, ByteArray(4))
                ),
                config = LrecAudioTimelineConfig(
                    clock = zeroClock,
                    timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                    limits = LrecAudioResourceLimits(maxPackets = 2L)
                ),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.DECODER_LIMIT_EXCEEDED, maxPacketsEx.code)
        assertEquals(3L, maxPacketsEx.byteOffset)

        // maxCandidatePackets bound
        val maxCandidatesEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makeCandidatePacket(0, 0L, 16, 1, 10L),
                    makeCandidatePacket(1, 240L, 16, 2, 20L)
                ),
                config = LrecAudioTimelineConfig(
                    clock = zeroClock,
                    timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                    limits = LrecAudioResourceLimits(maxCandidatePackets = 1L)
                ),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.DECODER_LIMIT_EXCEEDED, maxCandidatesEx.code)
        assertEquals(20L, maxCandidatesEx.byteOffset)

        // maxGapSamples bound (101 ms = 808 samples > 800)
        val maxGapEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(makeCandidatePacket(0, 101L, 16, 1, 30L)),
                config = LrecAudioTimelineConfig(
                    clock = zeroClock,
                    timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                    limits = LrecAudioResourceLimits(maxGapSamples = 800L)
                ),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.DECODER_LIMIT_EXCEEDED, maxGapEx.code)
        assertEquals(30L, maxGapEx.byteOffset)

        // maxTotalSamples bound (second candidate reaches 3840 > 3000)
        val maxTotalEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makeCandidatePacket(0, 0L, 16, 1, 10L),
                    makeCandidatePacket(1, 240L, 16, 2, 40L)
                ),
                config = LrecAudioTimelineConfig(
                    clock = zeroClock,
                    timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                    limits = LrecAudioResourceLimits(maxTotalSamples = 3000L)
                ),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.DECODER_LIMIT_EXCEEDED, maxTotalEx.code)
        assertEquals(40L, maxTotalEx.byteOffset)
    }

    @Test
    fun cancellationBetweenPacketsDuringBlockDecodingAndBoundedEmissions() {
        val clock = LrecTimelineClock(originMs = 0L)

        // 1. Pre-cancelled
        val preDecoder = SyntheticDeterministicDecoder()
        val preEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(makeCandidatePacket(0, 0L, 16, 1, 10L)),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = preDecoder,
                isCancelled = { true },
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CANCELLED, preEx.code)
        assertEquals(0, preDecoder.blockCalls)

        // 2. Cancelled between packet 1 and packet 2
        var cancelFlag = false
        val betweenPacketsDecoder = SyntheticDeterministicDecoder()
        val emittedBeforeCancel = mutableListOf<LrecAudioChunk>()
        val betweenEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makeCandidatePacket(0, 0L, 16, 1, 10L),
                    makeCandidatePacket(1, 240L, 16, 2, 20L)
                ),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = betweenPacketsDecoder,
                isCancelled = { cancelFlag },
                onChunk = { chunk ->
                    emittedBeforeCancel.add(chunk)
                    cancelFlag = true
                }
            )
        }
        assertEquals(LrecErrorCode.CANCELLED, betweenEx.code)
        assertEquals(20L, betweenEx.byteOffset)
        assertEquals(1, emittedBeforeCancel.size)
        assertEquals(8, betweenPacketsDecoder.blockCalls)

        // 3. Cancelled during candidate block decoding before emitting PCM
        var midBlockCancelled = false
        val midBlockEmitted = mutableListOf<LrecAudioChunk>()
        val midBlockDecoder = SyntheticDeterministicDecoder(
            onBlockCall = { callIndex ->
                if (callIndex == 2) {
                    midBlockCancelled = true
                }
            }
        )
        val midBlockEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(makeCandidatePacket(0, 0L, 16, 1, 55L)),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = midBlockDecoder,
                isCancelled = { midBlockCancelled },
                onChunk = { midBlockEmitted.add(it) }
            )
        }
        assertEquals(LrecErrorCode.CANCELLED, midBlockEx.code)
        assertEquals(55L, midBlockEx.byteOffset)
        assertEquals(3, midBlockDecoder.blockCalls)
        assertTrue(midBlockEmitted.isEmpty())

        // 4. Cancelled mid-gap between bounded silence chunk emissions
        var silenceChunksSeen = 0
        val midGapDecoder = SyntheticDeterministicDecoder()
        val midGapEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(
                    makeCandidatePacket(0, 500L, 16, 1, 99L)
                ),
                config = LrecAudioTimelineConfig(
                    clock = clock,
                    timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                    limits = LrecAudioResourceLimits(maxSilenceChunkSamples = 400)
                ),
                decoder = midGapDecoder,
                isCancelled = { silenceChunksSeen >= 3 },
                onChunk = { chunk ->
                    if (chunk.isSilence) silenceChunksSeen++
                }
            )
        }
        assertEquals(LrecErrorCode.CANCELLED, midGapEx.code)
        assertEquals(99L, midGapEx.byteOffset)
        assertEquals(3, silenceChunksSeen)
        assertEquals(0, midGapDecoder.blockCalls)

        // 5. Cancelled during tail padding bounded emissions
        var tailSilenceSeen = 0
        val tailEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(makeCandidatePacket(0, 0L, 16, 1, 10L)),
                config = LrecAudioTimelineConfig(
                    clock = clock,
                    timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                    recordingEndMs = 1240L,
                    limits = LrecAudioResourceLimits(maxSilenceChunkSamples = 500)
                ),
                decoder = SyntheticDeterministicDecoder(),
                isCancelled = { tailSilenceSeen >= 2 },
                onChunk = { chunk ->
                    if (chunk.isSilence) tailSilenceSeen++
                }
            )
        }
        assertEquals(LrecErrorCode.CANCELLED, tailEx.code)
        assertEquals(2, tailSilenceSeen)
    }

    @Test
    fun invalidDecoderOutputSizeRejected() {
        val clock = LrecTimelineClock(originMs = 0L)
        val packet = makeCandidatePacket(index = 0, timestampMs = 0L, prefixLen = 16, seed = 5, byteOffset = 321L)

        val tooShortEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(packet),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = SyntheticDeterministicDecoder(
                    badSizeAtBlockCall = 3,
                    badSizeCount = LrecAudioFormat.SAMPLES_PER_BLOCK - 1
                ),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, tooShortEx.code)
        assertEquals(321L, tooShortEx.byteOffset)

        val tooLongEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(packet),
                config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
                decoder = SyntheticDeterministicDecoder(
                    badSizeAtBlockCall = 0,
                    badSizeCount = LrecAudioFormat.SAMPLES_PER_BLOCK + 1
                ),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, tooLongEx.code)
        assertEquals(321L, tooLongEx.byteOffset)
    }

    @Test
    fun explicitVsUnknownRecordingEndAndTrailingGap() {
        val clock = LrecTimelineClock(originMs = 1000L)
        val audio = makeCandidatePacket(index = 0, timestampMs = 1000L, prefixLen = 16, seed = 9, byteOffset = 10L)
        val trailingScreen = makePacket(
            index = 1,
            byteOffset = 500L,
            timestampMs = 5000L,
            channel = 1,
            subtype = 0x0010,
            payload = ByteArray(12)
        )

        // Unknown end: must NOT pad to last raw timestamp (5000 ms)
        val unknownChunks = mutableListOf<LrecAudioChunk>()
        val unknownSummary = LrecAudioTimeline.stream(
            packets = sequenceOf(audio, trailingScreen),
            config = LrecAudioTimelineConfig(
                clock = clock,
                timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                recordingEndMs = null
            ),
            decoder = SyntheticDeterministicDecoder(),
            onChunk = { unknownChunks.add(it) }
        )
        assertEquals(1, unknownChunks.size)
        assertEquals(1920L, unknownSummary.decodedAudioSamples)
        assertEquals(0L, unknownSummary.silenceSamples)
        assertEquals(1920L, unknownSummary.totalSamples)
        assertEquals(1920L, unknownSummary.timelineEndSample)

        // Explicit end: pads tail [1920, 8000) with bounded silence chunks
        val explicitChunks = mutableListOf<LrecAudioChunk>()
        val explicitSummary = LrecAudioTimeline.stream(
            packets = sequenceOf(audio, trailingScreen),
            config = LrecAudioTimelineConfig(
                clock = clock,
                timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                recordingEndMs = 2000L,
                limits = LrecAudioResourceLimits(maxSilenceChunkSamples = 1500)
            ),
            decoder = SyntheticDeterministicDecoder(),
            onChunk = { explicitChunks.add(it) }
        )
        assertEquals(6, explicitChunks.size)
        assertEquals(1920L, explicitSummary.decodedAudioSamples)
        assertEquals(6080L, explicitSummary.silenceSamples)
        assertEquals(8000L, explicitSummary.totalSamples)
        assertEquals(1920L, explicitSummary.lastAudioEndSample)
        assertEquals(8000L, explicitSummary.timelineEndSample)
        assertTrue(explicitChunks.drop(1).all { it.isSilence && it.sourcePacketByteOffset == null })

        // Explicit end preceding decoded audio end must fail
        val invalidEndEx = expectLrecException {
            LrecAudioTimeline.stream(
                packets = sequenceOf(audio),
                config = LrecAudioTimelineConfig(
                    clock = clock,
                    timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                    recordingEndMs = 1100L
                ),
                decoder = SyntheticDeterministicDecoder(),
                onChunk = {}
            )
        }
        assertEquals(LrecErrorCode.CORRUPT_LREC, invalidEndEx.code)
    }

    @Test
    fun noCandidatePathAndIncrementalNonBufferingStreaming() {
        val clock = LrecTimelineClock(originMs = 0L)

        // Empty stream
        val emptyDecoder = SyntheticDeterministicDecoder()
        val emptyChunks = mutableListOf<LrecAudioChunk>()
        val emptySummary = LrecAudioTimeline.stream(
            packets = emptySequence(),
            config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
            decoder = emptyDecoder,
            onChunk = { emptyChunks.add(it) }
        )
        assertTrue(emptyChunks.isEmpty())
        assertFalse(emptySummary.hasAudio)
        assertEquals(0L, emptySummary.totalPackets)
        assertEquals(0L, emptySummary.totalSamples)
        assertNull(emptySummary.firstCandidateStartSample)
        assertNull(emptySummary.lastAudioEndSample)
        assertEquals(0, emptyDecoder.blockCalls)

        // Control and screen packets only, even with explicit recordingEndMs: never fabricates audio
        val controlOnly = sequenceOf(
            makePacket(0, 0L, 0L, 1, 0x0010, ByteArray(16)),
            makePacket(1, 100L, 500L, TEST_AUDIO_CHANNEL, 0x0001, ByteArray(32)),
            makePacket(2, 200L, 1000L, 1, 0x0010, ByteArray(16))
        )
        val noAudioDecoder = SyntheticDeterministicDecoder()
        val noAudioChunks = mutableListOf<LrecAudioChunk>()
        val noAudioSummary = LrecAudioTimeline.stream(
            packets = controlOnly,
            config = LrecAudioTimelineConfig(
                clock = clock,
                timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                recordingEndMs = 1000L
            ),
            decoder = noAudioDecoder,
            onChunk = { noAudioChunks.add(it) }
        )
        assertTrue(noAudioChunks.isEmpty())
        assertFalse(noAudioSummary.hasAudio)
        assertEquals(3L, noAudioSummary.totalPackets)
        assertEquals(3L, noAudioSummary.nonCandidatePacketCount)
        assertEquals(0L, noAudioSummary.totalSamples)
        assertEquals(0, noAudioDecoder.blockCalls)

        // Incremental streaming verification: chunk 1 is emitted before packet 2 is pulled
        var pulledCount = 0
        val lazyPackets = sequence {
            pulledCount++
            yield(makeCandidatePacket(0, 0L, 16, 1, 0L))
            pulledCount++
            yield(makeCandidatePacket(1, 240L, 16, 2, 400L))
        }
        var chunksSeen = 0
        val streamDecoder = SyntheticDeterministicDecoder()
        LrecAudioTimeline.stream(
            packets = lazyPackets,
            config = LrecAudioTimelineConfig(clock, AudioTimestampAnchor.START_OF_CANDIDATE),
            decoder = streamDecoder,
            onChunk = {
                chunksSeen++
                if (chunksSeen == 1) {
                    assertEquals(1, pulledCount)
                }
            }
        )
        assertEquals(2, chunksSeen)
        assertEquals(2, pulledCount)
        assertFalse(streamDecoder.closed)
    }

    private fun makeCandidatePayload(prefixLen: Int, seed: Int): ByteArray {
        val totalSize = prefixLen + TEST_BYTES_FROM_MARKER_TO_END
        val payload = ByteArray(totalSize)
        for (i in 0 until prefixLen) {
            payload[i] = ((seed + i) and 0xFF).toByte()
        }
        payload[prefixLen] = TEST_MARKER_0
        payload[prefixLen + 1] = TEST_MARKER_1
        for (i in 2 until TEST_MARKER_TO_AUDIO_OFFSET) {
            payload[prefixLen + i] = ((seed * 3 + i) and 0xFF).toByte()
        }
        val audioOffset = prefixLen + TEST_MARKER_TO_AUDIO_OFFSET
        for (i in 0 until LrecAudioFormat.CANDIDATE_AUDIO_BYTES) {
            payload[audioOffset + i] = ((seed * 7 + i) and 0xFF).toByte()
        }
        return payload
    }

    private fun makePacket(
        index: Int,
        byteOffset: Long,
        timestampMs: Long,
        channel: Int,
        subtype: Int,
        payload: ByteArray
    ): LrecPacket = LrecPacket(
        index = index,
        byteOffset = byteOffset,
        timestampMs = timestampMs,
        channel = channel,
        subtype = subtype,
        payload = payload
    )

    private fun makeCandidatePacket(
        index: Int,
        timestampMs: Long,
        prefixLen: Int,
        seed: Int,
        byteOffset: Long
    ): LrecPacket = makePacket(
        index = index,
        byteOffset = byteOffset,
        timestampMs = timestampMs,
        channel = TEST_AUDIO_CHANNEL,
        subtype = TEST_AUDIO_SUBTYPE,
        payload = makeCandidatePayload(prefixLen = prefixLen, seed = seed)
    )

    private fun expectedCandidatePcm(packet: LrecPacket, startBlockCallIndex: Int): ShortArray {
        val candidateBytes = LrecAudioTimeline.extractCandidateAudio(packet)
            ?: error("Expected candidate audio packet")
        val out = ShortArray(LrecAudioFormat.SAMPLES_PER_CANDIDATE)
        for (blockIdx in 0 until LrecAudioFormat.BLOCKS_PER_CANDIDATE) {
            val slice = candidateBytes.copyOfRange(
                blockIdx * LrecAudioFormat.BLOCK_BYTES,
                (blockIdx + 1) * LrecAudioFormat.BLOCK_BYTES
            )
            val expectedBlock = expectedPcmForBlock(
                block = slice,
                blockCallIndex = startBlockCallIndex + blockIdx,
                blockIndex = blockIdx
            )
            expectedBlock.copyInto(out, destinationOffset = blockIdx * LrecAudioFormat.SAMPLES_PER_BLOCK)
        }
        return out
    }

    private fun expectedPcmForBlock(
        block: ByteArray,
        blockCallIndex: Int,
        blockIndex: Int
    ): ShortArray {
        val out = ShortArray(LrecAudioFormat.SAMPLES_PER_BLOCK)
        for (s in 0 until LrecAudioFormat.SAMPLES_PER_BLOCK) {
            val b0 = block[s % LrecAudioFormat.BLOCK_BYTES].toInt() and 0xFF
            val b1 = block[(s + 13) % LrecAudioFormat.BLOCK_BYTES].toInt() and 0xFF
            val value = ((b0 - 128) * 64) + ((b1 - 128) * 8) + (blockCallIndex * 17) + blockIndex + s
            out[s] = value.toShort()
        }
        return out
    }

    private inline fun expectLrecException(block: () -> Unit): LrecException {
        try {
            block()
            fail("Expected LrecException to be thrown")
        } catch (ex: LrecException) {
            return ex
        }
        throw AssertionError("Unreachable")
    }
}
