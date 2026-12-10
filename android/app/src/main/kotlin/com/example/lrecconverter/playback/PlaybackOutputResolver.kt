package com.example.lrecconverter.playback

import android.content.Context
import com.example.lrecconverter.bridge.AttemptState
import com.example.lrecconverter.bridge.BridgeContract
import com.example.lrecconverter.bridge.LrecBridgePlugin
import java.io.File

/**
 * Resolves committed conversion outputs strictly via the native bridge snapshot
 * and canonical cache directory containment, without accepting paths over the wire.
 */
internal class PlaybackOutputResolver(private val appContext: Context) {

    sealed class ResolutionResult {
        data class Success(val file: File, val mediaType: String) : ResolutionResult()
        data class Error(val errorCode: String) : ResolutionResult()
    }

    fun isValidOutputRef(outputRef: String): Boolean =
        outputRef.length <= PlaybackContract.MAX_REF_LENGTH &&
            PlaybackContract.OUTPUT_REF_REGEX.matches(outputRef)

    fun resolveCommittedOutput(outputRef: String): ResolutionResult {
        if (!isValidOutputRef(outputRef)) {
            return ResolutionResult.Error(PlaybackContract.ERR_INVALID_REQUEST)
        }

        val snapshot = try {
            LrecBridgePlugin.playbackSnapshot()
        } catch (_: Throwable) {
            return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
        }

        if (snapshot.hostEpoch < 0L) {
            return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
        }

        val matchedAttempt = snapshot.attempts.firstOrNull { attempt ->
            attempt.state == AttemptState.SUCCEEDED && attempt.result?.outputRef == outputRef
        } ?: return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)

        val result = matchedAttempt.result
            ?: return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
        if (result.outputRef != outputRef) {
            return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
        }

        val format = result.format
        if (format !in PlaybackContract.ALLOWED_FORMATS) {
            return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
        }

        return try {
            val owningRoot = if (matchedAttempt.sourceRef in BridgeContract.ALLOWED_SYNTHETIC_SOURCES) {
                File(File(appContext.cacheDir.canonicalFile, "lrec_bridge_output"), snapshot.hostEpoch.toString())
            } else {
                File(appContext.filesDir.canonicalFile, "lrec_outputs")
            }
            val lexicalExpectedDir = File(owningRoot, "out")
            val canonicalExpectedDir = lexicalExpectedDir.canonicalFile

            if (canonicalExpectedDir.path != lexicalExpectedDir.path ||
                !canonicalExpectedDir.exists() ||
                !canonicalExpectedDir.isDirectory
            ) {
                return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
            }

            val lexicalCandidate = File(canonicalExpectedDir, "$outputRef.$format")
            val canonicalCandidate = lexicalCandidate.canonicalFile

            if (canonicalCandidate.path != lexicalCandidate.path ||
                canonicalCandidate.parentFile != canonicalExpectedDir
            ) {
                return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
            }

            if (!canonicalCandidate.exists() ||
                !canonicalCandidate.isFile ||
                canonicalCandidate.length() <= 0L
            ) {
                return ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
            }

            val mediaType = if (format == "mp4") {
                PlaybackContract.MEDIA_TYPE_VIDEO
            } else {
                PlaybackContract.MEDIA_TYPE_AUDIO
            }
            ResolutionResult.Success(file = canonicalCandidate, mediaType = mediaType)
        } catch (_: Throwable) {
            ResolutionResult.Error(PlaybackContract.ERR_OUTPUT_UNAVAILABLE)
        }
    }
}
