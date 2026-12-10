package com.example.lrecconverter.bridge

import com.example.lrecconverter.engine.CandidateBlockDecoder
import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal
import com.example.lrecconverter.importing.LrecInspectionSnapshot
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Sample-backed support labels for imported LREC conversion.
 */
object LrecSupportLabels {
    const val SYNTHETIC_ONLY = "synthetic-verified-pending-real-sample"
    const val TIMELINE_ALIGNMENT_PROVISIONAL = "provisional-origin-min-timestamp-pending-real-reference"
}

enum class TargetMediaFormat(val wireValue: String) {
    MP4("mp4"),
    MP3("mp3");

    companion object {
        fun fromWire(raw: String): TargetMediaFormat =
            when (raw.trim().lowercase()) {
                "mp4" -> MP4
                "mp3" -> MP3
                else -> throw IllegalArgumentException("Unsupported target format: $raw")
            }
    }
}

/**
 * Conservative explicit timeline anchor selection.
 *
 * Anchoring both streams to `originMs = inspection.minTimestampMs ?: 0L` avoids negative
 * relative PTS while preserving relative deltas. Real-file reference alignment remains pending.
 */
data class TimelineAnchorSelection(
    val originMs: Long,
    val anchorKind: AnchorKind,
    val alignmentStatus: String = LrecSupportLabels.TIMELINE_ALIGNMENT_PROVISIONAL,
) {
    enum class AnchorKind {
        EARLIEST_OBSERVED_PACKET_MS,
        ZERO_ORIGIN_FALLBACK,
    }

    companion object {
        fun selectConservative(inspection: LrecInspectionSnapshot): TimelineAnchorSelection {
            val minTs = inspection.minTimestampMs
            return if (minTs != null && minTs >= 0L) {
                TimelineAnchorSelection(
                    originMs = minTs,
                    anchorKind = AnchorKind.EARLIEST_OBSERVED_PACKET_MS,
                )
            } else {
                TimelineAnchorSelection(
                    originMs = 0L,
                    anchorKind = AnchorKind.ZERO_ORIGIN_FALLBACK,
                )
            }
        }
    }
}

/**
 * Safe bounded numeric conversions from millisecond timestamps and 8 kHz sample offsets to `ptsUs`.
 */
object TimestampMath {
    const val AUDIO_SAMPLE_RATE_HZ = 8_000L
    const val MICROS_PER_MILLI = 1_000L
    const val MICROS_PER_SECOND = 1_000_000L
    private const val MAX_SAFE_RELATIVE_MS = Long.MAX_VALUE / MICROS_PER_MILLI

    fun toBoundedPtsUs(timestampMs: Long, originMs: Long): Long {
        val relativeMs = if (timestampMs <= originMs) {
            0L
        } else {
            val diff = timestampMs - originMs
            if (diff < 0L) MAX_SAFE_RELATIVE_MS else diff
        }
        return relativeMs.coerceIn(0L, MAX_SAFE_RELATIVE_MS) * MICROS_PER_MILLI
    }

    fun sampleIndexToPtsUs(sampleIndex: Long, sampleRateHz: Long = AUDIO_SAMPLE_RATE_HZ): Long {
        if (sampleIndex <= 0L) return 0L
        val wholeSeconds = sampleIndex / sampleRateHz
        val remSamples = sampleIndex % sampleRateHz
        val maxSeconds = Long.MAX_VALUE / MICROS_PER_SECOND - 1L
        if (wholeSeconds >= maxSeconds) {
            return Long.MAX_VALUE
        }
        return (wholeSeconds * MICROS_PER_SECOND) + ((remSamples * MICROS_PER_SECOND) / sampleRateHz)
    }

    fun samplesToDurationMs(sampleCount: Long, sampleRateHz: Long = AUDIO_SAMPLE_RATE_HZ): Long {
        if (sampleCount <= 0L) return 0L
        return (sampleCount * 1_000L) / sampleRateHz
    }
}

