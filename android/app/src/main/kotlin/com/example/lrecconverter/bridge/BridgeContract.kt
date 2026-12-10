package com.example.lrecconverter.bridge

/**
 * Stable wire contract constants and request validation helpers for the Batch 04
 * Android-Flutter native bridge.
 */
object BridgeContract {
    const val CONTRACT_VERSION = 1

    const val METHOD_CHANNEL_NAME = "com.example.lrecconverter/bridge/methods"
    const val EVENT_CHANNEL_NAME = "com.example.lrecconverter/bridge/events"

    // Method names
    const val METHOD_GET_CAPABILITIES = "getCapabilities"
    const val METHOD_ENQUEUE_CONVERSION = "enqueueConversion"
    const val METHOD_GET_SNAPSHOT = "getSnapshot"
    const val METHOD_CANCEL_OPERATION = "cancelOperation"

    // Request error codes (PlatformException codes)
    const val ERR_CONTRACT_MISMATCH = "CONTRACT_MISMATCH"
    const val ERR_INVALID_REQUEST = "INVALID_REQUEST"
    const val ERR_ID_CONFLICT = "ID_CONFLICT"
    const val ERR_NOT_FOUND = "NOT_FOUND"
    const val ERR_CAPACITY_EXCEEDED = "CAPACITY_EXCEEDED"
    const val ERR_SYNTHETIC_DISABLED = "SYNTHETIC_DISABLED"

    // Terminal attempt error codes (sanitized, stable, ADR-004)
    const val ATTEMPT_ERR_MISSING_REQUIRED_TRACK = "MISSING_REQUIRED_TRACK"
    const val ATTEMPT_ERR_INVALID_INPUT = "INVALID_INPUT"
    const val ATTEMPT_ERR_OUTPUT_CONFLICT = "OUTPUT_CONFLICT"
    const val ATTEMPT_ERR_OUTPUT_COMMIT_FAILED = "OUTPUT_COMMIT_FAILED"
    const val ATTEMPT_ERR_CLEANUP_FAILED = "CLEANUP_FAILED"
    const val ATTEMPT_ERR_ENCODING_FAILED = "ENCODING_FAILED"
    const val ATTEMPT_ERR_INTERNAL = "INTERNAL_ERROR"

    // Synthetic allowlists
    const val SOURCE_SYNTHETIC_TONE = "synthetic:tone"
    const val SOURCE_SYNTHETIC_SLOW = "synthetic:slow"
    const val SOURCE_SYNTHETIC_MISSING_TRACK = "synthetic:missingTrack"
    const val DEST_SYNTHETIC_PRIVATE = "synthetic:private"

    const val FORMAT_MP3 = "mp3"
    const val FORMAT_MP4 = "mp4"

    val ALLOWED_SYNTHETIC_SOURCES: Set<String> = setOf(
        SOURCE_SYNTHETIC_TONE,
        SOURCE_SYNTHETIC_SLOW,
        SOURCE_SYNTHETIC_MISSING_TRACK,
    )

    val ALLOWED_SYNTHETIC_DESTINATIONS: Set<String> = setOf(
        DEST_SYNTHETIC_PRIVATE,
    )

    val ALLOWED_FORMATS: Set<String> = setOf(
        FORMAT_MP3,
        FORMAT_MP4,
    )

    const val DEFAULT_MAX_RETAINED_ATTEMPTS = 32
    const val DEFAULT_PROGRESS_COALESCE_MS = 100L

    private const val MAX_ID_LENGTH = 64
    private const val MAX_REF_LENGTH = 128

    private val SAFE_ASCII_ID_REGEX = Regex("^[A-Za-z0-9._:-]+$")
    private val SAFE_ASCII_REF_REGEX = Regex("^[A-Za-z0-9._:-]+$")

