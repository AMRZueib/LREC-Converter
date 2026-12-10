package com.example.lrecconverter.engine.encoding

import android.system.Os
import java.io.File

/**
 * Configuration for synchronous streaming mono MP3 encoding via LAME 3.100 JNI.
 */
data class Mp3EncodingConfig(
    val inputSampleRateHz: Int = 8_000,
    val bitrateKbps: Int = 64,
    val outputSampleRateHz: Int? = null
)

/**
 * Result metadata emitted when an MP3 stream finishes cleanly, including LAME timing/padding data.
 */
data class Mp3EncodingResult(
    val outputFile: File,
    val inputSampleRateHz: Int,
    val outputSampleRateHz: Int,
    val bitrateKbps: Int,
    val inputSampleCount: Long,
    val bytesWritten: Long,
    val encoderDelaySamples: Int,
    val encoderPaddingSamples: Int,
    val frameSizeSamples: Int,
    val encoderDelayUs: Long,
    val encoderPaddingUs: Long,
    val inputDurationUs: Long,
    val xingInfoTagWritten: Boolean
)

/**
 * Lean synchronous streaming mono 16-bit PCM to MP3 encoder backed by an independent
 * shared `libmp3lame.so` via JNI.
 *
 * Key guarantees:
 * - Supports 32, 64, and 128 kbit/s CBR mono MP3.
 * - For 8000 Hz mono input, explicitly defaults to 8000 Hz output (MPEG-2.5) at 32 kbit/s so the
 *   LAME Xing/Info tag fits in the CBR frame, and 24000 Hz output (MPEG-2) at 64 and 128 kbit/s;
 *   callers may still request an explicit [Mp3EncodingConfig.outputSampleRateHz].
 * - Writes to an exclusive temporary file in the target directory, reserves the target with
 *   [File.createNewFile], and atomically publishes it via `Os.rename` over its own placeholder
 *   only on success (in app-private storage the empty placeholder can briefly be seen), preserving
 *   any pre-existing target file (even if created concurrently after initialization) and cleaning up
 *   the temporary file on error/cancellation.
 * - Checks cooperative cancellation before opening, between bounded PCM subdivisions in
 *   [writeMonoPcm16], and before flush/publish in [finish].
 * - Writes a seekable LAME Xing/Info tag frame containing encoder delay/padding and seek TOC.
 */
