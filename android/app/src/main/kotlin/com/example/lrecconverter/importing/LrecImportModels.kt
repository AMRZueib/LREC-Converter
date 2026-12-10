package com.example.lrecconverter.importing

import java.io.InputStream

/**
 * Safe, non-PII failure codes returned across the platform channel and native seams.
 * Never include raw URIs, filesystem paths, or filenames in these codes or exception messages.
 */
enum class LrecImportFailureCode {
    UNSUPPORTED_SCHEME,
    PERMISSION_DENIED,
    OPEN_FAILED,
    EMPTY_INPUT,
    UNKNOWN_FORMAT,
    UNSUPPORTED_LREC,
    CORRUPT_LREC,
    DECODER_LIMIT_EXCEEDED,
    IO_ERROR,
    INVALID_LREC_FORMAT,
    NO_MEDIA_TRACKS,
    ITEM_LIMIT_EXCEEDED,
    CANCELLED,
    INSPECTION_FAILED;

    companion object {
        fun fromLrecExceptionCode(rawCode: String?): LrecImportFailureCode =
            when (rawCode?.uppercase()) {
                "EMPTY_INPUT" -> EMPTY_INPUT
                "UNKNOWN_FORMAT", "NOT_LREC_OR_UNSUPPORTED_FORMAT" -> UNKNOWN_FORMAT
                "UNSUPPORTED_LREC" -> UNSUPPORTED_LREC
                "CORRUPT_LREC" -> CORRUPT_LREC
                "DECODER_LIMIT_EXCEEDED" -> DECODER_LIMIT_EXCEEDED
                "IO_ERROR" -> IO_ERROR
                "CANCELLED" -> CANCELLED
                else -> INSPECTION_FAILED
            }
    }
}

enum class LrecImportBatchStatus(val wireValue: String) {
    COMPLETED("completed"),
    CANCELLED("cancelled"),
}

data class LrecDimensions(
    val width: Int,
    val height: Int,
) {
    fun toChannelMap(): Map<String, Any> = mapOf(
        "width" to width,
        "height" to height,
    )
}

/**
 * Mirrors the fields exposed by existing `LrecInspector().inspect(...) : LrecInspectionResult`.
 */
data class LrecInspectionSnapshot(
    val productName: String?,
    val productVersion: String?,
    val estimatedDurationMs: Long?,
    val minTimestampMs: Long?,
    val maxTimestampMs: Long?,
    val screenWidth: Int?,
    val screenHeight: Int?,
    val hasScreenTrack: Boolean,
    val hasAudioCandidateTrack: Boolean,
    val totalPackets: Int,
    val totalBytesRead: Long,
    val latestPacketIsMedia: Boolean = false,
) {
    fun resolvedDurationMs(): Long? {
        if (estimatedDurationMs != null && estimatedDurationMs >= 0L) {
            return estimatedDurationMs
        }
        val minTs = minTimestampMs
        val maxTs = maxTimestampMs
        return if (minTs != null && maxTs != null && maxTs >= minTs) {
            maxTs - minTs
        } else {
            null
        }
    }

    fun resolvedDimensions(): LrecDimensions? {
        val w = screenWidth
        val h = screenHeight
        return if (w != null && h != null && w > 0 && h > 0) {
            LrecDimensions(w, h)
        } else {
            null
        }
    }
}

/**
 * Adapter seam around existing `LrecInspector().inspect(input, cancellationCheck)`.
 */
fun interface LrecContentInspector {
    fun inspect(input: InputStream, cancellationCheck: () -> Boolean): LrecInspectionSnapshot
}

/**
 * Per-item response returned to Flutter.
 * Never contains raw URIs; [displayName] is included only when safely resolved from OpenableColumns.
 */
data class LrecImportedItem(
    val sourceRef: String?,
    val displayName: String?,
    val durationMs: Long?,
    val dimensions: LrecDimensions?,
    val isAudioCandidate: Boolean,
    val hasScreen: Boolean,
    val failureCode: LrecImportFailureCode? = null,
    val productName: String? = null,
    val productVersion: String? = null,
    val totalPackets: Int = 0,
    val totalBytesRead: Long = 0L,
) {
    val isSuccess: Boolean get() = sourceRef != null && failureCode == null

    fun toChannelMap(): Map<String, Any?> = mapOf(
        "sourceRef" to sourceRef,
        "displayName" to displayName,
        "durationMs" to durationMs,
        "dimensions" to dimensions?.toChannelMap(),
        "isAudioCandidate" to isAudioCandidate,
        "hasScreen" to hasScreen,
        "failureCode" to failureCode?.name,
        "productName" to productName,
        "productVersion" to productVersion,
        "totalPackets" to totalPackets,
        "totalBytesRead" to totalBytesRead,
    )
}

data class LrecImportBatchResult(
    val status: LrecImportBatchStatus,
    val items: List<LrecImportedItem>,
    val requestedCount: Int,
    val truncatedCount: Int,
) {
    fun toChannelMap(): Map<String, Any> = mapOf(
        "status" to status.wireValue,
        "items" to items.map { it.toChannelMap() },
        "requestedCount" to requestedCount,
        "truncatedCount" to truncatedCount,
    )
}
