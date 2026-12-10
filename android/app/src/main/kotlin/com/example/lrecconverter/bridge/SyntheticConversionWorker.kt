package com.example.lrecconverter.bridge

import android.system.Os
import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal
import com.example.lrecconverter.engine.encoding.EncodingCancelledException
import com.example.lrecconverter.engine.encoding.EncodingException
import com.example.lrecconverter.engine.encoding.Mp3EncodingConfig
import com.example.lrecconverter.engine.encoding.Mp3StreamEncoder
import com.example.lrecconverter.engine.encoding.Mp4EncodingConfig
import com.example.lrecconverter.engine.encoding.Mp4StreamEncoder
import com.example.lrecconverter.engine.encoding.OutputFileExistsException
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin

/**
 * Real Batch 03-backed synthetic conversion worker.
 *
 * Writes only to a host-private cache directory, generates deterministic 8 kHz mono PCM
 * and 160x120 ARGB frames on demand, validates non-empty output and closes encoders before
 * requesting atomic commit permission from [BridgeHost], and cleans up temporary files on
 * cancellation or failure.
 */
class SyntheticConversionWorker(
    private val hostPrivateRootDir: File,
    private val atomicRenamer: (File, File) -> Unit = { source, target ->
        Os.rename(source.absolutePath, target.absolutePath)
    },
) : ConversionWorker {

    private sealed interface TerminalOutcome {
        data class Succeeded(val result: AttemptResult) : TerminalOutcome
        data class Failed(val error: AttemptError) : TerminalOutcome
        data object Cancelled : TerminalOutcome
    }

    private class OutputCommitException(message: String, cause: Throwable? = null) :
        RuntimeException(message, cause)

    private val tempDir = File(hostPrivateRootDir, "tmp")
    private val outputDir = File(hostPrivateRootDir, "out")

    override fun execute(
        attempt: AttemptSnapshot,
        cancellationSignal: EncodingCancellationSignal,
        callbacks: WorkerCallbacks,
    ) {
        if (attempt.sourceRef == BridgeContract.SOURCE_SYNTHETIC_MISSING_TRACK) {
            callbacks.onRunning("preparing", null)
            if (cancellationSignal.isCancelled()) {
                callbacks.onCancelled()
                return
            }
            callbacks.onFailed(
                AttemptError(
                    code = BridgeContract.ATTEMPT_ERR_MISSING_REQUIRED_TRACK,
                    message = "Required media track is missing.",
                    stage = "preparing",
                ),
            )
            return
        }

        if ((!tempDir.exists() && !tempDir.mkdirs() && !tempDir.exists()) ||
            (!outputDir.exists() && !outputDir.mkdirs() && !outputDir.exists())
        ) {
            if (cancellationSignal.isCancelled()) {
                callbacks.onCancelled()
            } else {
                callbacks.onFailed(
                    AttemptError(
                        code = BridgeContract.ATTEMPT_ERR_INTERNAL,
                        message = "Failed to initialize conversion workspace.",
                        stage = "preparing",
                    ),
                )
            }
            return
        }

        val tempFile = File(tempDir, "tmp_${UUID.randomUUID().toString().replace("-", "")}.tmp")
        val outputRef = "out_${UUID.randomUUID().toString().replace("-", "")}"
        val finalFile = File(outputDir, "$outputRef.${attempt.format}")
        var committed = false
        var ownedPlaceholderCreated = false
        var pendingOutcome: TerminalOutcome? = null

        try {
            callbacks.onRunning("encoding", 0)
            cancellationSignal.throwIfCancelled()

            val isSlow = attempt.sourceRef == BridgeContract.SOURCE_SYNTHETIC_SLOW
            val durationMs = when (attempt.format) {
                BridgeContract.FORMAT_MP3 -> encodeSyntheticMp3(
                    tempFile = tempFile,
                    isSlow = isSlow,
                    cancellationSignal = cancellationSignal,
                    callbacks = callbacks,
                )

                BridgeContract.FORMAT_MP4 -> encodeSyntheticMp4(
                    tempFile = tempFile,
                    isSlow = isSlow,
                    cancellationSignal = cancellationSignal,
                    callbacks = callbacks,
                )

                else -> throw IllegalArgumentException("Unsupported format")
            }

            cancellationSignal.throwIfCancelled()

            if (!tempFile.exists() || tempFile.length() <= 0L) {
                pendingOutcome = TerminalOutcome.Failed(
                    AttemptError(
                        code = BridgeContract.ATTEMPT_ERR_ENCODING_FAILED,
                        message = "Encoded output was empty.",
                        stage = "encoding",
                    ),
                )
            } else {
                callbacks.onProgress("finalizing", 99)

                if (!callbacks.tryAcquireCommit()) {
                    pendingOutcome = TerminalOutcome.Cancelled
                } else {
                    val created = try {
                        finalFile.createNewFile()
                    } catch (e: Throwable) {
                        throw OutputCommitException("Failed to create exclusive output placeholder.", e)
                    }
                    if (!created) {
                        throw OutputFileExistsException("Destination output already exists.")
                    }
                    ownedPlaceholderCreated = true

                    try {
                        atomicRenamer(tempFile, finalFile)
                    } catch (e: Throwable) {
                        throw OutputCommitException("Atomic rename failed.", e)
                    }

                    val finalSize = finalFile.length()
                    if (!finalFile.exists() || finalSize <= 0L) {
                        throw OutputCommitException("Committed output was empty.")
                    }

                    committed = true
                    pendingOutcome = TerminalOutcome.Succeeded(
                        AttemptResult(
                            format = attempt.format,
                            durationMs = durationMs.coerceAtLeast(1L),
                            sizeBytes = finalSize,
                            outputRef = outputRef,
                        ),
                    )
                }
            }
        } catch (_: EncodingCancelledException) {
            pendingOutcome = TerminalOutcome.Cancelled
        } catch (_: OutputFileExistsException) {
            pendingOutcome = TerminalOutcome.Failed(
                AttemptError(
                    code = BridgeContract.ATTEMPT_ERR_OUTPUT_CONFLICT,
                    message = "Destination output already exists.",
                    stage = "finalizing",
                ),
            )
        } catch (_: OutputCommitException) {
            pendingOutcome = TerminalOutcome.Failed(
                AttemptError(
                    code = BridgeContract.ATTEMPT_ERR_OUTPUT_COMMIT_FAILED,
                    message = "Failed to commit conversion output.",
                    stage = "finalizing",
                ),
            )
        } catch (_: EncodingException) {
            pendingOutcome = TerminalOutcome.Failed(
                AttemptError(
                    code = BridgeContract.ATTEMPT_ERR_ENCODING_FAILED,
                    message = "Media encoding failed.",
                    stage = "encoding",
                ),
            )
        } catch (_: IllegalArgumentException) {
            pendingOutcome = TerminalOutcome.Failed(
                AttemptError(
                    code = BridgeContract.ATTEMPT_ERR_INVALID_INPUT,
                    message = "Invalid synthetic conversion parameters.",
                    stage = "encoding",
                ),
            )
        } catch (_: Throwable) {
            pendingOutcome = TerminalOutcome.Failed(
                AttemptError(
                    code = BridgeContract.ATTEMPT_ERR_INTERNAL,
                    message = "Unexpected conversion error.",
                    stage = "encoding",
                ),
            )
        }

        var cleanupFailed = false
        if (!committed) {
            if (tempFile.exists() && !tempFile.delete()) {
                cleanupFailed = true
            }
            if (ownedPlaceholderCreated && finalFile.exists() && !finalFile.delete()) {
                cleanupFailed = true
            }
        }

        when {
            cleanupFailed -> {
                callbacks.onFailed(
                    AttemptError(
                        code = BridgeContract.ATTEMPT_ERR_CLEANUP_FAILED,
                        message = "Failed to clean up temporary conversion files.",
                        stage = "cleanup",
                    ),
                )
            }

            !committed && cancellationSignal.isCancelled() -> {
                callbacks.onCancelled()
            }

            else -> when (val outcome = pendingOutcome) {
                is TerminalOutcome.Succeeded -> callbacks.onSucceeded(outcome.result)
                is TerminalOutcome.Failed -> callbacks.onFailed(outcome.error)
                TerminalOutcome.Cancelled -> callbacks.onCancelled()
                null -> callbacks.onFailed(
                    AttemptError(
                        code = BridgeContract.ATTEMPT_ERR_INTERNAL,
                        message = "Unexpected conversion error.",
                        stage = "encoding",
                    ),
                )
            }
        }
    }

    private fun encodeSyntheticMp3(
        tempFile: File,
        isSlow: Boolean,
        cancellationSignal: EncodingCancellationSignal,
        callbacks: WorkerCallbacks,
    ): Long {
        val sampleRate = 8000
        val totalChunks = if (isSlow) 40 else 10
        val samplesPerChunk = 400 // 50 ms per chunk at 8 kHz
        val pcmBuffer = ShortArray(samplesPerChunk)
        var sampleIndex = 0L

        val config = Mp3EncodingConfig(
            inputSampleRateHz = sampleRate,
            bitrateKbps = 64,
            outputSampleRateHz = null,
        )

        val result = Mp3StreamEncoder(tempFile, config, cancellationSignal).use { encoder ->
            for (chunk in 0 until totalChunks) {
                cancellationSignal.throwIfCancelled()
                fillTonePcm16(pcmBuffer, sampleIndex, sampleRate)
                sampleIndex += samplesPerChunk
                encoder.writeMonoPcm16(pcmBuffer, 0, pcmBuffer.size)

                val pct = (((chunk + 1) * 95) / totalChunks).coerceIn(1, 95)
                callbacks.onProgress("encoding", pct)

                if (isSlow) {
                    cooperativeWaitMs(50L, cancellationSignal)
                }
            }
            encoder.finish()
        }

        return (result.inputDurationUs / 1000L).coerceAtLeast(1L)
    }

    private fun encodeSyntheticMp4(
        tempFile: File,
        isSlow: Boolean,
        cancellationSignal: EncodingCancellationSignal,
        callbacks: WorkerCallbacks,
    ): Long {
        val width = 160
        val height = 120
        val fps = 20
        val frameDurationUs = 1_000_000L / fps // 50_000 us
        val audioSampleRate = 8000
        val samplesPerFrame = audioSampleRate / fps // 400 samples
        val totalFrames = if (isSlow) 40 else 10

        val frameBuffer = IntArray(width * height)
        val audioBuffer = ShortArray(samplesPerFrame)
        var sampleIndex = 0L

        val config = Mp4EncodingConfig(
            width = width,
            height = height,
            videoBitrate = 200_000,
            frameRate = fps,
            iFrameIntervalSeconds = 1,
            includeAudio = true,
            audioSampleRateHz = audioSampleRate,
            audioBitrate = 64_000,
        )

        Mp4StreamEncoder(tempFile, config, cancellationSignal).use { encoder ->
            for (frameIdx in 0 until totalFrames) {
                cancellationSignal.throwIfCancelled()
                val ptsUs = frameIdx * frameDurationUs

                fillColorBarFrameArgb(frameBuffer, width, height, frameIdx)
                encoder.writeVideoFrameArgb(frameBuffer, width, height, ptsUs)

                fillTonePcm16(audioBuffer, sampleIndex, audioSampleRate)
                sampleIndex += samplesPerFrame
                encoder.writeAudioPcm16(audioBuffer, 0, audioBuffer.size, ptsUs)

                val pct = (((frameIdx + 1) * 95) / totalFrames).coerceIn(1, 95)
                callbacks.onProgress("encoding", pct)

                if (isSlow) {
                    cooperativeWaitMs(50L, cancellationSignal)
                }
            }
            encoder.finish(totalFrames * frameDurationUs)
        }

        return (totalFrames * frameDurationUs) / 1000L
    }

    private fun fillTonePcm16(buffer: ShortArray, startSampleIndex: Long, sampleRate: Int) {
        val freqHz = 440.0
        val amplitude = 8000.0
        for (i in buffer.indices) {
            val t = (startSampleIndex + i).toDouble() / sampleRate.toDouble()
            buffer[i] = (sin(2.0 * PI * freqHz * t) * amplitude).toInt().toShort()
        }
    }

    private fun fillColorBarFrameArgb(buffer: IntArray, width: Int, height: Int, frameIdx: Int) {
        val r = ((frameIdx * 23) and 0xFF)
        val g = ((frameIdx * 53 + 80) and 0xFF)
        val b = ((frameIdx * 97 + 160) and 0xFF)
        val color = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        buffer.fill(color)
    }

    private fun cooperativeWaitMs(totalMs: Long, cancellationSignal: EncodingCancellationSignal) {
        var remaining = totalMs
        while (remaining > 0L) {
            cancellationSignal.throwIfCancelled()
            val step = minOf(remaining, 25L)
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                cancellationSignal.throwIfCancelled()
            }
            remaining -= step
        }
    }
}
