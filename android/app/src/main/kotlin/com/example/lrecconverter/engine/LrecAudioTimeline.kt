package com.example.lrecconverter.engine

import java.io.Closeable

/**
 * Trial codec and timeline geometry for the provisional 8000 Hz mono LREC audio path.
 *
 * Production TrueSpeech selection and decoding remain open until verified against an
 * independent codec reference.
 */
object LrecAudioFormat {
    const val CANDIDATE_AUDIO_BYTES: Int = 256
    const val BLOCKS_PER_CANDIDATE: Int = 8
    const val BLOCK_BYTES: Int = 32
    const val SAMPLES_PER_BLOCK: Int = 240
    const val SAMPLES_PER_CANDIDATE: Int = BLOCKS_PER_CANDIDATE * SAMPLES_PER_BLOCK
    const val SAMPLE_RATE_HZ: Int = 8000
    const val CHANNEL_COUNT: Int = 1
    const val SAMPLES_PER_MS: Long = 8L
    const val CANDIDATE_DURATION_MS: Long = 240L
}

/**
 * Explicit interpretation of a candidate audio packet's `timestampMs`.
 * Callers must specify the anchor explicitly; no automatic heuristic selection is performed.
 */
enum class AudioTimestampAnchor {
    /** `timestampMs` marks the start of the candidate's first sample (`[t, t + 240 ms)`). */
    START_OF_CANDIDATE,

    /** `timestampMs` marks the exclusive end of the candidate (`[t - 240 ms, t)`). */
    END_OF_CANDIDATE
}

enum class AudioOverlapPolicy {
    STRICT,

    /** Preserve audio already emitted and trim overlapping samples from the later candidate. */
    TRIM_LATER,
}

/**
 * Timestamp mapped onto the shared 8000 Hz recording timeline clock.
 */
data class LrecTimelinePosition(
    val rawTimestampMs: Long,
    val originMs: Long,
    val offsetMs: Long,
    val offsetUs: Long,
    val samplePosition: Long
)

/**
 * Shared recording timeline clock anchored at an explicitly supplied [originMs] with a fixed
 * 8000 Hz sample clock (`8` samples/ms), matching the provisional audio codec geometry.
 *
 * Both screen timestamps and audio sample positions map into this clock using checked
 * 64-bit integer arithmetic.
 */
class LrecTimelineClock(val originMs: Long) {
    val sampleRateHz: Int
        get() = LrecAudioFormat.SAMPLE_RATE_HZ

    init {
        if (originMs < 0L) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Clock originMs must be non-negative, got $originMs",
                byteOffset = null
            )
        }
    }

    /**
     * Maps a raw recording timestamp (in milliseconds) onto this shared 8000 Hz clock.
     * Rejects negative timestamps, timestamps earlier than [originMs], and arithmetic overflows.
     */
    fun mapTimestampMs(timestampMs: Long, byteOffset: Long? = null): LrecTimelinePosition {
        if (timestampMs < 0L) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Negative timestampMs $timestampMs cannot be mapped onto timeline",
                byteOffset = byteOffset
            )
        }
        if (timestampMs < originMs) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Timestamp $timestampMs ms precedes clock origin $originMs ms",
                byteOffset = byteOffset
            )
        }
        val offsetMs = checkedSub(timestampMs, originMs, byteOffset, "clock offsetMs")
        val offsetUs = checkedMul(offsetMs, 1000L, byteOffset, "clock offsetUs")
        val samplePosition = checkedMul(offsetMs, LrecAudioFormat.SAMPLES_PER_MS, byteOffset, "clock samplePosition")
        return LrecTimelinePosition(
            rawTimestampMs = timestampMs,
            originMs = originMs,
            offsetMs = offsetMs,
            offsetUs = offsetUs,
            samplePosition = samplePosition
        )
    }

    /**
     * Maps an [LrecPacket]'s timestamp (such as a screen packet) onto this shared clock
     * without touching any screen decoder.
     */
    fun mapScreenPacket(packet: LrecPacket): LrecTimelinePosition =
        mapTimestampMs(timestampMs = packet.timestampMs, byteOffset = packet.byteOffset)
}

/**
 * Explicit resource limits guarding streaming audio timeline processing.
 */
