package com.example.lrecconverter.playback

import android.content.Context
import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal
import com.example.lrecconverter.engine.encoding.Mp4EncodingConfig
import com.example.lrecconverter.engine.encoding.Mp4StreamEncoder
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin

/**
 * Generates short bounded synthetic MP4 clips in an exclusive session cache directory
 * using the existing Batch 03 MP4 encoder, independent of the conversion queue.
 */
internal class SyntheticPreviewGenerator(private val appContext: Context) {

    sealed class GenerationResult {
        data class Success(val file: File, val ownedDir: File) : GenerationResult()
        data object Cancelled : GenerationResult()
        data class Error(val errorCode: String) : GenerationResult()
    }

    fun isValidSourceRef(sourceRef: String): Boolean {
        if (sourceRef.length > PlaybackContract.MAX_REF_LENGTH) return false
        return sourceRef == PlaybackContract.SOURCE_SYNTHETIC_TONE ||
            sourceRef == PlaybackContract.SOURCE_SYNTHETIC_SLOW ||
            sourceRef == PlaybackContract.SOURCE_SYNTHETIC_MISSING_TRACK
    }

    fun generate(
        sourceRef: String,
        cancellationSignal: EncodingCancellationSignal,
        isCancelled: () -> Boolean
    ): GenerationResult {
        if (!isValidSourceRef(sourceRef)) {
            return GenerationResult.Error(PlaybackContract.ERR_INVALID_REQUEST)
        }
        if (sourceRef == PlaybackContract.SOURCE_SYNTHETIC_MISSING_TRACK) {
            return GenerationResult.Error(PlaybackContract.ERR_MISSING_REQUIRED_TRACK)
        }

        val previewRoot = resolveValidatedPreviewRoot(createIfMissing = true)
            ?: return GenerationResult.Error(PlaybackContract.ERR_PREVIEW_FAILED)

        val sessionDir: File
        val outputFile: File
        try {
            val createdDir = Files.createTempDirectory(previewRoot.toPath(), PREVIEW_DIR_PREFIX).toFile()
            val canonicalDir = createdDir.canonicalFile
            if (canonicalDir.path != createdDir.path ||
                canonicalDir.parentFile != previewRoot ||
                !canonicalDir.isDirectory
            ) {
                cleanupOwnedPreview(ownedFile = null, ownedDir = createdDir)
                return GenerationResult.Error(PlaybackContract.ERR_PREVIEW_FAILED)
            }
            sessionDir = canonicalDir
            outputFile = File(sessionDir, PREVIEW_FILE_NAME)
        } catch (_: Throwable) {
            return GenerationResult.Error(PlaybackContract.ERR_PREVIEW_FAILED)
        }

        return try {
            val config = Mp4EncodingConfig(
                width = FRAME_WIDTH,
                height = FRAME_HEIGHT,
                frameRate = FRAME_RATE,
                includeAudio = true,
                audioSampleRateHz = AUDIO_SAMPLE_RATE_HZ
            )
            val argbFrame = IntArray(FRAME_WIDTH * FRAME_HEIGHT)
            val pcmFrame = ShortArray(SAMPLES_PER_FRAME)
            var cancelledInLoop = false

            Mp4StreamEncoder(outputFile, config, cancellationSignal).use { encoder ->
                for (frameIdx in 0 until TOTAL_FRAMES) {
                    if (isCancelled() || Thread.currentThread().isInterrupted) {
                        cancelledInLoop = true
                        return@use
                    }

                    val r = (frameIdx * 23) and 255
                    val g = (frameIdx * 53 + 80) and 255
                    val b = (frameIdx * 97 + 160) and 255
                    val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    argbFrame.fill(argb)

                    for (sampleIdx in 0 until SAMPLES_PER_FRAME) {
                        val globalSample = frameIdx * SAMPLES_PER_FRAME + sampleIdx
                        val angle = 2.0 * PI * TONE_HZ * globalSample / AUDIO_SAMPLE_RATE_HZ
                        pcmFrame[sampleIdx] = (AUDIO_AMPLITUDE * sin(angle)).toInt().toShort()
                    }

                    val ptsUs = frameIdx.toLong() * FRAME_DURATION_US
                    encoder.writeVideoFrameArgb(argbFrame, FRAME_WIDTH, FRAME_HEIGHT, ptsUs)
                    encoder.writeAudioPcm16(pcmFrame, 0, SAMPLES_PER_FRAME, ptsUs)
                }

                if (isCancelled() || Thread.currentThread().isInterrupted) {
                    cancelledInLoop = true
                    return@use
                }

                encoder.finish(RECORDING_END_PTS_US)
            }

            if (cancelledInLoop || isCancelled() || Thread.currentThread().isInterrupted) {
                cleanupOwnedPreview(outputFile, sessionDir)
                return GenerationResult.Cancelled
            }

            val canonicalOutput = outputFile.canonicalFile
            if (canonicalOutput.path != outputFile.path ||
                !canonicalOutput.exists() ||
                !canonicalOutput.isFile ||
                canonicalOutput.length() <= 0L
            ) {
                cleanupOwnedPreview(outputFile, sessionDir)
                return GenerationResult.Error(PlaybackContract.ERR_PREVIEW_FAILED)
            }

            GenerationResult.Success(file = canonicalOutput, ownedDir = sessionDir)
        } catch (_: InterruptedException) {
            cleanupOwnedPreview(outputFile, sessionDir)
            GenerationResult.Cancelled
        } catch (_: Throwable) {
            cleanupOwnedPreview(outputFile, sessionDir)
            if (isCancelled() || Thread.currentThread().isInterrupted) {
                GenerationResult.Cancelled
            } else {
                GenerationResult.Error(PlaybackContract.ERR_PREVIEW_FAILED)
            }
        }
    }

