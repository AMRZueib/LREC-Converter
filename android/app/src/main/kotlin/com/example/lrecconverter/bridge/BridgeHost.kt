package com.example.lrecconverter.bridge

import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Receiver for serialized EventChannel payloads.
 */
fun interface EventPublisher {
    fun publish(event: Map<String, Any?>)
}

/**
 * Process-owned, thread-safe conversion host for Batch 04.
 *
 * All state mutations and event publications are serialized through [stateLock] and
 * [stateDispatcher] (Android main thread in production), while conversion I/O and encoding
 * execute on a dedicated serial background [workerExecutor].
 */
class BridgeHost(
    private val syntheticEnabled: Boolean,
    private val worker: ConversionWorker,
    private val stateDispatcher: StateDispatcher,
    private val workerExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lrec-bridge-worker").apply { isDaemon = true }
    },
    private val hostEpoch: Long = System.currentTimeMillis(),
    private val maxRetainedAttempts: Int = BridgeContract.DEFAULT_MAX_RETAINED_ATTEMPTS,
    private val progressCoalesceMs: Long = BridgeContract.DEFAULT_PROGRESS_COALESCE_MS,
    private val clockNanos: () -> Long = { System.nanoTime() },
    private val sourceAdmissionPredicate: ((String) -> Boolean)? = null,
    private val journal: AttemptJournal? = null,
    restored: ReopenResult? = null,
    private val removeOwnedOutput: ((AttemptSnapshot) -> Boolean)? = null,
    private val requireForegroundService: Boolean = false,
) {
    private val progressCoalesceNanos: Long =
        TimeUnit.MILLISECONDS.toNanos(progressCoalesceMs.coerceAtLeast(0L))

    private data class MutableAttempt(
        val jobId: String,
        val attemptId: String,
        val sourceRef: String,
        val destinationRef: String,
        val format: String,
        var state: AttemptState,
        var stage: String,
        var revision: Long,
        var progress: Int?,
        var lastKnownProgress: Int?,
        var lastProgressEmitNanos: Long,
        var result: AttemptResult?,
        var error: AttemptError?,
        var commitGranted: Boolean = false,
        val cancellationSignal: EncodingCancellationSignal = EncodingCancellationSignal(),
    ) {
        fun toSnapshot(): AttemptSnapshot = AttemptSnapshot(
            jobId = jobId,
            attemptId = attemptId,
            sourceRef = sourceRef,
            destinationRef = destinationRef,
            format = format,
            state = state,
            stage = stage,
            revision = revision,
            progress = progress,
            result = result,
            error = error,
        )
    }

    private val stateLock = Any()
    private val records = LinkedHashMap<String, MutableAttempt>()
    private val pendingQueue = ArrayDeque<MutableAttempt>()
    private var activeAttemptId: String? = null
    private var pumpScheduled: Boolean = false
    private var revision: Long = restored?.maxRevision ?: 0L
    private var queueOnHold = restored?.heldQueuedAttemptIds?.isNotEmpty() == true
    private var activePublisher: EventPublisher? = null
    private val stateListeners = CopyOnWriteArraySet<BridgeStateListener>()
    @Volatile private var foregroundGate: ForegroundExecutionGate? = null

    internal fun setForegroundGate(gate: ForegroundExecutionGate?) {
        foregroundGate = gate
    }

    internal fun addStateListener(listener: BridgeStateListener) { stateListeners.add(listener) }
    internal fun removeStateListener(listener: BridgeStateListener) { stateListeners.remove(listener) }

    init {
        for (snapshot in restored?.snapshots.orEmpty()) {
            val record = MutableAttempt(
                jobId = snapshot.jobId,
                attemptId = snapshot.attemptId,
                sourceRef = snapshot.sourceRef,
                destinationRef = snapshot.destinationRef,
                format = snapshot.format,
                state = snapshot.state,
                stage = snapshot.stage,
                revision = snapshot.revision,
                progress = snapshot.progress,
                lastKnownProgress = snapshot.progress,
                lastProgressEmitNanos = 0L,
                result = snapshot.result,
                error = snapshot.error,
            )
            records[record.attemptId] = record
            if (record.state == AttemptState.QUEUED) pendingQueue.addLast(record)
        }
    }

    /**
     * Attaches an EventChannel sink and immediately emits an authoritative full snapshot
     * before any subsequent delta updates.
     */
    fun attachPublisher(publisher: EventPublisher) {
        val snapshotEvent: Map<String, Any?>
        synchronized(stateLock) {
            activePublisher = publisher
            snapshotEvent = buildSnapshotEventLocked()
        }
        try {
            publisher.publish(snapshotEvent)
        } catch (_: Throwable) {
            detachPublisher(publisher)
        }
    }

    /**
     * Detaches the current EventChannel sink without stopping [BridgeHost] or active work.
     */
    fun detachPublisher(publisher: EventPublisher) {
        synchronized(stateLock) {
            if (activePublisher === publisher) {
                activePublisher = null
            }
        }
    }

    fun getCapabilities(args: Map<*, *>): BridgeCapabilities {
        BridgeContract.requireSupportedVersion(args)
        return BridgeCapabilities(
            contractVersion = BridgeContract.CONTRACT_VERSION,
            hostEpoch = hostEpoch,
            syntheticEnabled = syntheticEnabled,
            supportedFormats = if (syntheticEnabled || sourceAdmissionPredicate != null) {
                listOf(BridgeContract.FORMAT_MP3, BridgeContract.FORMAT_MP4)
            } else {
                emptyList()
            },
            syntheticSources = if (syntheticEnabled) {
                listOf(
                    BridgeContract.SOURCE_SYNTHETIC_TONE,
                    BridgeContract.SOURCE_SYNTHETIC_SLOW,
                    BridgeContract.SOURCE_SYNTHETIC_MISSING_TRACK,
                )
            } else {
                emptyList()
            },
            syntheticDestinations = if (syntheticEnabled) {
                listOf(BridgeContract.DEST_SYNTHETIC_PRIVATE)
            } else {
                emptyList()
            },
            maxRetainedAttempts = maxRetainedAttempts,
            maxActiveAttempts = 1,
            features = mapOf(
                "inspection" to (sourceAdmissionPredicate != null),
                "preview" to false,
                "reorder" to false,
                "retry" to false,
                "saf" to (sourceAdmissionPredicate != null),
                "backgroundService" to requireForegroundService,
                "restartPersistence" to (journal != null),
                "syntheticConversion" to syntheticEnabled,
            ),
        )
    }

    fun getSnapshot(args: Map<*, *>): BridgeSnapshot {
        BridgeContract.requireSupportedVersion(args)
        val jobIdFilter = BridgeContract.optionalValidId(args, "jobId")
        val attemptIdFilter = BridgeContract.optionalValidId(args, "attemptId")

        synchronized(stateLock) {
            val filtered = records.values
                .asSequence()
                .filter { jobIdFilter == null || it.jobId == jobIdFilter }
                .filter { attemptIdFilter == null || it.attemptId == attemptIdFilter }
                .map { it.toSnapshot() }
                .toList()
            return BridgeSnapshot(
                contractVersion = BridgeContract.CONTRACT_VERSION,
                hostEpoch = hostEpoch,
                revision = revision,
                attempts = filtered,
            )
        }
    }

    fun enqueueConversion(args: Map<*, *>): AttemptSnapshot {
        BridgeContract.requireSupportedVersion(args)
        val jobId = BridgeContract.requireValidId(args, "jobId")
        val attemptId = BridgeContract.requireValidId(args, "attemptId")
        val sourceRef = BridgeContract.requireValidRef(args, "sourceRef")
        val destinationRef = BridgeContract.requireValidRef(args, "destinationRef")
        val format = BridgeContract.requireValidFormat(args)

        val isSynthetic = sourceRef in BridgeContract.ALLOWED_SYNTHETIC_SOURCES
        if (!syntheticEnabled && (isSynthetic || sourceAdmissionPredicate == null)) {
            throw BridgeRequestException(
                BridgeContract.ERR_SYNTHETIC_DISABLED,
                "Synthetic conversions are disabled in release builds.",
            )
        }

        if (!isSynthetic && sourceAdmissionPredicate?.invoke(sourceRef) != true) {
            throw BridgeRequestException(
                BridgeContract.ERR_INVALID_REQUEST,
                "Unsupported sourceRef.",
            )
        }
        if (destinationRef !in BridgeContract.ALLOWED_SYNTHETIC_DESTINATIONS) {
            throw BridgeRequestException(
                BridgeContract.ERR_INVALID_REQUEST,
                "Unsupported destinationRef.",
            )
        }

        val admittedSnapshot: AttemptSnapshot
        val deltaEvent: Map<String, Any?>?
        val shouldSchedulePump: Boolean

        synchronized(stateLock) {
            val existing = records[attemptId]
            if (existing != null) {
                if (existing.jobId == jobId &&
                    existing.sourceRef == sourceRef &&
                    existing.destinationRef == destinationRef &&
                    existing.format == format
                ) {
                    return existing.toSnapshot()
                }
                throw BridgeRequestException(
                    BridgeContract.ERR_ID_CONFLICT,
                    "attemptId already exists with conflicting parameters.",
                )
            }

            val hasActiveForJob = records.values.any { it.jobId == jobId && !it.state.isTerminal }
            if (hasActiveForJob) {
                throw BridgeRequestException(
                    BridgeContract.ERR_ID_CONFLICT,
                    "Job already has an active attempt.",
                )
            }

            if (records.size >= maxRetainedAttempts) {
                throw BridgeRequestException(
                    BridgeContract.ERR_CAPACITY_EXCEEDED,
                    "Retained attempt capacity exceeded.",
                )
            }

            revision += 1L
            val record = MutableAttempt(
                jobId = jobId,
                attemptId = attemptId,
                sourceRef = sourceRef,
                destinationRef = destinationRef,
                format = format,
                state = AttemptState.QUEUED,
                stage = "queued",
                revision = revision,
                progress = null,
                lastKnownProgress = null,
                lastProgressEmitNanos = 0L,
                result = null,
                error = null,
            )
            admittedSnapshot = record.toSnapshot()
            if (!isSynthetic && journal != null) {
                when (val outcome = journal.admit(admittedSnapshot)) {
                    is AdmitOutcome.Admitted -> Unit
                    is AdmitOutcome.Duplicate -> {
                        val prior = outcome.existing
                        if (prior.jobId == jobId && prior.sourceRef == sourceRef &&
                            prior.destinationRef == destinationRef && prior.format == format
                        ) return prior
                        throw BridgeRequestException(BridgeContract.ERR_ID_CONFLICT, "Conflicting attempt.")
                    }
                }
            }
            records[attemptId] = record
            pendingQueue.addLast(record)
            if (!isSynthetic) queueOnHold = false
            deltaEvent = buildDeltaEventLocked(admittedSnapshot)
            shouldSchedulePump = !queueOnHold && activeAttemptId == null && !pumpScheduled
            if (shouldSchedulePump) {
                pumpScheduled = true
            }
        }

        publishEvent(deltaEvent)

        if (shouldSchedulePump) {
            dispatchPump()
        }

        return admittedSnapshot
    }

    fun resumeQueue(args: Map<*, *>) {
        BridgeContract.requireSupportedVersion(args)
        val schedule = synchronized(stateLock) {
            queueOnHold = false
            if (pendingQueue.isNotEmpty() && activeAttemptId == null && !pumpScheduled) {
                pumpScheduled = true
                true
            } else {
                false
            }
        }
        if (schedule) dispatchPump()
    }

    internal fun holdQueue() {
        val event = synchronized(stateLock) {
            queueOnHold = true
            for (record in pendingQueue) {
                if (record.stage == AttemptJournal.STAGE_HELD_ON_REOPEN) continue
                revision += 1L
                record.stage = AttemptJournal.STAGE_HELD_ON_REOPEN
                record.revision = revision
            }
            buildSnapshotEventLocked()
        }
        publishEvent(event)
    }

    fun removeHistoryRecord(args: Map<*, *>) {
        BridgeContract.requireSupportedVersion(args)
        val attemptId = BridgeContract.requireValidId(args, "attemptId")
        val deleteOutput = args["deleteOutput"] ?: false
        if (deleteOutput !is Boolean) {
            throw BridgeRequestException(BridgeContract.ERR_INVALID_REQUEST, "Invalid deletion choice.")
        }
        val event = synchronized(stateLock) {
            val record = records[attemptId]
                ?: throw BridgeRequestException(BridgeContract.ERR_NOT_FOUND, "History record unavailable.")
            if (!record.state.isTerminal) {
                throw BridgeRequestException(BridgeContract.ERR_INVALID_REQUEST, "The attempt is active.")
            }
            if (deleteOutput && (record.result == null || removeOwnedOutput?.invoke(record.toSnapshot()) != true)) {
                throw BridgeRequestException("OUTPUT_DELETE_FAILED", "Could not delete the converted file.")
            }
            journalFor(record)?.removeRecord(attemptId)
            records.remove(attemptId)
            revision += 1L
            buildSnapshotEventLocked()
        }
        publishEvent(event)
    }

    private fun journalFor(record: MutableAttempt): AttemptJournal? =
        journal.takeUnless { record.sourceRef in BridgeContract.ALLOWED_SYNTHETIC_SOURCES }

    private fun persistTerminalLocked(record: MutableAttempt): AttemptSnapshot {
        return try {
            record.toSnapshot().also { journalFor(record)?.persistTerminal(it) }
        } catch (_: Exception) {
            record.state = AttemptState.FAILED
            record.stage = "storage"
            record.result = null
            record.error = AttemptError("HISTORY_WRITE_FAILED", "Could not persist conversion history.", "storage")
            record.toSnapshot()
        }
    }

    fun cancelOperation(args: Map<*, *>): CancelResponse {
        BridgeContract.requireSupportedVersion(args)
        val jobId = BridgeContract.requireValidId(args, "jobId")
        val attemptId = BridgeContract.requireValidId(args, "attemptId")

        var deltaToPublish: Map<String, Any?>? = null
        val response: CancelResponse

        synchronized(stateLock) {
            val record = records[attemptId]
            if (record == null || record.jobId != jobId) {
                throw BridgeRequestException(
                    BridgeContract.ERR_NOT_FOUND,
                    "Attempt not found for jobId and attemptId.",
                )
            }

            when (record.state) {
                AttemptState.QUEUED -> {
                    journalFor(record)?.persistTerminal(record.toSnapshot().copy(
                        state = AttemptState.CANCELLED, stage = "cancelled", revision = revision + 1L,
                    ))
                    record.cancellationSignal.cancel()
                    pendingQueue.remove(record)
                    revision += 1L
                    record.state = AttemptState.CANCELLED
                    record.stage = "cancelled"
                    record.revision = revision
                    val snap = record.toSnapshot()
                    deltaToPublish = buildDeltaEventLocked(snap)
                    response = CancelResponse(
                        status = AttemptState.CANCELLED.wireName,
                        tooLate = false,
                        attempt = snap,
                    )
                }

                AttemptState.RUNNING -> {
                    if (record.commitGranted) {
                        val snap = record.toSnapshot()
                        response = CancelResponse(
                            status = snap.state.wireName,
                            tooLate = true,
                            attempt = snap,
                        )
                    } else {
                        journalFor(record)?.updateCheckpoint(record.toSnapshot().copy(
                            state = AttemptState.CANCELLING, stage = "cancelling", revision = revision + 1L,
                        ))
                        record.cancellationSignal.cancel()
                        revision += 1L
                        record.state = AttemptState.CANCELLING
                        record.stage = "cancelling"
                        record.revision = revision
                        val snap = record.toSnapshot()
                        deltaToPublish = buildDeltaEventLocked(snap)
                        response = CancelResponse(
                            status = AttemptState.CANCELLING.wireName,
                            tooLate = false,
                            attempt = snap,
                        )
                    }
                }

                AttemptState.CANCELLING,
                AttemptState.CANCELLED -> {
                    val snap = record.toSnapshot()
                    response = CancelResponse(
                        status = snap.state.wireName,
                        tooLate = false,
                        attempt = snap,
                    )
                }

                AttemptState.SUCCEEDED,
                AttemptState.FAILED -> {
                    val snap = record.toSnapshot()
                    response = CancelResponse(
                        status = snap.state.wireName,
                        tooLate = true,
                        attempt = snap,
                    )
                }
            }
        }

        if (deltaToPublish != null) {
            publishEvent(deltaToPublish)
        }
        return response
    }

    private fun dispatchPump() {
        try {
            stateDispatcher.dispatch { pumpNext() }
        } catch (_: Throwable) {
            synchronized(stateLock) {
                pumpScheduled = false
            }
        }
    }

    /**
     * Runs on [stateDispatcher]. Transitions the next queued attempt to RUNNING and publishes
     * its delta BEFORE submitting the worker, guaranteeing serial FIFO execution and that
     * RUNNING is visible before any worker I/O or tryAcquireCommit().
     */
    private fun pumpNext() {
        while (true) {
            var nextRecord: MutableAttempt? = null
            var workerSnapshot: AttemptSnapshot? = null
            var runningEvent: Map<String, Any?>? = null

            synchronized(stateLock) {
                pumpScheduled = false
                if (activeAttemptId != null || queueOnHold ||
                    (requireForegroundService && foregroundGate?.isClaimPermitted() != true)
                ) {
                    return
                }
                while (pendingQueue.isNotEmpty()) {
                    val candidate = pendingQueue.removeFirst()
                    if (candidate.state != AttemptState.QUEUED ||
                        candidate.cancellationSignal.isCancelled()
                    ) {
                        continue
                    }
                    activeAttemptId = candidate.attemptId
                    revision += 1L
                    candidate.state = AttemptState.RUNNING
                    candidate.stage = "starting"
                    candidate.revision = revision
                    candidate.lastProgressEmitNanos = clockNanos()
                    val snap = candidate.toSnapshot()
                    try {
                        journalFor(candidate)?.updateCheckpoint(snap)
                    } catch (_: Exception) {
                        candidate.state = AttemptState.FAILED
                        candidate.stage = "storage"
                        candidate.error = AttemptError("HISTORY_WRITE_FAILED", "Could not claim conversion.", "storage")
                        activeAttemptId = null
                        runningEvent = buildDeltaEventLocked(persistTerminalLocked(candidate))
                        break
                    }
                    nextRecord = candidate
                    workerSnapshot = snap
                    runningEvent = buildDeltaEventLocked(snap)
                    break
                }
            }

            val record = nextRecord
            if (record == null) {
                publishEvent(runningEvent)
                if (runningEvent == null) return
                continue
            }
            val snapshot = workerSnapshot ?: return

            publishEvent(runningEvent)

            val callbacks = createWorkerCallbacks(record)
            try {
                workerExecutor.execute {
                    executeWorker(record, snapshot, callbacks)
                }
                return
            } catch (_: Throwable) {
                val failedEvent: Map<String, Any?>?
                synchronized(stateLock) {
                    if (record.state.isTerminal) {
                        if (activeAttemptId == record.attemptId) {
                            activeAttemptId = null
                        }
                        failedEvent = null
                    } else {
                        revision += 1L
                        record.state = AttemptState.FAILED
                        record.stage = "failed"
                        record.revision = revision
                        record.result = null
                        record.error = AttemptError(
                            code = BridgeContract.ATTEMPT_ERR_INTERNAL,
                            message = "Failed to schedule conversion worker.",
                            stage = "scheduling",
                        )
                        if (activeAttemptId == record.attemptId) {
                            activeAttemptId = null
                        }
                        failedEvent = buildDeltaEventLocked(persistTerminalLocked(record))
                    }
                }
                publishEvent(failedEvent)
            }
        }
    }

    private fun executeWorker(
        record: MutableAttempt,
        initialSnapshot: AttemptSnapshot,
        callbacks: WorkerCallbacks,
    ) {
        val terminalReported = AtomicBoolean(false)
        val trackedCallbacks = object : WorkerCallbacks {
            override fun onRunning(stage: String, progress: Int?) {
                callbacks.onRunning(stage, progress)
            }

            override fun onProgress(stage: String, progress: Int?) {
                callbacks.onProgress(stage, progress)
            }

            override fun tryAcquireCommit(): Boolean = callbacks.tryAcquireCommit()

            override fun onSucceeded(result: AttemptResult) {
                if (terminalReported.compareAndSet(false, true)) {
                    callbacks.onSucceeded(result)
                }
            }

            override fun onFailed(error: AttemptError) {
                if (terminalReported.compareAndSet(false, true)) {
                    callbacks.onFailed(error)
                }
            }

            override fun onCancelled() {
                if (terminalReported.compareAndSet(false, true)) {
                    callbacks.onCancelled()
                }
            }
        }

        try {
            worker.execute(initialSnapshot, record.cancellationSignal, trackedCallbacks)
        } catch (_: Throwable) {
            if (terminalReported.compareAndSet(false, true)) {
                val shouldCancel = synchronized(stateLock) {
                    !record.commitGranted && record.cancellationSignal.isCancelled()
                }
                if (shouldCancel) {
                    callbacks.onCancelled()
                } else {
                    callbacks.onFailed(
                        AttemptError(
                            code = BridgeContract.ATTEMPT_ERR_INTERNAL,
                            message = "Conversion worker failed unexpectedly.",
                            stage = "encoding",
                        ),
                    )
                }
            }
            return
        }

        if (terminalReported.compareAndSet(false, true)) {
            val shouldCancel = synchronized(stateLock) {
                !record.commitGranted && record.cancellationSignal.isCancelled()
            }
            if (shouldCancel) {
                callbacks.onCancelled()
            } else {
                callbacks.onFailed(
                    AttemptError(
                        code = BridgeContract.ATTEMPT_ERR_INTERNAL,
                        message = "Conversion worker completed without reporting a terminal outcome.",
                        stage = "encoding",
                    ),
                )
            }
        }
    }

    private fun createWorkerCallbacks(record: MutableAttempt): WorkerCallbacks =
        object : WorkerCallbacks {
            override fun onRunning(stage: String, progress: Int?) {
                stateDispatcher.dispatch {
                    val event: Map<String, Any?>?
                    synchronized(stateLock) {
                        if (record.state != AttemptState.RUNNING) {
                            return@dispatch
                        }
                        val nextProgress = computeMonotonicProgress(
                            current = record.lastKnownProgress,
                            incoming = progress,
                            allowComplete = false,
                        )
                        if (record.stage == stage && nextProgress == record.progress) {
                            return@dispatch
                        }
                        revision += 1L
                        record.stage = stage
                        record.revision = revision
                        record.lastKnownProgress = nextProgress
                        record.progress = nextProgress
                        record.lastProgressEmitNanos = clockNanos()
                        event = buildDeltaEventLocked(record.toSnapshot())
                    }
                    publishEvent(event)
                }
            }

            override fun onProgress(stage: String, progress: Int?) {
                stateDispatcher.dispatch {
                    val event: Map<String, Any?>?
                    synchronized(stateLock) {
                        if (record.state != AttemptState.RUNNING) {
                            return@dispatch
                        }
                        val now = clockNanos()
                        val stageChanged = record.stage != stage
                        val elapsed = now - record.lastProgressEmitNanos
                        if (!stageChanged && elapsed < progressCoalesceNanos) {
                            // Skip coalesced writes so visible progress never mutates under the same revision.
                            return@dispatch
                        }
                        val nextProgress = computeMonotonicProgress(
                            current = record.lastKnownProgress,
                            incoming = progress,
                            allowComplete = false,
                        )
                        if (!stageChanged && nextProgress == record.progress) {
                            return@dispatch
                        }
                        revision += 1L
                        record.stage = stage
                        record.revision = revision
                        record.lastKnownProgress = nextProgress
                        record.progress = nextProgress
                        record.lastProgressEmitNanos = now
                        event = buildDeltaEventLocked(record.toSnapshot())
                    }
                    publishEvent(event)
                }
            }

            override fun tryAcquireCommit(): Boolean {
                synchronized(stateLock) {
                    if (record.state != AttemptState.RUNNING || record.cancellationSignal.isCancelled()) {
                        return false
                    }
                    record.commitGranted = true
                    return true
                }
            }

            override fun onSucceeded(result: AttemptResult) {
                stateDispatcher.dispatch {
                    val event: Map<String, Any?>?
                    synchronized(stateLock) {
                        if (record.state.isTerminal) {
                            return@dispatch
                        }
                        revision += 1L
                        if (!record.commitGranted) {
                            if (record.state == AttemptState.CANCELLING ||
                                record.cancellationSignal.isCancelled()
                            ) {
                                record.state = AttemptState.CANCELLED
                                record.stage = "cancelled"
                                record.revision = revision
                                record.result = null
                                record.error = null
                            } else {
                                record.state = AttemptState.FAILED
                                record.stage = "failed"
                                record.revision = revision
                                record.result = null
                                record.error = AttemptError(
                                    code = BridgeContract.ATTEMPT_ERR_INTERNAL,
                                    message = "Conversion worker reported success without commit.",
                                    stage = "finalizing",
                                )
                            }
                        } else {
                            record.state = AttemptState.SUCCEEDED
                            record.stage = "completed"
                            record.revision = revision
                            record.progress = 100
                            record.lastKnownProgress = 100
                            record.result = result
                            record.error = null
                        }
                        if (activeAttemptId == record.attemptId) {
                            activeAttemptId = null
                        }
                        event = buildDeltaEventLocked(persistTerminalLocked(record))
                    }
                    publishEvent(event)
                    pumpNext()
                }
            }

            override fun onFailed(error: AttemptError) {
                stateDispatcher.dispatch {
                    val event: Map<String, Any?>?
                    synchronized(stateLock) {
                        if (record.state.isTerminal) {
                            return@dispatch
                        }
                        val cancelWon = !record.commitGranted &&
                            (record.state == AttemptState.CANCELLING || record.cancellationSignal.isCancelled()) &&
                            error.code != BridgeContract.ATTEMPT_ERR_CLEANUP_FAILED
                        revision += 1L
                        if (cancelWon) {
                            record.state = AttemptState.CANCELLED
                            record.stage = "cancelled"
                            record.revision = revision
                            record.result = null
                            record.error = null
                        } else {
                            record.state = AttemptState.FAILED
                            record.stage = "failed"
                            record.revision = revision
                            record.result = null
                            record.error = error
                        }
                        if (activeAttemptId == record.attemptId) {
                            activeAttemptId = null
                        }
                        event = buildDeltaEventLocked(persistTerminalLocked(record))
                    }
                    publishEvent(event)
                    pumpNext()
                }
            }

            override fun onCancelled() {
                stateDispatcher.dispatch {
                    val event: Map<String, Any?>?
                    synchronized(stateLock) {
                        if (record.state.isTerminal) {
                            return@dispatch
                        }
                        revision += 1L
                        if (record.commitGranted) {
                            record.state = AttemptState.FAILED
                            record.stage = "failed"
                            record.revision = revision
                            record.result = null
                            record.error = AttemptError(
                                code = BridgeContract.ATTEMPT_ERR_INTERNAL,
                                message = "Conversion worker reported cancellation after commit.",
                                stage = "finalizing",
                            )
                        } else {
                            record.state = AttemptState.CANCELLED
                            record.stage = "cancelled"
                            record.revision = revision
                            record.result = null
                            record.error = null
                        }
                        if (activeAttemptId == record.attemptId) {
                            activeAttemptId = null
                        }
                        event = buildDeltaEventLocked(persistTerminalLocked(record))
                    }
                    publishEvent(event)
                    pumpNext()
                }
            }
        }

    private fun computeMonotonicProgress(
        current: Int?,
        incoming: Int?,
        allowComplete: Boolean,
    ): Int? {
        if (incoming == null) {
            return current
        }
        val maxAllowed = if (allowComplete) 100 else 99
        val clamped = incoming.coerceIn(0, maxAllowed)
        return current?.let { maxOf(it, clamped) } ?: clamped
    }

    private fun buildSnapshotEventLocked(): Map<String, Any?> = mapOf(
        "type" to "snapshot",
        "contractVersion" to BridgeContract.CONTRACT_VERSION,
        "hostEpoch" to hostEpoch,
        "revision" to revision,
        "attempts" to records.values.map { it.toSnapshot().toWireMap() },
    )

    private fun buildDeltaEventLocked(snapshot: AttemptSnapshot): Map<String, Any?> = mapOf(
        "type" to "delta",
        "contractVersion" to BridgeContract.CONTRACT_VERSION,
        "hostEpoch" to hostEpoch,
        "revision" to revision,
        "attempt" to snapshot.toWireMap(),
    )

    private fun publishEvent(event: Map<String, Any?>?) {
        if (event == null) return
        if (stateListeners.isNotEmpty()) {
            val snapshot = getSnapshot(mapOf("version" to BridgeContract.CONTRACT_VERSION))
            stateListeners.forEach { listener ->
                try {
                    listener.onSnapshotChanged(snapshot)
                } catch (_: RuntimeException) {
                    stateListeners.remove(listener)
                }
            }
        }
        val publisher = synchronized(stateLock) { activePublisher } ?: return
        try {
            publisher.publish(event)
        } catch (_: Throwable) {
            detachPublisher(publisher)
        }
    }

    fun shutdown() {
        workerExecutor.shutdownNow()
    }
}