data class LrecAudioResourceLimits(
    val maxPackets: Long = 1_000_000L,
    val maxCandidatePackets: Long = 200_000L,
    val maxTotalSamples: Long = LrecAudioFormat.SAMPLE_RATE_HZ.toLong() * 60L * 60L * 4L,
    val maxGapSamples: Long = LrecAudioFormat.SAMPLE_RATE_HZ.toLong() * 60L * 10L,
    val maxSilenceChunkSamples: Int = LrecAudioFormat.SAMPLE_RATE_HZ
) {
    init {
        require(maxPackets > 0L) { "maxPackets must be > 0" }
        require(maxCandidatePackets >= 0L) { "maxCandidatePackets must be >= 0" }
        require(maxTotalSamples >= 0L) { "maxTotalSamples must be >= 0" }
        require(maxGapSamples >= 0L) { "maxGapSamples must be >= 0" }
        require(maxSilenceChunkSamples > 0) { "maxSilenceChunkSamples must be > 0" }
    }
}

/**
 * Configuration for [LrecAudioTimeline.stream].
 */
data class LrecAudioTimelineConfig(
    val clock: LrecTimelineClock,
    val timestampAnchor: AudioTimestampAnchor,
    val recordingEndMs: Long? = null,
    val limits: LrecAudioResourceLimits = LrecAudioResourceLimits(),
    val overlapPolicy: AudioOverlapPolicy = AudioOverlapPolicy.STRICT,
)

/**
 * Contextual metadata passed to [CandidateBlockDecoder.decodeBlock] for each 32-byte block.
 */
data class CandidateBlockMetadata(
    val packetByteOffset: Long,
    val packetTimestampMs: Long,
    val blockIndex: Int,
    val candidateIndex: Long
)

/**
 * Injectable, stateful-capable decoder boundary converting a single 32-byte candidate block
 * into 240 mono 8000 Hz 16-bit PCM samples.
 *
 * The caller retains ownership of the injected decoder instance (including any stateful
 * history across calls and calling [close] when finished); [LrecAudioTimeline.stream] will not
 * close it.
 */
interface CandidateBlockDecoder : Closeable {
    fun decodeBlock(block: ByteArray, metadata: CandidateBlockMetadata): ShortArray

    override fun close() {}
}

/**
 * A single bounded PCM audio chunk emitted on the common 8000 Hz sample clock.
 */
class LrecAudioChunk(
    val startSample: Long,
    val samples: ShortArray,
    val isSilence: Boolean,
    val sourcePacketByteOffset: Long?
) {
    val sampleCount: Int
        get() = samples.size

    val endSample: Long
        get() = checkedAdd(startSample, samples.size.toLong(), sourcePacketByteOffset, "chunk endSample")
}

/**
 * Summary statistics produced after streaming an audio timeline to completion.
 */
data class LrecAudioTimelineSummary(
    val clockOriginMs: Long,
    val timestampAnchor: AudioTimestampAnchor,
    val totalPackets: Long,
    val candidatePacketCount: Long,
    val nonCandidatePacketCount: Long,
    val decodedAudioSamples: Long,
    val silenceSamples: Long,
    val totalSamples: Long,
    val firstCandidateStartSample: Long?,
    val lastAudioEndSample: Long?,
    val timelineEndSample: Long,
    val trimmedOverlapSamples: Long = 0L,
) {
    val hasAudio: Boolean
        get() = candidatePacketCount > 0L
}

/**
 * Defensive streaming audio extractor and timeline aligner for observed LREC audio packets.
 */
object LrecAudioTimeline {