fun interface ScreenFrameSink {
    fun onFrame(
        frameIndex: Int,
        timestampMs: Long,
        isInitialFrame: Boolean,
        copyPixelsInto: (IntArray) -> Unit,
    )
}

data class AudioPcmChunk(
    val startSample: Long,
    val samples: ShortArray,
    val isSilence: Boolean,
)

fun interface ScreenStreamDecoderPort {
    fun decodeScreen(
        input: InputStream,
        cancellationCheck: () -> Boolean,
        sink: ScreenFrameSink,
    )
}

fun interface AudioTimelineStreamPort {
    fun streamAudio(
        input: InputStream,
        anchor: TimelineAnchorSelection,
        decoder: CandidateBlockDecoder,
        cancellationCheck: () -> Boolean,
        onChunk: (AudioPcmChunk) -> Unit,
    )
}

interface Mp4MuxerEncoderPort : Closeable {
    fun writeVideoFrameArgb(argb: IntArray, width: Int, height: Int, ptsUs: Long)
    fun writeAudioPcm16(pcmMono: ShortArray, offset: Int = 0, length: Int = pcmMono.size, ptsUs: Long)
    fun finish(endPtsUs: Long)
}

interface Mp3AudioEncoderPort : Closeable {
    fun writeMonoPcm16(samples: ShortArray)
    fun finish()
}

interface CodecPortFactory {
    fun createScreenDecoder(): ScreenStreamDecoderPort
    fun createAudioTimelineStreamer(): AudioTimelineStreamPort
    fun createTrueSpeechDecoder(): CandidateBlockDecoder
    fun createMp4Encoder(
        outputFile: File,
        width: Int,
        height: Int,
        includeAudio: Boolean,
        audioSampleRateHz: Int,
        cancellationSignal: EncodingCancellationSignal,
    ): Mp4MuxerEncoderPort

    fun createMp3Encoder(
        outputFile: File,
        inputSampleRateHz: Int,
        bitrateKbps: Int,
        cancellationSignal: EncodingCancellationSignal,
    ): Mp3AudioEncoderPort
}

/**
 * Atomic no-clobber output publisher under the host's private `tmp/` and `out/` directories.
 * Generates `out_<32 lower hex>.<format>` so existing `PlaybackOutputResolver` can open results.
 */
class PrivateOutputPublisher(
    private val hostRootDir: File,
    private val commitJournal: FileCommitJournal? = null,
) {
    private val tmpDir = File(hostRootDir, "tmp")
    private val outDir = File(hostRootDir, "out")

    fun createTempFile(format: TargetMediaFormat): File {
        if (!tmpDir.exists()) tmpDir.mkdirs()
        val hex = UUID.randomUUID().toString().replace("-", "").lowercase()
        return File(tmpDir, "tmp_$hex.${format.wireValue}")
    }

    fun commitAtomically(
        stagingFile: File,
        format: TargetMediaFormat,
        attemptId: String,
        durationMs: Long,
    ): CommittedOutput {
        if (!outDir.exists()) outDir.mkdirs()
        val hex = UUID.randomUUID().toString().replace("-", "").lowercase()
        val outputRef = "out_$hex"
        val targetFile = File(outDir, "$outputRef.${format.wireValue}")
        val sizeBytes = stagingFile.length()
        if (sizeBytes <= 0L || !targetFile.createNewFile()) {
            throw java.io.IOException("Unable to reserve the output for publication")
        }
        try {
            commitJournal?.run {
                recordCommit(CommitEvidence(
                    attemptId = attemptId,
                    outputRef = outputRef,
                    format = format.wireValue,
                    sizeBytes = sizeBytes,
                    durationMs = durationMs,
                    processRunId = currentProcessRunId(),
                ))
            }
            Files.move(
                stagingFile.toPath(), targetFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (failure: Exception) {
            try {
                Files.deleteIfExists(targetFile.toPath())
            } catch (cleanupFailure: java.io.IOException) {
                failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
        return CommittedOutput(
            outputRef = outputRef,
            sizeBytes = sizeBytes,
        )
    }
}

data class CommittedOutput(
    val outputRef: String,
    val sizeBytes: Long,
)