class Mp3StreamEncoder(
    private val outputFile: File,
    private val config: Mp3EncodingConfig,
    private val cancellationSignal: EncodingCancellationSignal = EncodingCancellationSignal()
) : AutoCloseable {

    private enum class State {
        OPEN,
        FINISHED,
        CLOSED
    }

    private var state: State = State.OPEN
    private var nativeHandle: Long = 0L
    private var tempFile: File? = null
    private var published: Boolean = false
    private var totalInputSamples: Long = 0L

    private val resolvedOutputSampleRateHz: Int

    init {
        validateConfig(config)
        resolvedOutputSampleRateHz = resolveOutputSampleRateHz(
            inputSampleRateHz = config.inputSampleRateHz,
            bitrateKbps = config.bitrateKbps,
            explicitOutputSampleRateHz = config.outputSampleRateHz
        )
        cancellationSignal.throwIfCancelled()

        if (outputFile.exists()) {
            throw OutputFileExistsException(outputFile.absolutePath)
        }
        val parent = outputFile.parentFile ?: File(".")
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw EncodingException("Failed to create parent directory: ${parent.absolutePath}")
        }

        var createdTemp: File? = null
        var handle = 0L
        try {
            createdTemp = File.createTempFile(".lrec_mp3_", ".tmp", parent)
            tempFile = createdTemp
            handle = LameMp3Jni.nativeCreate(
                tempOutputPath = createdTemp.absolutePath,
                inputSampleRateHz = config.inputSampleRateHz,
                bitrateKbps = config.bitrateKbps,
                outputSampleRateHz = resolvedOutputSampleRateHz
            )
            if (handle == 0L) {
                throw EncodingException("Failed to initialize native LAME MP3 encoder")
            }
            nativeHandle = handle
        } catch (t: Throwable) {
            state = State.CLOSED
            if (handle != 0L) {
                try {
                    LameMp3Jni.nativeClose(handle)
                } catch (_: Throwable) {
                }
            }
            nativeHandle = 0L
            createdTemp?.delete()
            tempFile = null
            if (t is EncodingException) throw t
            throw EncodingException("Failed to open MP3 stream encoder: ${t.message}", t)
        }
    }

    /**
     * Encodes a slice of mono 16-bit signed PCM samples in bounded subdivisions, checking
     * [cancellationSignal] between chunks so large writes cannot block cancellation indefinitely.
     */
    fun writeMonoPcm16(
        pcmMono: ShortArray,
        offset: Int = 0,
        length: Int = pcmMono.size
    ) {
        ensureOpen()

        if (offset < 0 || length < 0 || offset > pcmMono.size - length) {
            throw EncodingException(
                "Invalid PCM slice: offset=$offset length=$length arraySize=${pcmMono.size}"
            )
        }
        if (length == 0) {
            try {
                cancellationSignal.throwIfCancelled()
            } catch (t: Throwable) {
                failAndCleanup(t)
            }
            return
        }

        try {
            var written = 0
            while (written < length) {
                cancellationSignal.throwIfCancelled()
                val chunkLen = minOf(MAX_PCM_CHUNK_SAMPLES, length - written)
                LameMp3Jni.nativeEncodeMonoPcm16(nativeHandle, pcmMono, offset + written, chunkLen)
                totalInputSamples += chunkLen
                written += chunkLen
            }
        } catch (t: Throwable) {
            failAndCleanup(t)
        }
    }

    /**
     * Flushes LAME, writes the seekable Xing/Info header frame, closes native resources,
     * reserves [outputFile] exclusively via [File.createNewFile], atomically publishes the exclusive
     * temporary file via `Os.rename` over that placeholder (in app-private storage the empty
     * placeholder can briefly be seen), and returns [Mp3EncodingResult].
     */
    fun finish(): Mp3EncodingResult {
        ensureOpen()

        if (totalInputSamples <= 0L) {
            failAndCleanup(EncodingException("Cannot finish MP3 without any PCM input samples"))
        }

        try {
            cancellationSignal.throwIfCancelled()
            val stats = LameMp3Jni.nativeFinish(nativeHandle)
            if (stats.size < 7) {
                throw EncodingException("Unexpected nativeFinish metadata length: ${stats.size}")
            }

            LameMp3Jni.nativeClose(nativeHandle)
            nativeHandle = 0L

            cancellationSignal.throwIfCancelled()

            val srcTemp = tempFile
                ?: throw EncodingException("Temporary MP3 file missing before publish")

            // Reserve the target exclusively with a placeholder; in app-private storage this empty
            // placeholder can briefly be seen before Os.rename replaces it.
            val reservedPlaceholder = try {
                outputFile.createNewFile()
            } catch (t: Throwable) {
                throw EncodingException(
                    "Failed to reserve MP3 output file: ${t.message}",
                    t
                )
            }
            if (!reservedPlaceholder) {
                throw OutputFileExistsException(outputFile.absolutePath)
            }

            var renamed = false
            try {
                cancellationSignal.throwIfCancelled()
                Os.rename(srcTemp.absolutePath, outputFile.absolutePath)
                renamed = true
            } catch (t: Throwable) {
                throw if (t is EncodingException) {
                    t
                } else {
                    EncodingException(
                        "Failed to atomically publish MP3 file: ${t.message}",
                        t
                    )
                }
            } finally {
                if (!renamed) {
                    outputFile.delete()
                }
            }
            published = true
            tempFile = null
            state = State.FINISHED

            val bytesWritten = stats[0]
            val actualOutSampleRateHz = stats[1].toInt()
            val actualBitrateKbps = stats[2].toInt()
            val encoderDelaySamples = stats[3].toInt()
            val encoderPaddingSamples = stats[4].toInt()
            val frameSizeSamples = stats[5].toInt()
            val xingInfoTagWritten = stats[6] != 0L

            return Mp3EncodingResult(
                outputFile = outputFile,
                inputSampleRateHz = config.inputSampleRateHz,
                outputSampleRateHz = actualOutSampleRateHz,
                bitrateKbps = actualBitrateKbps,
                inputSampleCount = totalInputSamples,
                bytesWritten = bytesWritten,
                encoderDelaySamples = encoderDelaySamples,
                encoderPaddingSamples = encoderPaddingSamples,
                frameSizeSamples = frameSizeSamples,
                encoderDelayUs = (encoderDelaySamples.toLong() * 1_000_000L) / actualOutSampleRateHz,
                encoderPaddingUs = (encoderPaddingSamples.toLong() * 1_000_000L) / actualOutSampleRateHz,
                inputDurationUs = (totalInputSamples * 1_000_000L) / config.inputSampleRateHz,
                xingInfoTagWritten = xingInfoTagWritten
            )
        } catch (t: Throwable) {
            failAndCleanup(t)
        }
    }

    override fun close() {
        releaseNativeQuietly()
        if (!published) {
            tempFile?.delete()
            tempFile = null
        }
        state = State.CLOSED
    }

    private fun ensureOpen() {
        if (state != State.OPEN) {
            throw EncodingException("Mp3StreamEncoder is not open (state=$state)")
        }
    }

    private fun failAndCleanup(error: Throwable): Nothing {
        state = State.CLOSED
        releaseNativeQuietly()
        if (!published) {
            tempFile?.delete()
            tempFile = null
        }
        if (error is EncodingException) throw error
        throw EncodingException("MP3 encoding failed: ${error.message}", error)
    }

    private fun releaseNativeQuietly() {
        val handle = nativeHandle
        if (handle != 0L) {
            nativeHandle = 0L
            try {
                LameMp3Jni.nativeClose(handle)
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val MAX_PCM_CHUNK_SAMPLES = 4_096
        val SUPPORTED_BITRATES_KBPS = setOf(32, 64, 128)
        private val SUPPORTED_MPEG_OUTPUT_SAMPLE_RATES = setOf(
            8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000
        )

        /**
         * Resolves the output MPEG sample rate. For 8000 Hz mono input without an explicit
         * override, defaults to 8000 Hz (MPEG-2.5) at 32 kbit/s so the LAME Xing/Info tag fits
         * in the CBR frame, and 24000 Hz (MPEG-2) at 64 and 128 kbit/s.
         */
        fun resolveOutputSampleRateHz(
            inputSampleRateHz: Int,
            bitrateKbps: Int,
            explicitOutputSampleRateHz: Int? = null
        ): Int {
            if (explicitOutputSampleRateHz != null) {
                if (explicitOutputSampleRateHz !in SUPPORTED_MPEG_OUTPUT_SAMPLE_RATES) {
                    throw EncodingException(
                        "Unsupported MP3 output sample rate: $explicitOutputSampleRateHz Hz"
                    )
                }
                return explicitOutputSampleRateHz
            }
            if (inputSampleRateHz == 8_000) {
                return if (bitrateKbps == 32) 8_000 else 24_000
            }
            return inputSampleRateHz
        }

        private fun validateConfig(config: Mp3EncodingConfig) {
            if (config.inputSampleRateHz <= 0) {
                throw EncodingException(
                    "Input sample rate must be positive: ${config.inputSampleRateHz}"
                )
            }
            if (config.bitrateKbps !in SUPPORTED_BITRATES_KBPS) {
                throw EncodingException(
                    "Unsupported MP3 bitrate ${config.bitrateKbps} kbit/s; supported: $SUPPORTED_BITRATES_KBPS"
                )
            }
        }
    }
}