    fun cleanupOwnedPreview(ownedFile: File?, ownedDir: File?) {
        if (ownedDir == null) return
        try {
            val previewRoot = resolveValidatedPreviewRoot(createIfMissing = false) ?: return
            val canonicalDir = ownedDir.canonicalFile
            if (canonicalDir.parentFile != previewRoot || canonicalDir.path != ownedDir.path) {
                return
            }

            if (ownedFile != null) {
                val canonicalFile = ownedFile.canonicalFile
                if (canonicalFile.parentFile == canonicalDir &&
                    canonicalFile.name == PREVIEW_FILE_NAME &&
                    canonicalFile.path == ownedFile.path &&
                    canonicalFile.exists()
                ) {
                    canonicalFile.delete()
                }
            }

            if (canonicalDir.exists()) {
                canonicalDir.delete()
            }
        } catch (_: Throwable) {
            // Best-effort cleanup of preview-owned file and directory only.
        }
    }

    private fun resolveValidatedPreviewRoot(createIfMissing: Boolean): File? {
        return try {
            val canonicalCache = appContext.cacheDir.canonicalFile
            val lexicalRoot = File(canonicalCache, PREVIEW_ROOT_DIR_NAME)
            if (createIfMissing && !lexicalRoot.exists() && !lexicalRoot.mkdirs()) {
                return null
            }
            val canonicalRoot = lexicalRoot.canonicalFile
            if (canonicalRoot.path != lexicalRoot.path ||
                canonicalRoot.parentFile != canonicalCache ||
                !canonicalRoot.isDirectory
            ) {
                return null
            }
            canonicalRoot
        } catch (_: Throwable) {
            null
        }
    }

    private companion object {
        const val PREVIEW_ROOT_DIR_NAME = "lrec_playback_preview"
        const val PREVIEW_DIR_PREFIX = "preview_"
        const val PREVIEW_FILE_NAME = "preview.mp4"
        const val FRAME_WIDTH = 160
        const val FRAME_HEIGHT = 120
        const val FRAME_RATE = 20
        const val TOTAL_FRAMES = 40
        const val FRAME_DURATION_US = 50_000L
        const val RECORDING_END_PTS_US = TOTAL_FRAMES * FRAME_DURATION_US
        const val AUDIO_SAMPLE_RATE_HZ = 8000
        const val SAMPLES_PER_FRAME = 400
        const val TONE_HZ = 440.0
        const val AUDIO_AMPLITUDE = 8000.0
    }
}
