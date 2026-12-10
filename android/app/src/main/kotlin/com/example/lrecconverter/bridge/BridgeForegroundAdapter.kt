package com.example.lrecconverter.bridge

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Snapshot-derived state rendered by [MediaConversionForegroundService].
 */
data class ServiceNotificationState(
    val hostEpoch: Long,
    val activeJobId: String?,
    val activeAttemptId: String?,
    val activeState: AttemptState?,
    val progress: Int?,
    val queuedCount: Int,
    val runningCount: Int,
    val cancellingCount: Int
) {
    val totalRemaining: Int get() = queuedCount + runningCount + cancellingCount
    val isIdle: Boolean get() = totalRemaining == 0
}

/**
 * Reusable adapter connecting [ConversionBridgePort] (i.e. `BridgeHost`) to
 * [MediaConversionForegroundService] without touching Flutter's EventSink publisher.
 */
class BridgeForegroundAdapter(
    private val bridge: ConversionBridgePort,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val minProgressIntervalMs: Long = 500L,
    private val onStateForNotification: (ServiceNotificationState) -> Unit,
    private val onStopRequested: () -> Unit,
    private val onSnapshotForCompletion: (BridgeSnapshot) -> Unit = {},
) : ForegroundExecutionGate, BridgeStateListener {

    private val attached = AtomicBoolean(false)
    private val permitEnabled = AtomicBoolean(false)

    private var lastEmitMs: Long = 0L
    private var lastEmittedState: ServiceNotificationState? = null
    private val emitLock = Any()

    override fun isClaimPermitted(): Boolean = permitEnabled.get()

    /**
     * Attaches this adapter as a dedicated state listener and execution gate.
     * Permit remains disabled until [onForegroundStarted] is called after `startForeground`.
     */
    fun attach() {
        if (!attached.compareAndSet(false, true)) return
        permitEnabled.set(false)
        bridge.setForegroundGate(this)
        bridge.addStateListener(this)
        onSnapshotChanged(bridge.getSnapshot())
    }

    /**
     * Detaches listener and clears the execution gate.
     */
    fun detach() {
        if (!attached.compareAndSet(true, false)) return
        permitEnabled.set(false)
        bridge.removeStateListener(this)
        bridge.setForegroundGate(null)
    }

    /**
     * Must be called ONLY after `Service.startForeground(...)` succeeds.
     * Enables head-claim permit and resumes any previously held queue.
     */
    fun onForegroundStarted() {
        permitEnabled.set(true)
        bridge.resumeQueue(emptyMap())
        onSnapshotChanged(bridge.getSnapshot())
    }

    /**
     * Disables permit immediately to prevent new head claims during shutdown.
     */
    fun onForegroundStopping() {
        permitEnabled.set(false)
    }

    /**
     * Handles Android 14+/15+ `Service.onTimeout(startId, fgsType)`:
     * 1. Disables permit and holds the queue so no new claims occur.
     * 2. Cooperatively cancels the active attempt unless it is already past commit.
     */
    fun onTimeout() {
        permitEnabled.set(false)
        bridge.holdQueue("fgs_timeout")

        val snapshot = bridge.getSnapshot()
        val running = snapshot.attempts.firstOrNull { it.state == AttemptState.RUNNING }
        if (running != null) {
            bridge.cancelOperation(
                mapOf(
                    "jobId" to running.jobId,
                    "attemptId" to running.attemptId,
                    "reason" to "fgs_timeout"
                )
            )
        }
    }

    /**
     * Handles a notification Cancel action.
     * Rejects stale intents whose `jobId`, `attemptId`, or `hostEpoch` no longer match
     * an active attempt, preventing a stale notification button from cancelling a later job.
     *
     * @return true if the cancel request was accepted, false if rejected as stale.
     */
    fun requestCancelFromNotification(
        jobId: String?,
        attemptId: String?,
        hostEpoch: Long
    ): Boolean {
        if (jobId.isNullOrBlank() || attemptId.isNullOrBlank()) return false

        val snapshot = bridge.getSnapshot()
        if (snapshot.hostEpoch != hostEpoch) {
            return false
        }

        val target = snapshot.attempts.firstOrNull {
            it.jobId == jobId &&
                it.attemptId == attemptId &&
                it.state == AttemptState.RUNNING
        } ?: return false

        bridge.cancelOperation(
            mapOf(
                "jobId" to target.jobId,
                "attemptId" to target.attemptId,
                "reason" to "notification_cancel"
            )
        )
        return true
    }

    /**
     * Re-checks the latest snapshot under [emitLock] before stopping the service
     * so we do not stop right before a racing new admission.
     */
    fun isSafeToStop(): Boolean {
        val latest = bridge.getSnapshot()
        return latest.attempts.none {
            it.state == AttemptState.QUEUED ||
                it.state == AttemptState.RUNNING ||
                it.state == AttemptState.CANCELLING
        }
    }

    override fun onSnapshotChanged(snapshot: BridgeSnapshot) {
        onSnapshotForCompletion(snapshot)
        val projected = project(snapshot)

        var shouldEmit = false
        var shouldStop = false

        synchronized(emitLock) {
            val now = clockMs()
            val prev = lastEmittedState
            val structuralChange = prev == null ||
                prev.hostEpoch != projected.hostEpoch ||
                prev.activeJobId != projected.activeJobId ||
                prev.activeAttemptId != projected.activeAttemptId ||
                prev.activeState != projected.activeState ||
                prev.totalRemaining != projected.totalRemaining

            if (projected.isIdle && permitEnabled.get()) {
                shouldStop = true
                lastEmittedState = projected
                lastEmitMs = now
            } else if (structuralChange || (now - lastEmitMs) >= minProgressIntervalMs) {
                shouldEmit = true
                lastEmittedState = projected
                lastEmitMs = now
            }
        }

        if (shouldEmit) {
            onStateForNotification(projected)
        }
        if (shouldStop && isSafeToStop()) {
            onStopRequested()
        }
    }

    private fun project(snapshot: BridgeSnapshot): ServiceNotificationState {
        var queued = 0
        var running = 0
        var cancelling = 0
        var active: AttemptSnapshot? = null

        for (attempt in snapshot.attempts) {
            when (attempt.state) {
                AttemptState.QUEUED -> queued++
                AttemptState.RUNNING -> {
                    running++
                    if (active == null) active = attempt
                }
                AttemptState.CANCELLING -> {
                    cancelling++
                    if (active == null) active = attempt
                }
                AttemptState.SUCCEEDED,
                AttemptState.FAILED,
                AttemptState.CANCELLED -> Unit
            }
        }

        return ServiceNotificationState(
            hostEpoch = snapshot.hostEpoch,
            activeJobId = active?.jobId,
            activeAttemptId = active?.attemptId,
            activeState = active?.state,
            progress = active?.progress?.coerceIn(0, 100),
            queuedCount = queued,
            runningCount = running,
            cancellingCount = cancelling
        )
    }

}
