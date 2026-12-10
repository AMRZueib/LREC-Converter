package com.example.lrecconverter.bridge

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class BridgeHostTest {

    private val createdHosts = mutableListOf<BridgeHost>()

    @After
    fun tearDown() {
        createdHosts.forEach { it.shutdown() }
        createdHosts.clear()
    }

    private fun newHost(
        syntheticEnabled: Boolean = true,
        maxRetainedAttempts: Int = 32,
        progressCoalesceMs: Long = 100L,
        clockNanos: () -> Long = { System.nanoTime() },
        directStateDispatcher: Boolean = false,
        workerExecutor: ExecutorService? = null,
        worker: ConversionWorker,
    ): BridgeHost {
        val stateExecutor = if (directStateDispatcher) {
            null
        } else {
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "test-state-owner").apply { isDaemon = true }
            }
        }
        val dispatcher = StateDispatcher { task ->
            if (stateExecutor != null) {
                stateExecutor.execute(task)
            } else {
                task.run()
            }
        }
        val host = if (workerExecutor != null) {
            BridgeHost(
                syntheticEnabled = syntheticEnabled,
                worker = worker,
                stateDispatcher = dispatcher,
                workerExecutor = workerExecutor,
                hostEpoch = 1001L,
                maxRetainedAttempts = maxRetainedAttempts,
                progressCoalesceMs = progressCoalesceMs,
                clockNanos = clockNanos,
            )
        } else {
            BridgeHost(
                syntheticEnabled = syntheticEnabled,
                worker = worker,
                stateDispatcher = dispatcher,
                hostEpoch = 1001L,
                maxRetainedAttempts = maxRetainedAttempts,
                progressCoalesceMs = progressCoalesceMs,
                clockNanos = clockNanos,
            )
        }
        createdHosts.add(host)
        return host
    }

    private fun enqueueArgs(
        jobId: String = "job-1",
        attemptId: String = "att-1",
        sourceRef: String = BridgeContract.SOURCE_SYNTHETIC_TONE,
        destinationRef: String = BridgeContract.DEST_SYNTHETIC_PRIVATE,
        format: String = BridgeContract.FORMAT_MP3,
        version: Any? = BridgeContract.CONTRACT_VERSION,
    ): Map<String, Any?> = mapOf(
        "version" to version,
        "jobId" to jobId,
        "attemptId" to attemptId,
        "sourceRef" to sourceRef,
        "destinationRef" to destinationRef,
        "format" to format,
    )

    @Test
    fun capabilities_debuggableVsRelease() {
        val debugHost = newHost(syntheticEnabled = true) { _, _, cb ->
            cb.onFailed(AttemptError("UNUSED", "unused"))
        }
        val debugCaps = debugHost.getCapabilities(mapOf("version" to 1))
        assertTrue(debugCaps.syntheticEnabled)
        assertEquals(listOf("mp3", "mp4"), debugCaps.supportedFormats)
        assertEquals(3, debugCaps.syntheticSources.size)
        assertEquals(listOf("synthetic:private"), debugCaps.syntheticDestinations)
        assertEquals(false, debugCaps.features["restartPersistence"])

        val releaseHost = newHost(syntheticEnabled = false) { _, _, cb ->
            cb.onFailed(AttemptError("UNUSED", "unused"))
        }
        val releaseCaps = releaseHost.getCapabilities(mapOf("version" to 1))
        assertFalse(releaseCaps.syntheticEnabled)
        assertTrue(releaseCaps.supportedFormats.isEmpty())
        assertTrue(releaseCaps.syntheticSources.isEmpty())
        assertTrue(releaseCaps.syntheticDestinations.isEmpty())

        try {
            releaseHost.enqueueConversion(enqueueArgs())
            fail("Expected SYNTHETIC_DISABLED in release mode")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_SYNTHETIC_DISABLED, e.code)
        }
    }

    @Test
    fun validation_rejectsVersionMismatchAndPathTraversal() {
        val host = newHost { _, _, _ -> }

        try {
            host.getCapabilities(mapOf("version" to 99))
            fail("Expected CONTRACT_MISMATCH")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_CONTRACT_MISMATCH, e.code)
        }

        val badInputs = listOf(
            enqueueArgs(jobId = "../etc"),
            enqueueArgs(attemptId = "bad/id"),
            enqueueArgs(sourceRef = "synthetic:tone\\..\\x"),
            enqueueArgs(sourceRef = "/data/local/tmp/file.mp3"),
            enqueueArgs(destinationRef = "file:///sdcard/out.mp3"),
            enqueueArgs(format = "wav"),
            enqueueArgs(jobId = ""),
        )
        for (args in badInputs) {
            try {
                host.enqueueConversion(args)
                fail("Expected INVALID_REQUEST for $args")
            } catch (e: BridgeRequestException) {
                assertEquals(BridgeContract.ERR_INVALID_REQUEST, e.code)
            }
        }
    }

    @Test
    fun validation_rejectsTruncatedLongVersionAndAcceptsExactVersion() {
        val host = newHost { _, _, _ -> }

        // 4294967297L == (1L shl 32) + 1L; .toInt() would truncate to 1.
        try {
            host.getCapabilities(mapOf("version" to 4294967297L))
            fail("Expected CONTRACT_MISMATCH for 4294967297L")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_CONTRACT_MISMATCH, e.code)
        }

        try {
            host.getCapabilities(mapOf("version" to 1.0))
            fail("Expected CONTRACT_MISMATCH for floating-point version")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_CONTRACT_MISMATCH, e.code)
        }

        val capsFromLong = host.getCapabilities(mapOf("version" to 1L))
        assertEquals(BridgeContract.CONTRACT_VERSION, capsFromLong.contractVersion)
    }

    @Test
    fun enqueue_idempotentDuplicateAndIdConflict() {
        val workerEntered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val workerRuns = AtomicInteger(0)
        val host = newHost { _, _, callbacks ->
            workerRuns.incrementAndGet()
            workerEntered.countDown()
            callbacks.onRunning("encoding", 10)
            gate.await(5, TimeUnit.SECONDS)
            if (callbacks.tryAcquireCommit()) {
                callbacks.onSucceeded(AttemptResult("mp3", 500L, 1234L, "out_1"))
            }
        }

        val first = host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1"))
        assertTrue(workerEntered.await(5, TimeUnit.SECONDS))

        val dup = host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1"))
        assertEquals(first.attemptId, dup.attemptId)
        assertEquals(first.jobId, dup.jobId)
        assertTrue(dup.revision >= first.revision)

        // Same attemptId with different format -> ID_CONFLICT
        try {
            host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1", format = "mp4"))
            fail("Expected ID_CONFLICT")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_ID_CONFLICT, e.code)
        }

        // Different attemptId for same active job -> ID_CONFLICT
        try {
            host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-2"))
            fail("Expected ID_CONFLICT for second active attempt on same job")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_ID_CONFLICT, e.code)
        }

        gate.countDown()
        assertEquals(1, workerRuns.get())
    }

    @Test
    fun boundedAdmission_rejectsNewKeysAtCapacityEvenAfterTerminalAndPreservesIdempotence() {
        val gate = CountDownLatch(1)
        val host = newHost(maxRetainedAttempts = 2) { _, _, callbacks ->
            callbacks.onRunning("encoding", 10)
            gate.await(5, TimeUnit.SECONDS)
            if (callbacks.tryAcquireCommit()) {
                callbacks.onSucceeded(AttemptResult("mp3", 500L, 100L, "out_x"))
            }
        }

        // Fill capacity with 2 attempts
        val first = host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1"))
        host.enqueueConversion(enqueueArgs(jobId = "job-2", attemptId = "att-2"))

        // Third attempt must fail with CAPACITY_EXCEEDED
        try {
            host.enqueueConversion(enqueueArgs(jobId = "job-3", attemptId = "att-3"))
            fail("Expected CAPACITY_EXCEEDED")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_CAPACITY_EXCEEDED, e.code)
        }

        // Cancel queued att-2 so it becomes terminal immediately
        val cancelResp = host.cancelOperation(mapOf("version" to 1, "jobId" to "job-2", "attemptId" to "att-2"))
        assertEquals("cancelled", cancelResp.status)

        // New keys must STILL be rejected with CAPACITY_EXCEEDED to preserve idempotence
        try {
            host.enqueueConversion(enqueueArgs(jobId = "job-3", attemptId = "att-3"))
            fail("Expected CAPACITY_EXCEEDED even when a terminal record exists")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_CAPACITY_EXCEEDED, e.code)
        }

        // Identical duplicate queries at capacity must still succeed idempotently
        val dupActive = host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1"))
        assertEquals(first.attemptId, dupActive.attemptId)
        val dupTerminal = host.enqueueConversion(enqueueArgs(jobId = "job-2", attemptId = "att-2"))
        assertEquals("att-2", dupTerminal.attemptId)
        assertEquals(AttemptState.CANCELLED, dupTerminal.state)

        // Conflicting parameters for an existing key at capacity must still fail with ID_CONFLICT
        try {
            host.enqueueConversion(enqueueArgs(jobId = "job-2", attemptId = "att-2", format = "mp4"))
            fail("Expected ID_CONFLICT")
        } catch (e: BridgeRequestException) {
            assertEquals(BridgeContract.ERR_ID_CONFLICT, e.code)
        }

        gate.countDown()
    }

    @Test
    fun queuedCancel_bypassesWorkerAndIsIdempotent() {
        val firstJobStarted = CountDownLatch(1)
        val firstJobRelease = CountDownLatch(1)
        val secondWorkerInvoked = AtomicBoolean(false)

        val host = newHost { attempt, _, callbacks ->
            if (attempt.attemptId == "att-1") {
                callbacks.onRunning("encoding", 0)
                firstJobStarted.countDown()
                firstJobRelease.await(5, TimeUnit.SECONDS)
                if (callbacks.tryAcquireCommit()) {
                    callbacks.onSucceeded(AttemptResult("mp3", 500L, 100L, "out_1"))
                }
            } else {
                secondWorkerInvoked.set(true)
            }
        }

        host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1"))
        assertTrue(firstJobStarted.await(5, TimeUnit.SECONDS))

        // att-2 is queued behind att-1 on the serial worker
        host.enqueueConversion(enqueueArgs(jobId = "job-2", attemptId = "att-2"))

        val cancel1 = host.cancelOperation(mapOf("version" to 1, "jobId" to "job-2", "attemptId" to "att-2"))
        assertEquals("cancelled", cancel1.status)
        assertFalse(cancel1.tooLate)

        // Repeated cancel is idempotent
        val cancel2 = host.cancelOperation(mapOf("version" to 1, "jobId" to "job-2", "attemptId" to "att-2"))
        assertEquals("cancelled", cancel2.status)
        assertFalse(cancel2.tooLate)

        firstJobRelease.countDown()
        Thread.sleep(100)
        assertFalse(secondWorkerInvoked.get())
    }

    @Test
    fun runningCancel_marksCancellingThenCancelledAfterCleanup() {
        val runningLatch = CountDownLatch(1)
        val cancelledPublished = CountDownLatch(1)
        val events = CopyOnWriteArrayList<Map<String, Any?>>()

        val host = newHost { _, signal, callbacks ->
            callbacks.onRunning("encoding", 20)
            runningLatch.countDown()
            val deadline = System.currentTimeMillis() + 5000
            while (!signal.isCancelled() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            assertTrue(signal.isCancelled())
            callbacks.onCancelled()
        }

        host.attachPublisher { event ->
            events.add(event)
            val attempt = event["attempt"] as? Map<*, *>
            if (attempt?.get("state") == "cancelled") {
                cancelledPublished.countDown()
            }
        }

        host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1"))
        assertTrue(runningLatch.await(5, TimeUnit.SECONDS))

        val cancelResp = host.cancelOperation(mapOf("version" to 1, "jobId" to "job-1", "attemptId" to "att-1"))
        assertEquals("cancelling", cancelResp.status)
        assertFalse(cancelResp.tooLate)

        assertTrue(cancelledPublished.await(5, TimeUnit.SECONDS))
        val states = events.mapNotNull { (it["attempt"] as? Map<*, *>)?.get("state") as? String }
        assertTrue(states.contains("cancelling"))
        assertEquals("cancelled", states.last())
    }

    @Test
    fun lateCancelVsCommitRace_commitWinsAndCancelledNeverPublishes() {
        val beforeCommitLatch = CountDownLatch(1)
        val proceedCommitLatch = CountDownLatch(1)
        val succeededPublished = CountDownLatch(1)
        val events = CopyOnWriteArrayList<Map<String, Any?>>()

        val host = newHost { _, _, callbacks ->
            callbacks.onRunning("encoding", 50)
            assertTrue(callbacks.tryAcquireCommit())
            beforeCommitLatch.countDown()
            assertTrue(proceedCommitLatch.await(5, TimeUnit.SECONDS))
            callbacks.onSucceeded(AttemptResult("mp3", 500L, 4321L, "out_win"))
        }

        host.attachPublisher { event ->
            events.add(event)
            val attempt = event["attempt"] as? Map<*, *>
            if (attempt?.get("state") == "succeeded") {
                succeededPublished.countDown()
            }
        }

        host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1"))
        assertTrue(beforeCommitLatch.await(5, TimeUnit.SECONDS))

        // Commit was already granted; cancel must report tooLate = true
        val cancelResp = host.cancelOperation(mapOf("version" to 1, "jobId" to "job-1", "attemptId" to "att-1"))
        assertTrue(cancelResp.tooLate)

        proceedCommitLatch.countDown()
        assertTrue(succeededPublished.await(5, TimeUnit.SECONDS))

        val states = events.mapNotNull { (it["attempt"] as? Map<*, *>)?.get("state") as? String }
        assertFalse(states.contains("cancelling"))
        assertFalse(states.contains("cancelled"))
        assertEquals("succeeded", states.last())
    }

    @Test
    fun progressMonotonicAndCoalesced_and100OnlyOnSucceeded() {
        val fakeClockNanos = AtomicLong(1_000_000_000L)
        val coalescedCalled = CountDownLatch(1)
        val proceedAfterCoalesced = CountDownLatch(1)
        val doneLatch = CountDownLatch(1)
        val events = CopyOnWriteArrayList<Map<String, Any?>>()
        lateinit var host: BridgeHost

        host = newHost(
            progressCoalesceMs = 100L,
            clockNanos = { fakeClockNanos.get() },
        ) { _, _, callbacks ->
            callbacks.onRunning("encoding", 10)
            fakeClockNanos.addAndGet(20_000_000L) // +20ms (<100ms)
            callbacks.onProgress("encoding", 30) // coalesced: must not mutate snapshot
            coalescedCalled.countDown()
            assertTrue(proceedAfterCoalesced.await(5, TimeUnit.SECONDS))

            fakeClockNanos.addAndGet(100_000_000L) // +100ms (>=100ms)
            callbacks.onProgress("encoding", 40) // emitted
            fakeClockNanos.addAndGet(150_000_000L) // +150ms
            callbacks.onProgress("encoding", 25) // regression clamped to 40, no change -> skipped
            fakeClockNanos.addAndGet(150_000_000L) // +150ms
            callbacks.onProgress("encoding", 100) // clamped to 99 while running
            assertTrue(callbacks.tryAcquireCommit())
            callbacks.onSucceeded(AttemptResult("mp4", 500L, 999L, "out_mono"))
            doneLatch.countDown()
        }

        host.attachPublisher { events.add(it) }
        host.enqueueConversion(enqueueArgs(format = "mp4"))
        assertTrue(coalescedCalled.await(5, TimeUnit.SECONDS))
        Thread.sleep(50) // allow stateDispatcher to process onRunning and coalesced onProgress

        val midSnap = host.getSnapshot(mapOf("version" to 1)).attempts.single()
        assertEquals(10, midSnap.progress)

        proceedAfterCoalesced.countDown()
        assertTrue(doneLatch.await(5, TimeUnit.SECONDS))

        // Wait briefly for stateDispatcher to flush onSucceeded
        Thread.sleep(100)

        val deltas = events.filter { it["type"] == "delta" }
            .map { it["attempt"] as Map<*, *> }
        val nonSucceededProgress = deltas
            .filter { it["state"] != "succeeded" }
            .mapNotNull { it["progress"] as? Int }

        // Ensure monotonic and never 100 before succeeded
        for (i in 1 until nonSucceededProgress.size) {
            assertTrue(nonSucceededProgress[i] >= nonSucceededProgress[i - 1])
        }
        assertTrue(nonSucceededProgress.none { it == 100 })
        assertEquals(100, deltas.last()["progress"])
        assertEquals("succeeded", deltas.last()["state"])
    }

    @Test
    fun streamDetachAndReattach_receivesAuthoritativeSnapshot() {
        val gate = CountDownLatch(1)
        val runningLatch = CountDownLatch(1)

        val host = newHost { _, _, callbacks ->
            callbacks.onRunning("encoding", 15)
            runningLatch.countDown()
            gate.await(5, TimeUnit.SECONDS)
            if (callbacks.tryAcquireCommit()) {
                callbacks.onSucceeded(AttemptResult("mp3", 500L, 512L, "out_reattach"))
            }
        }

        val firstEvents = CopyOnWriteArrayList<Map<String, Any?>>()
        val firstPub = EventPublisher { firstEvents.add(it) }
        host.attachPublisher(firstPub)
        assertEquals("snapshot", firstEvents.first()["type"])

        host.enqueueConversion(enqueueArgs())
        assertTrue(runningLatch.await(5, TimeUnit.SECONDS))

        // Simulate FlutterEngine detach
        host.detachPublisher(firstPub)

        // Reattach new subscriber
        val secondEvents = CopyOnWriteArrayList<Map<String, Any?>>()
        val secondPub = EventPublisher { secondEvents.add(it) }
        host.attachPublisher(secondPub)

        val initialSnapshot = secondEvents.firstOrNull()
        assertNotNull(initialSnapshot)
        assertEquals("snapshot", initialSnapshot?.get("type"))
        val attempts = initialSnapshot?.get("attempts") as List<*>
        assertEquals(1, attempts.size)
        val attemptMap = attempts.first() as Map<*, *>
        assertEquals("att-1", attemptMap["attemptId"])

        gate.countDown()
        val snap = host.getSnapshot(mapOf("version" to 1))
        assertEquals(1, snap.attempts.size)
        assertNull(snap.attempts.first().error)
    }

    @Test
    fun fastWorker_seesRunningInTryAcquireCommitWithPostedAndDirectDispatcher() {
        for (direct in listOf(false, true)) {
            val doneLatch = CountDownLatch(1)
            val commitGranted = AtomicBoolean(false)
            val host = newHost(directStateDispatcher = direct) { _, _, callbacks ->
                // Intentionally call tryAcquireCommit immediately without calling onRunning first.
                val granted = callbacks.tryAcquireCommit()
                commitGranted.set(granted)
                if (granted) {
                    callbacks.onSucceeded(AttemptResult("mp3", 100L, 64L, "out_fast"))
                }
            }
            host.attachPublisher { event ->
                val attempt = event["attempt"] as? Map<*, *>
                if (attempt?.get("state") == "succeeded") {
                    doneLatch.countDown()
                }
            }

            host.enqueueConversion(enqueueArgs(jobId = "job-fast-$direct", attemptId = "att-fast-$direct"))
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
            assertTrue(commitGranted.get())
        }
    }

    @Test
    fun onSucceededWithoutCommitGranted_isIgnoredAndFailsSafely() {
        val failedLatch = CountDownLatch(1)
        val host = newHost { _, _, callbacks ->
            // Buggy worker skips tryAcquireCommit()
            callbacks.onSucceeded(AttemptResult("mp3", 100L, 64L, "out_ungranted"))
        }
        host.attachPublisher { event ->
            val attempt = event["attempt"] as? Map<*, *>
            if (attempt?.get("state") == "failed") {
                failedLatch.countDown()
            }
        }

        host.enqueueConversion(enqueueArgs())
        assertTrue(failedLatch.await(5, TimeUnit.SECONDS))

        val snap = host.getSnapshot(mapOf("version" to 1)).attempts.single()
        assertEquals(AttemptState.FAILED, snap.state)
        assertEquals(BridgeContract.ATTEMPT_ERR_INTERNAL, snap.error?.code)
    }

    @Test
    fun rejectedExecutorSubmit_failsAttemptAndReportsSchedulingStage() {
        val shutdownExecutor = Executors.newSingleThreadExecutor()
        shutdownExecutor.shutdownNow()

        val failedLatch = CountDownLatch(1)
        val host = newHost(workerExecutor = shutdownExecutor) { _, _, _ ->
            fail("Worker should not run on shutdown executor")
        }
        host.attachPublisher { event ->
            val attempt = event["attempt"] as? Map<*, *>
            if (attempt?.get("state") == "failed") {
                failedLatch.countDown()
            }
        }

        val admitted = host.enqueueConversion(enqueueArgs())
        assertEquals(AttemptState.QUEUED, admitted.state)
        assertTrue(failedLatch.await(5, TimeUnit.SECONDS))

        val snap = host.getSnapshot(mapOf("version" to 1)).attempts.single()
        assertEquals(AttemptState.FAILED, snap.state)
        assertEquals(BridgeContract.ATTEMPT_ERR_INTERNAL, snap.error?.code)
        assertEquals("scheduling", snap.error?.stage)
    }

    @Test
    fun serialExecution_preservesFifoOrderAndSingleActiveWorker() {
        val executedOrder = CopyOnWriteArrayList<String>()
        val activeCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val allDone = CountDownLatch(3)

        val host = newHost { attempt, _, callbacks ->
            val current = activeCount.incrementAndGet()
            maxConcurrent.accumulateAndGet(current, ::maxOf)
            executedOrder.add(attempt.attemptId)
            Thread.sleep(20)
            if (callbacks.tryAcquireCommit()) {
                callbacks.onSucceeded(AttemptResult("mp3", 100L, 64L, "out_${attempt.attemptId}"))
            }
            activeCount.decrementAndGet()
        }

        host.attachPublisher { event ->
            val attempt = event["attempt"] as? Map<*, *>
            if (attempt?.get("state") == "succeeded") {
                allDone.countDown()
            }
        }

        host.enqueueConversion(enqueueArgs(jobId = "job-1", attemptId = "att-1"))
        host.enqueueConversion(enqueueArgs(jobId = "job-2", attemptId = "att-2"))
        host.enqueueConversion(enqueueArgs(jobId = "job-3", attemptId = "att-3"))

        assertTrue(allDone.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("att-1", "att-2", "att-3"), executedOrder)
        assertEquals(1, maxConcurrent.get())
    }

    @Test
    fun errorStageAndAdr004Codes_preservedInWireMap() {
        val error = AttemptError(
            code = BridgeContract.ATTEMPT_ERR_OUTPUT_COMMIT_FAILED,
            message = "Failed to commit conversion output.",
            stage = "finalizing",
        )
        val wire = error.toWireMap()
        assertEquals("OUTPUT_COMMIT_FAILED", wire["code"])
        assertEquals("Failed to commit conversion output.", wire["message"])
        assertEquals("finalizing", wire["stage"])

        assertEquals("MISSING_REQUIRED_TRACK", BridgeContract.ATTEMPT_ERR_MISSING_REQUIRED_TRACK)
        assertEquals("OUTPUT_CONFLICT", BridgeContract.ATTEMPT_ERR_OUTPUT_CONFLICT)
        assertEquals("CLEANUP_FAILED", BridgeContract.ATTEMPT_ERR_CLEANUP_FAILED)
        assertEquals("ENCODING_FAILED", BridgeContract.ATTEMPT_ERR_ENCODING_FAILED)
        assertEquals("INTERNAL_ERROR", BridgeContract.ATTEMPT_ERR_INTERNAL)
    }
}
