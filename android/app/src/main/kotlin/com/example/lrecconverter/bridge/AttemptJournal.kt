package com.example.lrecconverter.bridge

/**
 * Synchronous persistence seam for conversion attempts.
 * Implementations must be constructed lazily off the main thread.
 */
interface AttemptJournal {
    /**
     * Loads up to [limit] most recent attempts in durable order, reconciling any
     * interrupted in-flight attempts against [commitJournal] and holding any
     * previously queued attempts until explicit user start.
     */
    fun loadBoundedReopen(
        limit: Int = DEFAULT_RETAINED_ATTEMPTS,
        commitJournal: CommitJournal,
        outputStorage: OutputStorage,
    ): ReopenResult

    /**
     * Durably admits a new attempt before acknowledgement.
     * Idempotent on [AttemptSnapshot.attemptId]: returns the existing snapshot if already admitted.
     */
    fun admit(snapshot: AttemptSnapshot): AdmitOutcome

    /**
     * Atomically claims the next queued attempt in durable FIFO order before the worker starts.
     */
    fun claimNextQueued(nextRevision: Long, stage: String): AttemptSnapshot?

    /**
     * Persists a non-terminal stage/checkpoint or state transition under the single owner revision.
     */
    fun updateCheckpoint(snapshot: AttemptSnapshot)

    /**
     * Persists a terminal state ([AttemptState.SUCCEEDED], [AttemptState.FAILED], [AttemptState.CANCELLED]).
     */
    fun persistTerminal(snapshot: AttemptSnapshot)

    /**
     * FR-10: Removes the attempt record from durable history.
     * Does NOT delete any completed output file on disk.
     */
    fun removeRecord(attemptId: String): Boolean

    /**
     * Reads a single attempt snapshot by [attemptId], if present.
     */
    fun getByAttemptId(attemptId: String): AttemptSnapshot?

    companion object {
        const val DEFAULT_RETAINED_ATTEMPTS = 32
        const val STAGE_HELD_ON_REOPEN = "held_on_reopen"
        const val ERROR_CODE_INTERRUPTED = "attempt_interrupted"
        const val ERROR_CODE_OUTPUT_MISSING = "output_missing"
        const val ERROR_CODE_OUTPUT_CORRUPT = "output_corrupt"
    }
}

sealed interface AdmitOutcome {
    data class Admitted(val snapshot: AttemptSnapshot) : AdmitOutcome
    data class Duplicate(val existing: AttemptSnapshot) : AdmitOutcome
}

data class ReopenResult(
    val snapshots: List<AttemptSnapshot>,
    val maxRevision: Long,
    val heldQueuedAttemptIds: Set<String>,
)