    /**
     * Recognizes a candidate audio packet via [LrecMetadataParser.isCandidateAudioPacket]
     * and extracts its final 256 bytes on match, or returns `null` for non-candidate packets.
     */
    fun extractCandidateAudio(packet: LrecPacket): ByteArray? {
        if (!LrecMetadataParser.isCandidateAudioPacket(packet)) {
            return null
        }
        val payload = packet.payload
        if (payload.size < LrecAudioFormat.CANDIDATE_AUDIO_BYTES) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Candidate audio packet payload size ${payload.size} is smaller than ${LrecAudioFormat.CANDIDATE_AUDIO_BYTES}",
                byteOffset = packet.byteOffset
            )
        }
        return payload.copyOfRange(
            payload.size - LrecAudioFormat.CANDIDATE_AUDIO_BYTES,
            payload.size
        )
    }

    /**
     * Incrementally processes [packets] without buffering the recording, emitting bounded
     * [LrecAudioChunk] instances to [onChunk] and returning an [LrecAudioTimelineSummary].
     *
     * The caller owns the lifecycle of [decoder]; this method does not close it.
     */
    fun stream(
        packets: Sequence<LrecPacket>,
        config: LrecAudioTimelineConfig,
        decoder: CandidateBlockDecoder,
        isCancelled: () -> Boolean = { false },
        onChunk: (LrecAudioChunk) -> Unit
    ): LrecAudioTimelineSummary {
        checkNotCancelled(isCancelled, byteOffset = null)

        val limits = config.limits
        val explicitEndSample = config.recordingEndMs?.let { endMs ->
            config.clock.mapTimestampMs(endMs, byteOffset = null).samplePosition
        }

        var totalPackets = 0L
        var candidatePackets = 0L
        var nonCandidatePackets = 0L
        var decodedAudioSamples = 0L
        var silenceSamples = 0L
        var trimmedOverlapSamples = 0L
        var cursorSample = 0L
        var firstCandidateStartSample: Long? = null
        var lastCandidateStartSample: Long? = null
        var lastAudioEndSample: Long? = null

        for (packet in packets) {
            checkNotCancelled(isCancelled, packet.byteOffset)

            totalPackets = checkedAdd(totalPackets, 1L, packet.byteOffset, "totalPackets")
            if (totalPackets > limits.maxPackets) {
                throw LrecException(
                    code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                    message = "Packet count $totalPackets exceeds maxPackets=${limits.maxPackets}",
                    byteOffset = packet.byteOffset
                )
            }

            if (packet.timestampMs < 0L) {
                throw LrecException(
                    code = LrecErrorCode.CORRUPT_LREC,
                    message = "Packet has negative timestampMs=${packet.timestampMs}",
                    byteOffset = packet.byteOffset
                )
            }

            val candidateAudio = extractCandidateAudio(packet)
            if (candidateAudio == null) {
                nonCandidatePackets = checkedAdd(nonCandidatePackets, 1L, packet.byteOffset, "nonCandidatePackets")
                continue
            }

            val candidateIndex = candidatePackets
            candidatePackets = checkedAdd(candidatePackets, 1L, packet.byteOffset, "candidatePackets")
            if (candidatePackets > limits.maxCandidatePackets) {
                throw LrecException(
                    code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                    message = "Candidate packet count $candidatePackets exceeds maxCandidatePackets=${limits.maxCandidatePackets}",
                    byteOffset = packet.byteOffset
                )
            }

            val (startSample, endSample) = resolveCandidateRange(
                packet = packet,
                clock = config.clock,
                anchor = config.timestampAnchor
            )

            validateCandidateOrderAndBounds(
                startSample = startSample,
                endSample = endSample,
                cursorSample = cursorSample,
                lastCandidateStartSample = lastCandidateStartSample,
                explicitEndSample = explicitEndSample,
                limits = limits,
                byteOffset = packet.byteOffset,
                overlapPolicy = config.overlapPolicy,
            )

            val gapSamples = checkedSub(startSample, cursorSample, packet.byteOffset, "gapSamples")
            if (gapSamples > 0L) {
                emitSilenceGap(
                    startSample = cursorSample,
                    gapSamples = gapSamples,
                    byteOffset = packet.byteOffset,
                    limits = limits,
                    isCancelled = isCancelled,
                    onChunk = onChunk
                )
                silenceSamples = checkedAdd(silenceSamples, gapSamples, packet.byteOffset, "silenceSamples")
                cursorSample = startSample
            }

            val decodedPcm = decodeCandidateBlocks(
                candidateAudio = candidateAudio,
                packet = packet,
                candidateIndex = candidateIndex,
                decoder = decoder,
                isCancelled = isCancelled
            )

            // Decode covered samples too, since the codec's state persists across candidates.
            val skippedSamples = (cursorSample - startSample).coerceIn(0L, decodedPcm.size.toLong()).toInt()
            trimmedOverlapSamples = checkedAdd(
                trimmedOverlapSamples, skippedSamples.toLong(), packet.byteOffset, "trimmedOverlapSamples"
            )
            if (skippedSamples < decodedPcm.size) {
                val remainingPcm = if (skippedSamples == 0) decodedPcm else {
                    decodedPcm.copyOfRange(skippedSamples, decodedPcm.size)
                }
                onChunk(
                    LrecAudioChunk(
                        startSample = cursorSample,
                        samples = remainingPcm,
                        isSilence = false,
                        sourcePacketByteOffset = packet.byteOffset,
                    )
                )
                lastAudioEndSample = endSample
                cursorSample = endSample
            }

            if (firstCandidateStartSample == null) {
                firstCandidateStartSample = startSample
            }
            lastCandidateStartSample = startSample
            decodedAudioSamples = checkedAdd(
                decodedAudioSamples,
                LrecAudioFormat.SAMPLES_PER_CANDIDATE.toLong(),
                packet.byteOffset,
                "decodedAudioSamples"
            )
        }

        checkNotCancelled(isCancelled, byteOffset = null)

        if (explicitEndSample != null) {
            if (explicitEndSample < cursorSample) {
                throw LrecException(
                    code = LrecErrorCode.CORRUPT_LREC,
                    message = "Explicit recordingEndSample $explicitEndSample precedes decoded audio end $cursorSample",
                    byteOffset = null
                )
            }
            if (candidatePackets > 0L && explicitEndSample > cursorSample) {
                val tailGap = checkedSub(explicitEndSample, cursorSample, null, "tailGap")
                emitSilenceGap(
                    startSample = cursorSample,
                    gapSamples = tailGap,
                    byteOffset = null,
                    limits = limits,
                    isCancelled = isCancelled,
                    onChunk = onChunk
                )
                silenceSamples = checkedAdd(silenceSamples, tailGap, null, "silenceSamples")
                cursorSample = explicitEndSample
            }
        }

        return LrecAudioTimelineSummary(
            clockOriginMs = config.clock.originMs,
            timestampAnchor = config.timestampAnchor,
            totalPackets = totalPackets,
            candidatePacketCount = candidatePackets,
            nonCandidatePacketCount = nonCandidatePackets,
            decodedAudioSamples = decodedAudioSamples,
            silenceSamples = silenceSamples,
            totalSamples = cursorSample,
            firstCandidateStartSample = firstCandidateStartSample,
            lastAudioEndSample = lastAudioEndSample,
            timelineEndSample = cursorSample,
            trimmedOverlapSamples = trimmedOverlapSamples,
        )
    }

    private fun resolveCandidateRange(
        packet: LrecPacket,
        clock: LrecTimelineClock,
        anchor: AudioTimestampAnchor
    ): Pair<Long, Long> {
        val anchorPos = clock.mapTimestampMs(packet.timestampMs, packet.byteOffset)
        val candidateSamples = LrecAudioFormat.SAMPLES_PER_CANDIDATE.toLong()
        return when (anchor) {
            AudioTimestampAnchor.START_OF_CANDIDATE -> {
                val startSample = anchorPos.samplePosition
                val endSample = checkedAdd(startSample, candidateSamples, packet.byteOffset, "candidate endSample")
                startSample to endSample
            }

            AudioTimestampAnchor.END_OF_CANDIDATE -> {
                val endSample = anchorPos.samplePosition
                if (endSample < candidateSamples) {
                    throw LrecException(
                        code = LrecErrorCode.CORRUPT_LREC,
                        message = "End-anchored candidate at ${packet.timestampMs} ms precedes clock origin ${clock.originMs} ms by ${candidateSamples - endSample} samples",
                        byteOffset = packet.byteOffset
                    )
                }
                val startSample = checkedSub(endSample, candidateSamples, packet.byteOffset, "candidate startSample")
                startSample to endSample
            }
        }
    }

    private fun validateCandidateOrderAndBounds(
        startSample: Long,
        endSample: Long,
        cursorSample: Long,
        lastCandidateStartSample: Long?,
        explicitEndSample: Long?,
        limits: LrecAudioResourceLimits,
        byteOffset: Long,
        overlapPolicy: AudioOverlapPolicy,
    ) {
        if (lastCandidateStartSample != null && startSample < lastCandidateStartSample) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Backward candidate timestamp: startSample=$startSample precedes previous startSample=$lastCandidateStartSample",
                byteOffset = byteOffset
            )
        }
        if (overlapPolicy == AudioOverlapPolicy.STRICT && startSample < cursorSample) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Overlapping candidate audio: startSample=$startSample overlaps cursorSample=$cursorSample",
                byteOffset = byteOffset
            )
        }
        if (explicitEndSample != null && endSample > explicitEndSample) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Candidate audio endSample=$endSample exceeds explicit recordingEndSample=$explicitEndSample",
                byteOffset = byteOffset
            )
        }
        if (endSample > limits.maxTotalSamples) {
            throw LrecException(
                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                message = "Timeline sample count $endSample exceeds maxTotalSamples=${limits.maxTotalSamples}",
                byteOffset = byteOffset
            )
        }
    }

    private fun emitSilenceGap(
        startSample: Long,
        gapSamples: Long,
        byteOffset: Long?,
        limits: LrecAudioResourceLimits,
        isCancelled: () -> Boolean,
        onChunk: (LrecAudioChunk) -> Unit
    ) {
        if (gapSamples <= 0L) return
        if (gapSamples > limits.maxGapSamples) {
            throw LrecException(
                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                message = "Silence gap of $gapSamples samples exceeds maxGapSamples=${limits.maxGapSamples}",
                byteOffset = byteOffset
            )
        }
        val targetEndSample = checkedAdd(startSample, gapSamples, byteOffset, "silence endSample")
        if (targetEndSample > limits.maxTotalSamples) {
            throw LrecException(
                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                message = "Timeline sample count $targetEndSample exceeds maxTotalSamples=${limits.maxTotalSamples}",
                byteOffset = byteOffset
            )
        }

        var currentStart = startSample
        var remaining = gapSamples
        while (remaining > 0L) {
            checkNotCancelled(isCancelled, byteOffset)
            val chunkSize = minOf(remaining, limits.maxSilenceChunkSamples.toLong()).toInt()
            onChunk(
                LrecAudioChunk(
                    startSample = currentStart,
                    samples = ShortArray(chunkSize),
                    isSilence = true,
                    sourcePacketByteOffset = byteOffset
                )
            )
            currentStart = checkedAdd(currentStart, chunkSize.toLong(), byteOffset, "silence cursor")
            remaining -= chunkSize.toLong()
        }
    }

    private fun decodeCandidateBlocks(
        candidateAudio: ByteArray,
        packet: LrecPacket,
        candidateIndex: Long,
        decoder: CandidateBlockDecoder,
        isCancelled: () -> Boolean
    ): ShortArray {
        val pcm = ShortArray(LrecAudioFormat.SAMPLES_PER_CANDIDATE)
        var dstOffset = 0
        for (blockIndex in 0 until LrecAudioFormat.BLOCKS_PER_CANDIDATE) {
            checkNotCancelled(isCancelled, packet.byteOffset)
            val blockStart = blockIndex * LrecAudioFormat.BLOCK_BYTES
            val blockSlice = candidateAudio.copyOfRange(
                blockStart,
                blockStart + LrecAudioFormat.BLOCK_BYTES
            )
            val blockPcm = decoder.decodeBlock(
                block = blockSlice,
                metadata = CandidateBlockMetadata(
                    packetByteOffset = packet.byteOffset,
                    packetTimestampMs = packet.timestampMs,
                    blockIndex = blockIndex,
                    candidateIndex = candidateIndex
                )
            )
            if (blockPcm.size != LrecAudioFormat.SAMPLES_PER_BLOCK) {
                throw LrecException(
                    code = LrecErrorCode.CORRUPT_LREC,
                    message = "Decoder returned ${blockPcm.size} samples for block $blockIndex; expected ${LrecAudioFormat.SAMPLES_PER_BLOCK}",
                    byteOffset = packet.byteOffset
                )
            }
            blockPcm.copyInto(destination = pcm, destinationOffset = dstOffset)
            dstOffset += LrecAudioFormat.SAMPLES_PER_BLOCK
        }
        checkNotCancelled(isCancelled, packet.byteOffset)
        return pcm
    }
}

