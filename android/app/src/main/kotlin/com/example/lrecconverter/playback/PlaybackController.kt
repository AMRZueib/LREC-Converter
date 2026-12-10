package com.example.lrecconverter.playback

import android.content.Context
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.TextureRegistry
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates single-player lifecycle, worker I/O, session/revision token guards,
 * background pause, and throttled progress updates on the Android main thread.
 */
internal class PlaybackController(
    private val appContext: Context,
    private val textureRegistry: TextureRegistry
) {
    private enum class OpenKind {
        PREVIEW,
        OUTPUT
    }

    private data class OwnedPreview(
        val file: File,
        val dir: File
    )

    private class OpenToken(
        val sessionId: String,
        val revision: Long
    ) {
        val cancelled = AtomicBoolean(false)
        val encodingSignal = EncodingCancellationSignal()
        @Volatile var future: Future<*>? = null

        fun cancel() {
            cancelled.set(true)
            encodingSignal.cancel()
            future?.cancel(true)
        }

        fun isCancelled(): Boolean = cancelled.get()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerExecutor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_QUEUED_WORKER_TASKS)
    ) { r ->
        Thread(r, "lrec-playback-worker").apply { isDaemon = true }
    }
    private val outputResolver = PlaybackOutputResolver(appContext)
    private val previewGenerator = SyntheticPreviewGenerator(appContext)

    private var eventSink: EventChannel.EventSink? = null
    private var isDisposed = false
    private var isHostInForeground = true

    private var activeSessionId: String? = null
    private var activeRevision: Long = 0L
    private var activeToken: OpenToken? = null
    private var activeOpenKind: OpenKind? = null
    private var activeOpenRef: String? = null
    private val closedSessions = ArrayDeque<String>()

    private var mediaPlayer: MediaPlayer? = null
    private var surfaceTextureEntry: TextureRegistry.SurfaceTextureEntry? = null
    private var surface: Surface? = null
    private var ownedPreview: OwnedPreview? = null
    private var activePrepareTimeout: Runnable? = null
    private var pendingStartAfterSeek = false

    private var currentState: String = PlaybackContract.STATE_CLOSED
    private var currentMediaType: String? = null
    private var currentTextureId: Long? = null
    private var currentDurationMs: Long = 0L
    private var currentPositionMs: Long = 0L
    private var currentVideoWidth: Int = 0
    private var currentVideoHeight: Int = 0
    private var currentErrorCode: String? = null

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (isDisposed || currentState != PlaybackContract.STATE_PLAYING) return
            val player = mediaPlayer ?: return
            val sessionId = activeSessionId ?: return
            try {
                if (player.isPlaying) {
                    currentPositionMs = player.currentPosition.toLong()
                        .coerceIn(0L, currentDurationMs.coerceAtLeast(0L))
                    emitState(sessionId)
                    mainHandler.postDelayed(this, PlaybackContract.PROGRESS_INTERVAL_MS)
                }
            } catch (_: Throwable) {
                // Ignore transient state errors during teardown.
            }
        }
    }

    fun isPlaybackEnabled(): Boolean =
        (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun setEventSink(sink: EventChannel.EventSink?) {
        eventSink = sink
        if (sink != null && !isDisposed) {
            val sessionId = activeSessionId ?: return
            if (currentState == PlaybackContract.STATE_ERROR) {
                emitError(sessionId, currentErrorCode ?: PlaybackContract.ERR_PLAYBACK_FAILED)
            } else {
                emitState(sessionId)
            }
        }
    }

    fun getCapabilities(): Map<String, Any> {
        val enabled = isPlaybackEnabled()
        return mapOf(
            PlaybackContract.ARG_VERSION to PlaybackContract.PROTOCOL_VERSION,
            PlaybackContract.KEY_ENABLED to enabled,
            PlaybackContract.KEY_SUPPORTS_PREVIEW to enabled,
            PlaybackContract.KEY_SUPPORTS_OUTPUT to enabled
        )
    }

    fun openPreview(sessionId: String, sourceRef: String, result: MethodChannel.Result) {
        if (!isPlaybackEnabled()) {
            result.error(PlaybackContract.ERR_PLAYBACK_DISABLED, "Playback is disabled.", null)
            return
        }
        if (isDisposed) {
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Playback controller disposed.", null)
            return
        }
        if (!previewGenerator.isValidSourceRef(sourceRef)) {
            result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid preview request.", null)
            return
        }
        if (closedSessions.contains(sessionId)) {
            result.success(buildAckMap(sessionId, PlaybackContract.STATE_CLOSED))
            return
        }
        if (sessionId == activeSessionId && currentState != PlaybackContract.STATE_ERROR) {
            if (activeOpenKind == OpenKind.PREVIEW && activeOpenRef == sourceRef) {
                result.success(buildAckMap(sessionId, currentState))
            } else {
                result.error(
                    PlaybackContract.ERR_INVALID_REQUEST,
                    "Session already active with different source.",
                    null
                )
            }
            return
        }

        teardownActiveSession()
        activeSessionId = sessionId
        val myRevision = ++activeRevision
        val token = OpenToken(sessionId, myRevision)
        activeToken = token
        activeOpenKind = OpenKind.PREVIEW
        activeOpenRef = sourceRef
        currentState = PlaybackContract.STATE_LOADING
        currentMediaType = PlaybackContract.MEDIA_TYPE_VIDEO
        currentErrorCode = null

        val task = Runnable {
            val genResult = previewGenerator.generate(
                sourceRef = sourceRef,
                cancellationSignal = token.encodingSignal,
                isCancelled = { token.isCancelled() }
            )
            if (token.isCancelled()) {
                if (genResult is SyntheticPreviewGenerator.GenerationResult.Success) {
                    previewGenerator.cleanupOwnedPreview(genResult.file, genResult.ownedDir)
                }
                return@Runnable
            }
            val posted = mainHandler.post {
                if (isTokenStale(token)) {
                    if (genResult is SyntheticPreviewGenerator.GenerationResult.Success) {
                        previewGenerator.cleanupOwnedPreview(genResult.file, genResult.ownedDir)
                    }
                    return@post
                }

                when (genResult) {
                    is SyntheticPreviewGenerator.GenerationResult.Success -> {
                        val preview = OwnedPreview(genResult.file, genResult.ownedDir)
                        ownedPreview = preview
                        prepareMediaPlayer(
                            token = token,
                            file = genResult.file,
                            mediaType = PlaybackContract.MEDIA_TYPE_VIDEO,
                            preview = preview
                        )
                    }
                    is SyntheticPreviewGenerator.GenerationResult.Cancelled -> Unit
                    is SyntheticPreviewGenerator.GenerationResult.Error -> {
                        currentErrorCode = genResult.errorCode
                        currentState = PlaybackContract.STATE_ERROR
                        emitError(token.sessionId, genResult.errorCode)
                    }
                }
            }
            if (!posted && genResult is SyntheticPreviewGenerator.GenerationResult.Success) {
                previewGenerator.cleanupOwnedPreview(genResult.file, genResult.ownedDir)
            }
        }

        try {
            token.future = workerExecutor.submit(task)
        } catch (_: RejectedExecutionException) {
            teardownActiveSession()
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Playback busy.", null)
            return
        }

        emitState(sessionId)
        result.success(buildAckMap(sessionId, PlaybackContract.STATE_LOADING))
    }

    fun openOutput(sessionId: String, outputRef: String, result: MethodChannel.Result) {
        if (!isPlaybackEnabled()) {
            result.error(PlaybackContract.ERR_PLAYBACK_DISABLED, "Playback is disabled.", null)
            return
        }
        if (isDisposed) {
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Playback controller disposed.", null)
            return
        }
        if (!outputResolver.isValidOutputRef(outputRef)) {
            result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid output request.", null)
            return
        }
        if (closedSessions.contains(sessionId)) {
            result.success(buildAckMap(sessionId, PlaybackContract.STATE_CLOSED))
            return
        }
        if (sessionId == activeSessionId && currentState != PlaybackContract.STATE_ERROR) {
            if (activeOpenKind == OpenKind.OUTPUT && activeOpenRef == outputRef) {
                result.success(buildAckMap(sessionId, currentState))
            } else {
                result.error(
                    PlaybackContract.ERR_INVALID_REQUEST,
                    "Session already active with different source.",
                    null
                )
            }
            return
        }

        teardownActiveSession()
        activeSessionId = sessionId
        val myRevision = ++activeRevision
        val token = OpenToken(sessionId, myRevision)
        activeToken = token
        activeOpenKind = OpenKind.OUTPUT
        activeOpenRef = outputRef
        currentState = PlaybackContract.STATE_LOADING
        currentErrorCode = null

        val task = Runnable {
            val resolution = outputResolver.resolveCommittedOutput(outputRef)
            if (token.isCancelled()) {
                return@Runnable
            }
            mainHandler.post {
                if (isTokenStale(token)) {
                    return@post
                }

                when (resolution) {
                    is PlaybackOutputResolver.ResolutionResult.Success -> {
                        prepareMediaPlayer(
                            token = token,
                            file = resolution.file,
                            mediaType = resolution.mediaType,
                            preview = null
                        )
                    }
                    is PlaybackOutputResolver.ResolutionResult.Error -> {
                        currentErrorCode = resolution.errorCode
                        currentState = PlaybackContract.STATE_ERROR
                        emitError(token.sessionId, resolution.errorCode)
                    }
                }
            }
        }

        try {
            token.future = workerExecutor.submit(task)
        } catch (_: RejectedExecutionException) {
            teardownActiveSession()
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Playback busy.", null)
            return
        }

        emitState(sessionId)
        result.success(buildAckMap(sessionId, PlaybackContract.STATE_LOADING))
    }

    fun play(sessionId: String, result: MethodChannel.Result) {
        if (!isPlaybackEnabled()) {
            result.error(PlaybackContract.ERR_PLAYBACK_DISABLED, "Playback is disabled.", null)
            return
        }
        if (sessionId != activeSessionId) {
            result.success(false)
            return
        }
        val player = mediaPlayer
        if (player == null || !isPreparedState()) {
            result.success(false)
            return
        }
        if (!isHostInForeground) {
            result.success(false)
            return
        }
        if (currentState == PlaybackContract.STATE_PLAYING) {
            result.success(true)
            return
        }
        try {
            if (currentState == PlaybackContract.STATE_COMPLETED) {
                if (!pendingStartAfterSeek) {
                    pendingStartAfterSeek = true
                    currentPositionMs = 0L
                    currentState = PlaybackContract.STATE_PAUSED
                    emitState(sessionId)
                    player.seekTo(0L, MediaPlayer.SEEK_CLOSEST)
                }
                result.success(true)
                return
            }
            pendingStartAfterSeek = false
            player.start()
            currentState = PlaybackContract.STATE_PLAYING
            emitState(sessionId)
            startProgressTicker()
            result.success(true)
        } catch (_: Throwable) {
            handleRuntimePlaybackError(sessionId, PlaybackContract.ERR_PLAYBACK_FAILED)
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Playback failed.", null)
        }
    }

    fun pause(sessionId: String, result: MethodChannel.Result) {
        if (sessionId != activeSessionId) {
            result.success(false)
            return
        }
        val player = mediaPlayer
        if (player == null || !isPreparedState()) {
            result.success(false)
            return
        }
        pendingStartAfterSeek = false
        if (currentState == PlaybackContract.STATE_PAUSED) {
            result.success(true)
            return
        }
        try {
            stopProgressTicker()
            if (player.isPlaying) {
                player.pause()
            }
            currentPositionMs = player.currentPosition.toLong()
                .coerceIn(0L, currentDurationMs.coerceAtLeast(0L))
            currentState = PlaybackContract.STATE_PAUSED
            emitState(sessionId)
            result.success(true)
        } catch (_: Throwable) {
            handleRuntimePlaybackError(sessionId, PlaybackContract.ERR_PLAYBACK_FAILED)
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Pause failed.", null)
        }
    }

    fun seek(sessionId: String, positionMs: Long, result: MethodChannel.Result) {
        if (sessionId != activeSessionId) {
            result.success(false)
            return
        }
        val player = mediaPlayer
        if (player == null || !isPreparedState()) {
            result.success(false)
            return
        }
        try {
            pendingStartAfterSeek = false
            val clamped = positionMs.coerceIn(0L, currentDurationMs.coerceAtLeast(0L))
            player.seekTo(clamped, MediaPlayer.SEEK_CLOSEST)
            currentPositionMs = clamped
            if (currentState == PlaybackContract.STATE_COMPLETED) {
                currentState = PlaybackContract.STATE_PAUSED
            }
            emitState(sessionId)
            result.success(true)
        } catch (_: Throwable) {
            handleRuntimePlaybackError(sessionId, PlaybackContract.ERR_PLAYBACK_FAILED)
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Seek failed.", null)
        }
    }

    fun replay(sessionId: String, result: MethodChannel.Result) {
        if (!isPlaybackEnabled()) {
            result.error(PlaybackContract.ERR_PLAYBACK_DISABLED, "Playback is disabled.", null)
            return
        }
        if (sessionId != activeSessionId) {
            result.success(false)
            return
        }
        val player = mediaPlayer
        if (player == null || !isPreparedState()) {
            result.success(false)
            return
        }
        try {
            stopProgressTicker()
            if (player.isPlaying) {
                player.pause()
            }
            currentPositionMs = 0L
            pendingStartAfterSeek = isHostInForeground
            currentState = PlaybackContract.STATE_PAUSED
            emitState(sessionId)
            player.seekTo(0L, MediaPlayer.SEEK_CLOSEST)
            result.success(true)
        } catch (_: Throwable) {
            handleRuntimePlaybackError(sessionId, PlaybackContract.ERR_PLAYBACK_FAILED)
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Replay failed.", null)
        }
    }

    fun close(sessionId: String, result: MethodChannel.Result) {
        recordClosedSession(sessionId)
        if (sessionId == activeSessionId) {
            teardownActiveSession()
        }
        result.success(true)
    }

    fun onHostPaused() {
        isHostInForeground = false
        pendingStartAfterSeek = false
        val sessionId = activeSessionId ?: return
        val player = mediaPlayer ?: return
        if (currentState == PlaybackContract.STATE_PLAYING) {
            try {
                stopProgressTicker()
                if (player.isPlaying) {
                    player.pause()
                }
                currentPositionMs = player.currentPosition.toLong()
                    .coerceIn(0L, currentDurationMs.coerceAtLeast(0L))
                currentState = PlaybackContract.STATE_PAUSED
                emitState(sessionId)
            } catch (_: Throwable) {
                // Ignore transient errors on backgrounding.
            }
        }
    }

    fun onHostResumed() {
        isHostInForeground = true
        // Never auto-play on resume.
    }

    fun dispose() {
        isDisposed = true
        teardownActiveSession()
        stopProgressTicker()
        workerExecutor.shutdownNow()
        eventSink = null
    }

    private fun prepareMediaPlayer(
        token: OpenToken,
        file: File,
        mediaType: String,
        preview: OwnedPreview?
    ) {
        val player = MediaPlayer()
        var entry: TextureRegistry.SurfaceTextureEntry? = null
        var targetSurface: Surface? = null

        try {
            val contentType = if (mediaType == PlaybackContract.MEDIA_TYPE_VIDEO) {
                AudioAttributes.CONTENT_TYPE_MOVIE
            } else {
                AudioAttributes.CONTENT_TYPE_MUSIC
            }
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(contentType)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )

            if (mediaType == PlaybackContract.MEDIA_TYPE_VIDEO) {
                entry = textureRegistry.createSurfaceTexture()
                targetSurface = Surface(entry.surfaceTexture())
                player.setSurface(targetSurface)
                currentTextureId = entry.id()
            } else {
                currentTextureId = null
            }

            currentMediaType = mediaType
            mediaPlayer = player
            surfaceTextureEntry = entry
            surface = targetSurface

            player.setOnPreparedListener { preparedPlayer ->
                if (isTokenStale(token)) return@setOnPreparedListener
                cancelPrepareTimeout()
                currentDurationMs = preparedPlayer.duration.toLong().coerceAtLeast(0L)
                currentPositionMs = 0L
                currentVideoWidth = preparedPlayer.videoWidth.coerceAtLeast(0)
                currentVideoHeight = preparedPlayer.videoHeight.coerceAtLeast(0)
                if (currentVideoWidth > 0 && currentVideoHeight > 0) {
                    surfaceTextureEntry?.surfaceTexture()
                        ?.setDefaultBufferSize(currentVideoWidth, currentVideoHeight)
                }
                currentErrorCode = null
                currentState = PlaybackContract.STATE_READY
                emitState(token.sessionId)
            }

            player.setOnVideoSizeChangedListener { _, width, height ->
                if (isTokenStale(token)) return@setOnVideoSizeChangedListener
                if (width > 0 && height > 0) {
                    currentVideoWidth = width
                    currentVideoHeight = height
                    surfaceTextureEntry?.surfaceTexture()?.setDefaultBufferSize(width, height)
                    emitState(token.sessionId)
                }
            }

            player.setOnSeekCompleteListener { seekedPlayer ->
                if (isTokenStale(token)) return@setOnSeekCompleteListener
                currentPositionMs = seekedPlayer.currentPosition.toLong()
                    .coerceIn(0L, currentDurationMs.coerceAtLeast(0L))
                if (pendingStartAfterSeek) {
                    pendingStartAfterSeek = false
                    if (isHostInForeground && currentState != PlaybackContract.STATE_ERROR) {
                        try {
                            seekedPlayer.start()
                            currentState = PlaybackContract.STATE_PLAYING
                            emitState(token.sessionId)
                            startProgressTicker()
                        } catch (_: Throwable) {
                            handleRuntimePlaybackError(
                                token.sessionId,
                                PlaybackContract.ERR_PLAYBACK_FAILED
                            )
                        }
                        return@setOnSeekCompleteListener
                    }
                }
                emitState(token.sessionId)
            }

            player.setOnCompletionListener {
                if (isTokenStale(token)) return@setOnCompletionListener
                pendingStartAfterSeek = false
                stopProgressTicker()
                currentPositionMs = currentDurationMs
                currentState = PlaybackContract.STATE_COMPLETED
                emitState(token.sessionId)
            }

            player.setOnErrorListener { _, _, _ ->
                if (isTokenStale(token)) return@setOnErrorListener true
                handleRuntimePlaybackError(token.sessionId, PlaybackContract.ERR_PLAYBACK_FAILED)
                true
            }

            FileInputStream(file).use { fis ->
                player.setDataSource(fis.fd)
            }
            schedulePrepareTimeout(token)
            player.prepareAsync()
        } catch (_: Throwable) {
            cancelPrepareTimeout()
            releaseOwnedPlayerResources(player, targetSurface, entry, preview)
            currentErrorCode = PlaybackContract.ERR_PLAYBACK_FAILED
            currentState = PlaybackContract.STATE_ERROR
            emitError(token.sessionId, PlaybackContract.ERR_PLAYBACK_FAILED)
        }
    }

    private fun releaseOwnedPlayerResources(
        player: MediaPlayer,
        targetSurface: Surface?,
        entry: TextureRegistry.SurfaceTextureEntry?,
        preview: OwnedPreview?
    ) {
        try {
            player.setOnPreparedListener(null)
            player.setOnVideoSizeChangedListener(null)
            player.setOnSeekCompleteListener(null)
            player.setOnCompletionListener(null)
            player.setOnErrorListener(null)
            player.release()
        } catch (_: Throwable) {
        }
        try {
            targetSurface?.release()
        } catch (_: Throwable) {
        }
        try {
            entry?.release()
        } catch (_: Throwable) {
        }
        if (mediaPlayer === player) mediaPlayer = null
        if (surface === targetSurface) surface = null
        if (surfaceTextureEntry === entry) surfaceTextureEntry = null
        currentTextureId = null
        currentVideoWidth = 0
        currentVideoHeight = 0
        if (preview != null) {
            previewGenerator.cleanupOwnedPreview(preview.file, preview.dir)
            if (ownedPreview === preview) {
                ownedPreview = null
            }
        }
    }

    private fun schedulePrepareTimeout(token: OpenToken) {
        cancelPrepareTimeout()
        val timeoutRunnable = Runnable {
            activePrepareTimeout = null
            if (isTokenStale(token) || currentState != PlaybackContract.STATE_LOADING) {
                return@Runnable
            }
            handleRuntimePlaybackError(token.sessionId, PlaybackContract.ERR_PLAYBACK_FAILED)
        }
        activePrepareTimeout = timeoutRunnable
        mainHandler.postDelayed(timeoutRunnable, PlaybackContract.PREPARE_TIMEOUT_MS)
    }

    private fun cancelPrepareTimeout() {
        activePrepareTimeout?.let { mainHandler.removeCallbacks(it) }
        activePrepareTimeout = null
    }

    private fun handleRuntimePlaybackError(sessionId: String, errorCode: String) {
        teardownMediaResources()
        currentErrorCode = errorCode
        currentState = PlaybackContract.STATE_ERROR
        emitError(sessionId, errorCode)
    }

    private fun teardownActiveSession() {
        activeRevision++
        activeToken?.cancel()
        activeToken = null
        workerExecutor.purge()
        teardownMediaResources()
        activeSessionId = null
        activeOpenKind = null
        activeOpenRef = null
        currentState = PlaybackContract.STATE_CLOSED
        currentMediaType = null
        currentTextureId = null
        currentDurationMs = 0L
        currentPositionMs = 0L
        currentVideoWidth = 0
        currentVideoHeight = 0
        currentErrorCode = null
    }

    private fun teardownMediaResources() {
        pendingStartAfterSeek = false
        cancelPrepareTimeout()
        stopProgressTicker()
        try {
            mediaPlayer?.setOnPreparedListener(null)
            mediaPlayer?.setOnVideoSizeChangedListener(null)
            mediaPlayer?.setOnSeekCompleteListener(null)
            mediaPlayer?.setOnCompletionListener(null)
            mediaPlayer?.setOnErrorListener(null)
            mediaPlayer?.release()
        } catch (_: Throwable) {
        }
        mediaPlayer = null

        try {
            surface?.release()
        } catch (_: Throwable) {
        }
        surface = null

        try {
            surfaceTextureEntry?.release()
        } catch (_: Throwable) {
        }
        surfaceTextureEntry = null

        currentTextureId = null
        currentVideoWidth = 0
        currentVideoHeight = 0

        ownedPreview?.let { previewGenerator.cleanupOwnedPreview(it.file, it.dir) }
        ownedPreview = null
    }

    private fun startProgressTicker() {
        stopProgressTicker()
        mainHandler.postDelayed(progressRunnable, PlaybackContract.PROGRESS_INTERVAL_MS)
    }

    private fun stopProgressTicker() {
        mainHandler.removeCallbacks(progressRunnable)
    }

    private fun isTokenStale(token: OpenToken): Boolean =
        isDisposed ||
            token.isCancelled() ||
            activeToken !== token ||
            activeSessionId != token.sessionId ||
            activeRevision != token.revision ||
            closedSessions.contains(token.sessionId)

    private fun isPreparedState(): Boolean =
        currentState == PlaybackContract.STATE_READY ||
            currentState == PlaybackContract.STATE_PLAYING ||
            currentState == PlaybackContract.STATE_PAUSED ||
            currentState == PlaybackContract.STATE_COMPLETED

    private fun recordClosedSession(sessionId: String) {
        if (!closedSessions.contains(sessionId)) {
            if (closedSessions.size >= MAX_CLOSED_SESSION_HISTORY) {
                closedSessions.removeFirst()
            }
            closedSessions.addLast(sessionId)
        }
    }

    private fun buildAckMap(sessionId: String, state: String): Map<String, Any?> = mapOf(
        PlaybackContract.ARG_VERSION to PlaybackContract.PROTOCOL_VERSION,
        PlaybackContract.ARG_SESSION_ID to sessionId,
        PlaybackContract.KEY_STATE to state,
        PlaybackContract.KEY_MEDIA_TYPE to currentMediaType,
        PlaybackContract.KEY_TEXTURE_ID to currentTextureId
    )

    private fun emitState(sessionId: String) {
        val sink = eventSink ?: return
        sink.success(
            mapOf(
                PlaybackContract.ARG_VERSION to PlaybackContract.PROTOCOL_VERSION,
                PlaybackContract.ARG_SESSION_ID to sessionId,
                PlaybackContract.KEY_STATE to currentState,
                PlaybackContract.KEY_MEDIA_TYPE to currentMediaType,
                PlaybackContract.KEY_TEXTURE_ID to currentTextureId,
                PlaybackContract.KEY_DURATION_MS to currentDurationMs,
                PlaybackContract.KEY_POSITION_MS to currentPositionMs,
                PlaybackContract.KEY_VIDEO_WIDTH to currentVideoWidth,
                PlaybackContract.KEY_VIDEO_HEIGHT to currentVideoHeight,
                PlaybackContract.KEY_ERROR_CODE to null
            )
        )
    }

    private fun emitError(sessionId: String, errorCode: String) {
        val sink = eventSink ?: return
        sink.success(
            mapOf(
                PlaybackContract.ARG_VERSION to PlaybackContract.PROTOCOL_VERSION,
                PlaybackContract.ARG_SESSION_ID to sessionId,
                PlaybackContract.KEY_STATE to PlaybackContract.STATE_ERROR,
                PlaybackContract.KEY_MEDIA_TYPE to currentMediaType,
                PlaybackContract.KEY_TEXTURE_ID to currentTextureId,
                PlaybackContract.KEY_DURATION_MS to currentDurationMs,
                PlaybackContract.KEY_POSITION_MS to currentPositionMs,
                PlaybackContract.KEY_VIDEO_WIDTH to currentVideoWidth,
                PlaybackContract.KEY_VIDEO_HEIGHT to currentVideoHeight,
                PlaybackContract.KEY_ERROR_CODE to errorCode
            )
        )
    }

    private companion object {
        const val MAX_CLOSED_SESSION_HISTORY = 32
        const val MAX_QUEUED_WORKER_TASKS = 16
    }
}
