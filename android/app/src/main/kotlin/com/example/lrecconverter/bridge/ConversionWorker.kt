package com.example.lrecconverter.bridge

import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal

/**
 * Abstraction over the Android main-thread / serialized state owner so [BridgeHost]
 * can run identically on Android and in JVM JUnit4 unit tests.
 */
fun interface StateDispatcher {
    fun dispatch(task: Runnable)
}

/**
 * Callbacks invoked by a [ConversionWorker] to report progress, acquire atomic commit
 * permission, and publish terminal outcomes back to [BridgeHost].
 */
interface WorkerCallbacks {
    fun onRunning(stage: String, progress: Int?)
    fun onProgress(stage: String, progress: Int?)

    /**
     * Atomically checks whether this attempt is still allowed to commit its output.
     * Must be called after encoding finishes, output is validated non-empty, and
     * encoder resources are closed, BEFORE moving the temp file to its final location.
     * Returns true if commit won; false if cancellation already won.
     */
    fun tryAcquireCommit(): Boolean

    fun onSucceeded(result: AttemptResult)
    fun onFailed(error: AttemptError)
    fun onCancelled()
}

/**
 * Executes a single conversion attempt on a dedicated background worker thread.
 */
fun interface ConversionWorker {
    fun execute(
        attempt: AttemptSnapshot,
        cancellationSignal: EncodingCancellationSignal,
        callbacks: WorkerCallbacks,
    )
}
