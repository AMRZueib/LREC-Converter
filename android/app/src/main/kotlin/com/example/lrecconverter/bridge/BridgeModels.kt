package com.example.lrecconverter.bridge

/**
 * Lifecycle states of a conversion attempt.
 */
enum class AttemptState(val wireName: String, val isTerminal: Boolean) {
    QUEUED("queued", false),
    RUNNING("running", false),
    CANCELLING("cancelling", false),
    SUCCEEDED("succeeded", true),
    FAILED("failed", true),
    CANCELLED("cancelled", true);

    companion object {
        fun fromWire(value: String): AttemptState = entries.first { it.wireName == value }
    }
}

/**
 * Typed request-level exception mapped to a Flutter PlatformException.
 */
class BridgeRequestException(
    val code: String,
    override val message: String,
) : RuntimeException(message)

/**
 * Sanitized terminal error attached to a failed attempt.
 */
data class AttemptError(
    val code: String,
    val message: String,
    val stage: String? = null,
) {
    fun toWireMap(): Map<String, Any?> = buildMap {
        put("code", code)
        put("message", message)
        if (stage != null) {
            put("stage", stage)
        }
    }
}

/**
 * Opaque terminal result attached to a succeeded attempt.
 * Never contains raw filesystem paths or media bytes.
 */
data class AttemptResult(
    val format: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val outputRef: String,
) {
    fun toWireMap(): Map<String, Any?> = mapOf(
        "format" to format,
        "durationMs" to durationMs,
        "sizeBytes" to sizeBytes,
        "outputRef" to outputRef,
    )
}

/**
 * Immutable snapshot of a single conversion attempt.
 */
data class AttemptSnapshot(
    val jobId: String,
    val attemptId: String,
    val sourceRef: String,
    val destinationRef: String,
    val format: String,
    val state: AttemptState,
    val stage: String,
    val revision: Long,
    val progress: Int?,
    val result: AttemptResult?,
    val error: AttemptError?,
) {
    fun toWireMap(): Map<String, Any?> = mapOf(
        "jobId" to jobId,
        "attemptId" to attemptId,
        "sourceRef" to sourceRef,
        "destinationRef" to destinationRef,
        "format" to format,
        "state" to state.wireName,
        "stage" to stage,
        "revision" to revision,
        "progress" to progress,
        "result" to result?.toWireMap(),
        "error" to error?.toWireMap(),
    )
}

/**
 * Capabilities reported honestly by the Batch 04 bridge subset.
 */
data class BridgeCapabilities(
    val contractVersion: Int,
    val hostEpoch: Long,
    val syntheticEnabled: Boolean,
    val supportedFormats: List<String>,
    val syntheticSources: List<String>,
    val syntheticDestinations: List<String>,
    val maxRetainedAttempts: Int,
    val maxActiveAttempts: Int,
    val features: Map<String, Boolean>,
) {
    fun toWireMap(): Map<String, Any?> = mapOf(
        "contractVersion" to contractVersion,
        "hostEpoch" to hostEpoch,
        "syntheticEnabled" to syntheticEnabled,
        "supportedFormats" to supportedFormats,
        "syntheticSources" to syntheticSources,
        "syntheticDestinations" to syntheticDestinations,
        "maxRetainedAttempts" to maxRetainedAttempts,
        "maxActiveAttempts" to maxActiveAttempts,
        "features" to features,
    )
}

/**
 * Snapshot response for getSnapshot.
 */
data class BridgeSnapshot(
    val contractVersion: Int,
    val hostEpoch: Long,
    val revision: Long,
    val attempts: List<AttemptSnapshot>,
) {
    fun toWireMap(): Map<String, Any?> = mapOf(
        "contractVersion" to contractVersion,
        "hostEpoch" to hostEpoch,
        "revision" to revision,
        "attempts" to attempts.map { it.toWireMap() },
    )
}

/**
 * Response for cancelOperation.
 */
data class CancelResponse(
    val status: String,
    val tooLate: Boolean,
    val attempt: AttemptSnapshot,
) {
    fun toWireMap(): Map<String, Any?> = mapOf(
        "status" to status,
        "tooLate" to tooLate,
        "attempt" to attempt.toWireMap(),
    )
}
