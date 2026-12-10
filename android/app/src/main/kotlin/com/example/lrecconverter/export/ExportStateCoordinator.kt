package com.example.lrecconverter.export

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates single-flight export operations, activity lifecycle transitions,
 * cancellation, and single-shot reply guarantees.
 */
class ExportStateCoordinator<TResult, TSource>(
    private val deliverSuccess: (TResult, Any?) -> Unit,
    private val deliverError: (TResult, String, String, Any?) -> Unit,
) {
    private val lock = Any()
    private var inFlight = false
    private var awaitingChooser = false
    private var pendingResult: TResult? = null
    private var pendingSource: TSource? = null
    private var replied = false
    val cancelled = AtomicBoolean(false)

    fun tryStart(result: TResult): Boolean {
        synchronized(lock) {
            if (inFlight) {
                deliverError(result, "OPERATION_IN_PROGRESS", "An export operation is already in progress.", null)
                return false
            }
            inFlight = true
            awaitingChooser = false
            pendingResult = result
            pendingSource = null
            replied = false
            cancelled.set(false)
            return true
        }
    }

    fun markAwaitingChooser(source: TSource) {
        synchronized(lock) {
            pendingSource = source
            awaitingChooser = true
        }
    }

    fun takePendingSourceOnChooserResult(): TSource? {
        synchronized(lock) {
            awaitingChooser = false
            return pendingSource
        }
    }

    fun requestCancel(): Boolean {
        synchronized(lock) {
            if (!inFlight) {
                return false
            }
            cancelled.set(true)
            return true
        }
    }

    fun isAwaitingChooser(): Boolean = synchronized(lock) { awaitingChooser }

    fun replySuccessOnce(payload: Any? = null): Boolean {
        val target: TResult?
        synchronized(lock) {
            if (replied || pendingResult == null) {
                return false
            }
            replied = true
            target = pendingResult
            resetLocked()
        }
        deliverSuccess(target!!, payload)
        return true
    }

    fun replyErrorOnce(code: String, message: String, details: Any? = null): Boolean {
        val target: TResult?
        synchronized(lock) {
            if (replied || pendingResult == null) {
                return false
            }
            replied = true
            target = pendingResult
            resetLocked()
        }
        deliverError(target!!, code, message, details)
        return true
    }

    /**
     * Called when the host Activity is permanently detached (not a config change).
     * Cancels any in-flight I/O and replies once with ACTIVITY_DETACHED.
     */
    fun onPermanentDetach() {
        cancelled.set(true)
        replyErrorOnce("ACTIVITY_DETACHED", "Activity detached before export completed.")
    }

    private fun resetLocked() {
        inFlight = false
        awaitingChooser = false
        pendingResult = null
        pendingSource = null
    }
}
