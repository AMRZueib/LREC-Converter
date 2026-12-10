package com.example.lrecconverter.bridge

import com.example.lrecconverter.engine.TrueSpeechDecodeException
import com.example.lrecconverter.engine.LrecErrorCode
import com.example.lrecconverter.engine.LrecException
import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal
import com.example.lrecconverter.importing.LrecContentInspector
import com.example.lrecconverter.importing.LrecImportFailureCode
import com.example.lrecconverter.importing.LrecInspectionSnapshot
import com.example.lrecconverter.importing.SourceAccessException
import com.example.lrecconverter.importing.SourceOpener
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Streaming conversion worker for imported read-only SAF LREC sources.
 *
 * Uses exact repo types (`AttemptSnapshot`, `AttemptResult`, `AttemptError`,
 * `EncodingCancellationSignal`, `WorkerCallbacks`) without intermediate adapter indirection.
 */
class ImportedLrecConversionWorker(
    private val sourceOpener: SourceOpener,
    private val inspector: LrecContentInspector,
    private val codecPorts: CodecPortFactory,
    private val outputPublisher: PrivateOutputPublisher,
    private val defaultMp3BitrateKbps: Int = DEFAULT_MP3_BITRATE_KBPS,
) : ConversionWorker {

    override fun execute(
        attempt: AttemptSnapshot,
        cancellationSignal: EncodingCancellationSignal,
        callbacks: WorkerCallbacks,
    ) {
        val isCancelled = { cancellationSignal.isCancelled() }
        var currentStage = "inspecting"
        var stagingFile: File? = null

        try {
            callbacks.onRunning(currentStage, 0)
            cancellationSignal.throwIfCancelled()

            val format = TargetMediaFormat.fromWire(attempt.format)
            val inspection = sourceOpener.openInputStream(attempt.sourceRef).use { stream ->
                inspector.inspect(stream, isCancelled)
            }
            cancellationSignal.throwIfCancelled()

            validateTrackAvailability(inspection, format)

            val anchor = TimelineAnchorSelection.selectConservative(inspection)
            stagingFile = outputPublisher.createTempFile(format)

            currentStage = if (format == TargetMediaFormat.MP4) "transcoding_mp4" else "transcoding_mp3"
            val durationMs = when (format) {
                TargetMediaFormat.MP4 -> encodeMp4(
                    sourceRef = attempt.sourceRef,
                    inspection = inspection,
                    anchor = anchor,
                    stagingFile = stagingFile,
                    cancellationSignal = cancellationSignal,
                    isCancelled = isCancelled,
                    callbacks = callbacks,
                )
                TargetMediaFormat.MP3 -> encodeMp3(
                    sourceRef = attempt.sourceRef,
                    inspection = inspection,
                    anchor = anchor,
                    stagingFile = stagingFile,
                    cancellationSignal = cancellationSignal,
                    isCancelled = isCancelled,
                    callbacks = callbacks,
                )
            }

            cancellationSignal.throwIfCancelled()

            currentStage = "committing"
            callbacks.onProgress(currentStage, 95)
            if (!callbacks.tryAcquireCommit()) {
                callbacks.onCancelled()
                return
            }

            val committed = outputPublisher.commitAtomically(
                stagingFile, format, attempt.attemptId, durationMs,
            )
            callbacks.onProgress("completed", 100)
            callbacks.onSucceeded(
                AttemptResult(
                    format = format.wireValue,
                    durationMs = durationMs,
                    sizeBytes = committed.sizeBytes,
                    outputRef = committed.outputRef,
                ),
            )
        } catch (_: CancellationException) {
            callbacks.onCancelled()
        } catch (wfe: WorkerFailureException) {
            callbacks.onFailed(
                AttemptError(
                    code = wfe.errorCode,
                    message = wfe.safeMessage,
                    stage = currentStage,
                ),
            )
        } catch (nmte: NonMonotonicTimestampException) {
            callbacks.onFailed(
                AttemptError(
                    code = "NON_MONOTONIC_TIMESTAMP",
                    message = nmte.message ?: "Video timestamp regressed",
                    stage = currentStage,
                ),
            )
        } catch (sae: SourceAccessException) {
            val code = when (sae.failureCode) {
                LrecImportFailureCode.PERMISSION_DENIED -> "SOURCE_PERMISSION_DENIED"
                else -> "SOURCE_OPEN_FAILED"
            }
            callbacks.onFailed(
                AttemptError(
                    code = code,
                    message = "Unable to access registered LREC source",
                    stage = currentStage,
                ),
            )
        } catch (lrec: LrecException) {
            if (lrec.code == LrecErrorCode.CANCELLED || isCancelled()) {
                callbacks.onCancelled()
            } else {
                callbacks.onFailed(
                    AttemptError(lrec.code.name, "LREC could not be decoded.", currentStage)
                )
            }
        } catch (ts: TrueSpeechDecodeException) {
            callbacks.onFailed(
                AttemptError(
                    code = "AUDIO_DECODE_FAILED",
                    message = "TrueSpeech audio decoding failed (${ts.code})",
                    stage = currentStage,
                ),
            )
        } catch (_: IOException) {
            callbacks.onFailed(
                AttemptError(
                    code = if (currentStage == "committing") {
                        BridgeContract.ATTEMPT_ERR_OUTPUT_COMMIT_FAILED
                    } else {
                        "TRANSCODE_IO_FAILED"
                    },
                    message = "I/O failure while reading or encoding media",
                    stage = currentStage,
                ),
            )
        } catch (t: Throwable) {
            if (isCancelled()) {
                callbacks.onCancelled()
            } else {
                callbacks.onFailed(
                    AttemptError(
                        code = "TRANSCODE_FAILED",
                        message = "Unexpected conversion failure (${t::class.simpleName})",
                        stage = currentStage,
                    ),
                )
            }
        } finally {
            stagingFile?.let { file ->
                if (file.exists()) {
                    file.delete()
                }
            }
        }
    }

    private fun validateTrackAvailability(
        inspection: LrecInspectionSnapshot,
        format: TargetMediaFormat,
    ) {
        if (inspection.totalPackets <= 0) {
            throw WorkerFailureException("INVALID_LREC_FORMAT", "Source contains no valid LREC packets")
        }
        when (format) {
            TargetMediaFormat.MP3 -> {
                if (!inspection.hasAudioCandidateTrack) {
                    throw WorkerFailureException(
                        "MISSING_AUDIO_TRACK",
                        "LREC source has no audio candidate track for MP3 export",
                    )
                }
            }
            TargetMediaFormat.MP4 -> {
                if (!inspection.hasScreenTrack) {
                    throw WorkerFailureException(
                        "MISSING_SCREEN_TRACK",
                        "LREC source has no screen track for MP4 export",
                    )
                }
                val dims = inspection.resolvedDimensions()
                    ?: throw WorkerFailureException(
                        "INVALID_SCREEN_DIMENSIONS",
                        "LREC screen track has missing or invalid dimensions",
                    )
                if (dims.width <= 0 || dims.height <= 0) {
                    throw WorkerFailureException(
                        "INVALID_SCREEN_DIMENSIONS",
                        "LREC screen dimensions must be positive",
                    )
                }
            }
        }
    }

    private fun encodeMp4(
        sourceRef: String,
        inspection: LrecInspectionSnapshot,
        anchor: TimelineAnchorSelection,
        stagingFile: File,
        cancellationSignal: EncodingCancellationSignal,
        isCancelled: () -> Boolean,
        callbacks: WorkerCallbacks,
    ): Long {
        val dims = inspection.resolvedDimensions()
            ?: throw WorkerFailureException("INVALID_SCREEN_DIMENSIONS", "Invalid screen dimensions")

        val includeAudio = inspection.hasAudioCandidateTrack
        val estimatedDurationUs = inspection.resolvedDurationMs()
            ?.coerceAtLeast(1L)
            ?.times(TimestampMath.MICROS_PER_MILLI)

        callbacks.onProgress("transcoding_mp4", 15)

        return codecPorts.createMp4Encoder(
            outputFile = stagingFile,
            width = dims.width,
            height = dims.height,
            includeAudio = includeAudio,
            audioSampleRateHz = TimestampMath.AUDIO_SAMPLE_RATE_HZ.toInt(),
            cancellationSignal = cancellationSignal,
        ).use { mp4Encoder ->
            val coordinator = BoundedAvSyncCoordinator(
                width = dims.width,
                height = dims.height,
                includeAudio = includeAudio,
                anchor = anchor,
                openVideoStream = { sourceOpener.openInputStream(sourceRef) },
                openAudioStream = if (includeAudio) {
                    { sourceOpener.openInputStream(sourceRef) }
                } else {
                    null
                },
                screenDecoder = codecPorts.createScreenDecoder(),
                audioStreamer = codecPorts.createAudioTimelineStreamer(),
                audioDecoderFactory = if (includeAudio) {
                    { codecPorts.createTrueSpeechDecoder() }
                } else {
                    null
                },
                mp4Encoder = mp4Encoder,
                externalCancelCheck = isCancelled,
                lastAbsolutePacketTimestampMs = inspection.maxTimestampMs,
                latestPacketIsMedia = inspection.latestPacketIsMedia,
                onProgressUpdate = { _, _, currentPtsUs ->
                    val pct = if (estimatedDurationUs != null && estimatedDurationUs > 0L) {
                        15 + ((currentPtsUs * 75L) / estimatedDurationUs).toInt().coerceIn(0, 75)
                    } else {
                        50
                    }
                    callbacks.onProgress("transcoding_mp4", pct)
                },
            )
            coordinator.transcode()
        }
    }

    private fun encodeMp3(
        sourceRef: String,
        inspection: LrecInspectionSnapshot,
        anchor: TimelineAnchorSelection,
        stagingFile: File,
        cancellationSignal: EncodingCancellationSignal,
        isCancelled: () -> Boolean,
        callbacks: WorkerCallbacks,
    ): Long {
        val estimatedDurationUs = inspection.resolvedDurationMs()
            ?.coerceAtLeast(1L)
            ?.times(TimestampMath.MICROS_PER_MILLI)

        callbacks.onProgress("transcoding_mp3", 15)

        var writtenSamples = 0L
        codecPorts.createMp3Encoder(
            outputFile = stagingFile,
            inputSampleRateHz = TimestampMath.AUDIO_SAMPLE_RATE_HZ.toInt(),
            bitrateKbps = defaultMp3BitrateKbps,
            cancellationSignal = cancellationSignal,
        ).use { mp3Encoder ->
            codecPorts.createTrueSpeechDecoder().use { trueSpeechDecoder ->
                sourceOpener.openInputStream(sourceRef).use { input ->
                    val audioStreamer = codecPorts.createAudioTimelineStreamer()
                    audioStreamer.streamAudio(
                        input = input,
                        anchor = anchor,
                        decoder = trueSpeechDecoder,
                        cancellationCheck = isCancelled,
                        onChunk = { chunk ->
                            cancellationSignal.throwIfCancelled()
                            if (chunk.samples.isNotEmpty()) {
                                mp3Encoder.writeMonoPcm16(chunk.samples)
                                writtenSamples = maxOf(writtenSamples, chunk.startSample + chunk.samples.size)
                            }
                            val currentPtsUs = TimestampMath.sampleIndexToPtsUs(writtenSamples)
                            val pct = if (estimatedDurationUs != null && estimatedDurationUs > 0L) {
                                15 + ((currentPtsUs * 75L) / estimatedDurationUs).toInt().coerceIn(0, 75)
                            } else {
                                50
                            }
                            callbacks.onProgress("transcoding_mp3", pct)
                        },
                    )
                }
            }
            cancellationSignal.throwIfCancelled()
            mp3Encoder.finish()
        }
        return TimestampMath.samplesToDurationMs(writtenSamples)
    }

    private class WorkerFailureException(
        val errorCode: String,
        val safeMessage: String,
    ) : RuntimeException(safeMessage)

    companion object {
        const val DEFAULT_MP3_BITRATE_KBPS = 64
    }
}
