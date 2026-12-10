package com.example.lrecconverter.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BridgeForegroundAdapterTest {

    private class FakeConversionBridge(
        initialEpoch: Long = 1L
    ) : ConversionBridgePort {
        private val lock = Any()
        private var hostEpoch = initialEpoch
        private var revision = 0L
        private var queueOnHold = false
        private var gate: ForegroundExecutionGate? = null
        private val attempts = mutableListOf<AttemptSnapshot>()
        private val listeners = CopyOnWriteArrayList<BridgeStateListener>()
        val cancelCalls = CopyOnWriteArrayList<Map<String, Any?>>()
        val holdReasons = CopyOnWriteArrayList<String>()
        var resumeCount = 0
            private set

        fun enqueueSynthetic(jobId: String, attemptId: String, sourceRef: String = "debug://sample.wav") {
            synchronized(lock) {
                attempts.add(
                    AttemptSnapshot(
                        jobId = jobId,
                        attemptId = attemptId,
                        sourceRef = sourceRef,
                        format = "mp3",
                        state = AttemptState.QUEUED,
                        progress = null,
                        stage = "QUEUED", destinationRef = "synthetic:private", revision = revision, result = null, error = null
                    )
                )
                revision++
                pumpLocked()
            }
            emitSnapshot()
        }

        fun updateProgress(jobId: String, attemptId: String, progress: Int, stage: String = "TRANSCODING") {
            synchronized(lock) {
                val idx = attempts.indexOfFirst { it.jobId == jobId && it.attemptId == attemptId }
                if (idx >= 0) {
                    attempts[idx] = attempts[idx].copy(progress = progress, stage = stage)
                    revision++
                }
            }
            emitSnapshot()
        }

        fun completeAttempt(jobId: String, attemptId: String, finalState: AttemptState = AttemptState.SUCCEEDED) {
            synchronized(lock) {
                val idx = attempts.indexOfFirst { it.jobId == jobId && it.attemptId == attemptId }
                if (idx >= 0) {
                    attempts[idx] = attempts[idx].copy(state = finalState, progress = 100, stage = finalState.name)
                    revision++
                    pumpLocked()
                }
            }
            emitSnapshot()
        }

        private fun pumpLocked() {
            if (queueOnHold) return
            if (gate?.isClaimPermitted() == false) return
            val hasRunning = attempts.any { it.state == AttemptState.RUNNING || it.state == AttemptState.CANCELLING }
            if (hasRunning) return
            val nextIdx = attempts.indexOfFirst { it.state == AttemptState.QUEUED }
            if (nextIdx >= 0) {
                attempts[nextIdx] = attempts[nextIdx].copy(state = AttemptState.RUNNING, progress = 0, stage = "STARTING")
                revision++
            }
        }

        private fun emitSnapshot() {
            val snap = getSnapshot()
            listeners.forEach { it.onSnapshotChanged(snap) }
        }

        override fun getSnapshot(): BridgeSnapshot = synchronized(lock) {
            BridgeSnapshot(contractVersion = 1, hostEpoch = hostEpoch, revision = revision, attempts = attempts.toList())
        }

        override fun addStateListener(listener: BridgeStateListener) {
            listeners.addIfAbsent(listener)
        }

        override fun removeStateListener(listener: BridgeStateListener) {
            listeners.remove(listener)
        }

        override fun setForegroundGate(gate: ForegroundExecutionGate?) {
            synchronized(lock) { this.gate = gate }
        }

        override fun resumeQueue(args: Map<String, Any?>) {
            synchronized(lock) {
                resumeCount++
                queueOnHold = false
                pumpLocked()
            }
            emitSnapshot()
        }

        override fun cancelOperation(args: Map<String, Any?>) {
            cancelCalls.add(args)
            val jobId = args["jobId"] as? String
            val attemptId = args["attemptId"] as? String
            synchronized(lock) {
                val idx = attempts.indexOfFirst { it.jobId == jobId && it.attemptId == attemptId }
                if (idx >= 0 && attempts[idx].state == AttemptState.RUNNING && attempts[idx].stage != "COMMITTING") {
                    attempts[idx] = attempts[idx].copy(state = AttemptState.CANCELLING, stage = "CANCELLING")
                    revision++
                }
            }
            emitSnapshot()
        }

        override fun holdQueue(reason: String) {
            holdReasons.add(reason)
            synchronized(lock) {
                queueOnHold = true
                revision++
            }
            emitSnapshot()
        }
    }

    @Test
    fun pureHostWithoutGateClaimsImmediatelyForSyntheticDebugSources() {
        val bridge = FakeConversionBridge()
        bridge.enqueueSynthetic("job-1", "att-1", sourceRef = "debug://synthetic-1")

        val snap = bridge.getSnapshot()
        assertEquals(AttemptState.RUNNING, snap.attempts.single().state)
    }

    @Test
    fun attachedGateBlocksClaimUntilForegroundStarted() {
        val bridge = FakeConversionBridge()
        val emitted = mutableListOf<ServiceNotificationState>()
        var stopped = false

        val adapter = BridgeForegroundAdapter(
            bridge = bridge,
            onStateForNotification = { emitted.add(it) },
            onStopRequested = { stopped = true }
        )
        adapter.attach()

        bridge.enqueueSynthetic("job-1", "att-1")
        assertEquals(AttemptState.QUEUED, bridge.getSnapshot().attempts.single().state)
        assertFalse(adapter.isClaimPermitted())

        adapter.onForegroundStarted()
        assertTrue(adapter.isClaimPermitted())
        assertEquals(AttemptState.RUNNING, bridge.getSnapshot().attempts.single().state)
        assertFalse(stopped)
    }

    @Test
    fun staleNotificationCancelIsRejectedAndDoesNotCancelLaterJob() {
        val bridge = FakeConversionBridge(initialEpoch = 7L)
        val adapter = BridgeForegroundAdapter(
            bridge = bridge,
            onStateForNotification = {},
            onStopRequested = {}
        )
        adapter.attach()
        adapter.onForegroundStarted()

        bridge.enqueueSynthetic("job-1", "att-1")
        bridge.completeAttempt("job-1", "att-1", AttemptState.SUCCEEDED)
        bridge.enqueueSynthetic("job-2", "att-2")

        // Stale cancel from job-1 / att-1 must be rejected
        val acceptedStale = adapter.requestCancelFromNotification("job-1", "att-1", hostEpoch = 7L)
        assertFalse(acceptedStale)
        assertEquals(AttemptState.RUNNING, bridge.getSnapshot().attempts.last().state)

        // Wrong epoch must also be rejected
        val acceptedWrongEpoch = adapter.requestCancelFromNotification("job-2", "att-2", hostEpoch = 6L)
        assertFalse(acceptedWrongEpoch)

        // Matching current job-2 / att-2 is accepted
        val acceptedCurrent = adapter.requestCancelFromNotification("job-2", "att-2", hostEpoch = 7L)
        assertTrue(acceptedCurrent)
        assertEquals(AttemptState.CANCELLING, bridge.getSnapshot().attempts.last().state)
    }

    @Test
    fun slowWorkerCancelsCurrentAndContinuesPendingNormally() {
        val bridge = FakeConversionBridge()
        val adapter = BridgeForegroundAdapter(
            bridge = bridge,
            onStateForNotification = {},
            onStopRequested = {}
        )
        adapter.attach()
        adapter.onForegroundStarted()

        bridge.enqueueSynthetic("job-1", "att-1")
        bridge.enqueueSynthetic("job-2", "att-2")

        val workerCancelled = CountDownLatch(1)
        val workerThread = Thread {
            // Simulate slow worker polling cooperative cancellation
            while (bridge.getSnapshot().attempts.first().state == AttemptState.RUNNING) {
                Thread.sleep(5)
            }
            bridge.completeAttempt("job-1", "att-1", AttemptState.CANCELLED)
            workerCancelled.countDown()
        }
        workerThread.start()

        assertTrue(adapter.requestCancelFromNotification("job-1", "att-1", hostEpoch = 1L))
        assertTrue(workerCancelled.await(2, TimeUnit.SECONDS))

        val attempts = bridge.getSnapshot().attempts
        assertEquals(AttemptState.CANCELLED, attempts[0].state)
        assertEquals(AttemptState.RUNNING, attempts[1].state)
    }

    @Test
    fun onTimeoutHoldsQueueAndCancelsUnlessPastCommit() {
        val bridge = FakeConversionBridge()
        val adapter = BridgeForegroundAdapter(
            bridge = bridge,
            onStateForNotification = {},
            onStopRequested = {}
        )
        adapter.attach()
        adapter.onForegroundStarted()

        // Case 1: Active attempt is still transcoding -> cancelled on timeout
        bridge.enqueueSynthetic("job-1", "att-1")
        bridge.updateProgress("job-1", "att-1", 40, stage = "TRANSCODING")
        adapter.onTimeout()

        assertFalse(adapter.isClaimPermitted())
        assertTrue(bridge.holdReasons.contains("fgs_timeout"))
        assertEquals(AttemptState.CANCELLING, bridge.getSnapshot().attempts.first().state)

        // Case 2: Active attempt is past commit -> NOT cancelled on timeout
        val bridge2 = FakeConversionBridge()
        val adapter2 = BridgeForegroundAdapter(
            bridge = bridge2,
            onStateForNotification = {},
            onStopRequested = {}
        )
        adapter2.attach()
        adapter2.onForegroundStarted()
        bridge2.enqueueSynthetic("job-2", "att-2")
        bridge2.updateProgress("job-2", "att-2", 99, stage = "COMMITTING")
        adapter2.onTimeout()

        assertEquals("fgs_timeout", bridge2.cancelCalls.single()["reason"])
        assertEquals(AttemptState.RUNNING, bridge2.getSnapshot().attempts.first().state)
    }

    @Test
    fun progressUpdatesAreThrottledWhileStructuralChangesEmitImmediately() {
        var now = 1000L
        val bridge = FakeConversionBridge()
        val emitted = mutableListOf<ServiceNotificationState>()
        var stopped = false

        val adapter = BridgeForegroundAdapter(
            bridge = bridge,
            clockMs = { now },
            minProgressIntervalMs = 500L,
            onStateForNotification = { emitted.add(it) },
            onStopRequested = { stopped = true }
        )
        adapter.attach()
        adapter.onForegroundStarted()

        bridge.enqueueSynthetic("job-1", "att-1")
        val countAfterStart = emitted.size

        // Within 500ms -> throttled
        now += 100L
        bridge.updateProgress("job-1", "att-1", 10)
        assertEquals(countAfterStart, emitted.size)

        // Past 500ms -> emitted
        now += 500L
        bridge.updateProgress("job-1", "att-1", 50)
        assertEquals(countAfterStart + 1, emitted.size)
        assertEquals(50, emitted.last().progress)

        // Completion -> stops service
        stopped = false
        bridge.completeAttempt("job-1", "att-1", AttemptState.SUCCEEDED)
        assertTrue(stopped)
    }
}