    /**
     * Validates the contract version from the incoming MethodChannel argument map.
     * Throws [BridgeRequestException] with [ERR_CONTRACT_MISMATCH] if missing or unsupported.
     */
    fun requireSupportedVersion(args: Map<*, *>): Int {
        val raw = args["version"]
            ?: throw BridgeRequestException(
                ERR_CONTRACT_MISMATCH,
                "Missing required contract version.",
            )
        val exactVersion: Long = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> throw BridgeRequestException(
                ERR_CONTRACT_MISMATCH,
                "Contract version must be an integer.",
            )
        }
        if (exactVersion != CONTRACT_VERSION.toLong()) {
            throw BridgeRequestException(
                ERR_CONTRACT_MISMATCH,
                "Unsupported contract version: $exactVersion (expected $CONTRACT_VERSION).",
            )
        }
        return CONTRACT_VERSION
    }

    /**
     * Validates a required bounded ASCII identifier (jobId / attemptId).
     * Rejects null, non-string, empty, non-ASCII, path separators, '..', or whitespace.
     */
    fun requireValidId(args: Map<*, *>, fieldName: String): String {
        val raw = args[fieldName]
            ?: throw BridgeRequestException(ERR_INVALID_REQUEST, "Missing required field: $fieldName.")
        val value = raw as? String
            ?: throw BridgeRequestException(ERR_INVALID_REQUEST, "Field $fieldName must be a string.")
        return validateBoundedAscii(value, fieldName, MAX_ID_LENGTH, SAFE_ASCII_ID_REGEX)
    }

    /**
     * Validates an optional bounded ASCII identifier. Returns null if omitted or explicitly null.
     */
    fun optionalValidId(args: Map<*, *>, fieldName: String): String? {
        if (!args.containsKey(fieldName) || args[fieldName] == null) {
            return null
        }
        val value = args[fieldName] as? String
            ?: throw BridgeRequestException(ERR_INVALID_REQUEST, "Field $fieldName must be a string.")
        return validateBoundedAscii(value, fieldName, MAX_ID_LENGTH, SAFE_ASCII_ID_REGEX)
    }

    /**
     * Validates a required bounded ASCII reference (sourceRef / destinationRef).
     */
    fun requireValidRef(args: Map<*, *>, fieldName: String): String {
        val raw = args[fieldName]
            ?: throw BridgeRequestException(ERR_INVALID_REQUEST, "Missing required field: $fieldName.")
        val value = raw as? String
            ?: throw BridgeRequestException(ERR_INVALID_REQUEST, "Field $fieldName must be a string.")
        return validateBoundedAscii(value, fieldName, MAX_REF_LENGTH, SAFE_ASCII_REF_REGEX)
    }

    /**
     * Validates a required output format string.
     */
    fun requireValidFormat(args: Map<*, *>): String {
        val raw = args["format"]
            ?: throw BridgeRequestException(ERR_INVALID_REQUEST, "Missing required field: format.")
        val value = raw as? String
            ?: throw BridgeRequestException(ERR_INVALID_REQUEST, "Field format must be a string.")
        if (value !in ALLOWED_FORMATS) {
            throw BridgeRequestException(ERR_INVALID_REQUEST, "Unsupported format.")
        }
        return value
    }

    private fun validateBoundedAscii(
        value: String,
        fieldName: String,
        maxLength: Int,
        pattern: Regex,
    ): String {
        if (value.isEmpty() || value.length > maxLength) {
            throw BridgeRequestException(
                ERR_INVALID_REQUEST,
                "Field $fieldName length must be between 1 and $maxLength.",
            )
        }
        if (value.contains("..") || value.contains('/') || value.contains('\\')) {
            throw BridgeRequestException(
                ERR_INVALID_REQUEST,
                "Field $fieldName contains disallowed path characters.",
            )
        }
        if (!pattern.matches(value)) {
            throw BridgeRequestException(
                ERR_INVALID_REQUEST,
                "Field $fieldName must contain bounded ASCII identifier characters only.",
            )
        }
        return value
    }
}