private fun checkNotCancelled(isCancelled: () -> Boolean, byteOffset: Long?) {
    if (isCancelled()) {
        throw LrecException(
            code = LrecErrorCode.CANCELLED,
            message = "Audio timeline processing cancelled",
            byteOffset = byteOffset
        )
    }
}

private fun checkedAdd(a: Long, b: Long, byteOffset: Long?, label: String): Long {
    val result = a + b
    if (((a xor result) and (b xor result)) < 0L) {
        throw LrecException(
            code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
            message = "Integer overflow in $label: $a + $b",
            byteOffset = byteOffset
        )
    }
    return result
}

private fun checkedSub(a: Long, b: Long, byteOffset: Long?, label: String): Long {
    val result = a - b
    if (((a xor b) and (a xor result)) < 0L) {
        throw LrecException(
            code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
            message = "Integer overflow in $label: $a - $b",
            byteOffset = byteOffset
        )
    }
    return result
}

private fun checkedMul(a: Long, b: Long, byteOffset: Long?, label: String): Long {
    if (a == 0L || b == 0L) return 0L
    val result = a * b
    if (result / b != a || (a == Long.MIN_VALUE && b == -1L) || (b == Long.MIN_VALUE && a == -1L)) {
        throw LrecException(
            code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
            message = "Integer overflow in $label: $a * $b",
            byteOffset = byteOffset
        )
    }
    return result
}
