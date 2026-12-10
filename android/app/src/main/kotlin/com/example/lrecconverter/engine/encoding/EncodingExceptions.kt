package com.example.lrecconverter.engine.encoding

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Base exception for encoding failures in the LREC Converter encoding engine.
 */
open class EncodingException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

/**
 * Thrown when encoding is cancelled via an [EncodingCancellationSignal].
 */
class EncodingCancelledException(
    message: String = "Encoding cancelled"
) : EncodingException(message)

/**
 * Thrown when a target output path already exists so existing files are never overwritten or deleted.
 */
class OutputFileExistsException(
    val path: String
) : EncodingException("Output file already exists and will not be overwritten: $path")

/**
 * Thread-safe cooperative cancellation token for synchronous streaming encoders.
 */
class EncodingCancellationSignal {
    private val cancelled = AtomicBoolean(false)

    /** Marks this signal as cancelled. */
    fun cancel() {
        cancelled.set(true)
    }

    /** Returns true if cancellation has been requested. */
    fun isCancelled(): Boolean = cancelled.get()

    /** Throws [EncodingCancelledException] if cancellation has been requested. */
    fun throwIfCancelled() {
        if (cancelled.get()) {
            throw EncodingCancelledException()
        }
    }
}
