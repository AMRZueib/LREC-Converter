package com.example.lrecconverter.playback

/**
 * Wire protocol constants, validation limits, and safe error codes for the
 * Batch 06 Android playback plugin.
 */
internal object PlaybackContract {
    const val METHOD_CHANNEL = "com.example.lrecconverter/playback"
    const val EVENT_CHANNEL = "com.example.lrecconverter/playback_events"
    const val PROTOCOL_VERSION = 1

    const val METHOD_GET_CAPABILITIES = "getCapabilities"
    const val METHOD_OPEN_PREVIEW = "openPreview"
    const val METHOD_OPEN_OUTPUT = "openOutput"
    const val METHOD_PLAY = "play"
    const val METHOD_PAUSE = "pause"
    const val METHOD_SEEK = "seek"
    const val METHOD_REPLAY = "replay"
    const val METHOD_CLOSE = "close"

    const val ARG_VERSION = "version"
    const val ARG_SESSION_ID = "sessionId"
    const val ARG_SOURCE_REF = "sourceRef"
    const val ARG_OUTPUT_REF = "outputRef"
    const val ARG_POSITION_MS = "positionMs"

    const val KEY_ENABLED = "enabled"
    const val KEY_SUPPORTS_PREVIEW = "supportsPreview"
    const val KEY_SUPPORTS_OUTPUT = "supportsOutput"
    const val KEY_STATE = "state"
    const val KEY_MEDIA_TYPE = "mediaType"
    const val KEY_TEXTURE_ID = "textureId"
    const val KEY_DURATION_MS = "durationMs"
    const val KEY_POSITION_MS = "positionMs"
    const val KEY_VIDEO_WIDTH = "videoWidth"
    const val KEY_VIDEO_HEIGHT = "videoHeight"
    const val KEY_ERROR_CODE = "errorCode"

    const val STATE_LOADING = "loading"
    const val STATE_READY = "ready"
    const val STATE_PLAYING = "playing"
    const val STATE_PAUSED = "paused"
    const val STATE_COMPLETED = "completed"
    const val STATE_ERROR = "error"
    const val STATE_DISABLED = "disabled"
    const val STATE_CLOSED = "closed"

    const val MEDIA_TYPE_VIDEO = "video"
    const val MEDIA_TYPE_AUDIO = "audio"

    const val ERR_PLAYBACK_DISABLED = "PLAYBACK_DISABLED"
    const val ERR_INVALID_REQUEST = "INVALID_REQUEST"
    const val ERR_OUTPUT_UNAVAILABLE = "OUTPUT_UNAVAILABLE"
    const val ERR_MISSING_REQUIRED_TRACK = "MISSING_REQUIRED_TRACK"
    const val ERR_PREVIEW_FAILED = "PREVIEW_FAILED"
    const val ERR_PLAYBACK_FAILED = "PLAYBACK_FAILED"

    const val SOURCE_SYNTHETIC_TONE = "synthetic:tone"
    const val SOURCE_SYNTHETIC_SLOW = "synthetic:slow"
    const val SOURCE_SYNTHETIC_MISSING_TRACK = "synthetic:missingTrack"

    const val MAX_SESSION_ID_LENGTH = 64
    const val MAX_REF_LENGTH = 64
    const val PROGRESS_INTERVAL_MS = 200L
    const val PREPARE_TIMEOUT_MS = 10_000L

    val SESSION_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    val OUTPUT_REF_REGEX = Regex("^out_[0-9a-f]{32}$")
    val ALLOWED_FORMATS = setOf("mp4", "mp3")
}
