package com.example.lrecconverter.export

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Result of a bounded stream copy operation.
 */
sealed class CopyResult {
    data class Success(val bytesCopied: Long) : CopyResult()
    object Cancelled : CopyResult()
    data class SizeMismatch(val expectedBytes: Long, val actualBytes: Long) : CopyResult()
    data class IoFailure(val message: String) : CopyResult()
}

/**
 * Pure-Kotlin 64 KiB buffered stream copier with cancellation checks and exact byte-count validation.
 * Never logs file names, paths, or URIs.
 */
object StreamCopier {
    const val BUFFER_SIZE_BYTES = 64 * 1024 // 64 KiB

    fun copyBounded(
        input: InputStream,
        output: OutputStream,
        expectedBytes: Long,
        cancelled: AtomicBoolean,
    ): CopyResult {
        if (expectedBytes < 0L) {
            return CopyResult.IoFailure("Invalid expected byte count")
        }
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        var totalCopied = 0L

        return try {
            while (true) {
                if (cancelled.get()) {
                    return CopyResult.Cancelled
                }
                val read = input.read(buffer)
                if (read == -1) {
                    break
                }
                if (read == 0) {
                    return CopyResult.IoFailure("Source stream made no progress.")
                }
                if (cancelled.get()) {
                    return CopyResult.Cancelled
                }
                if (read.toLong() > expectedBytes - totalCopied) {
                    return CopyResult.SizeMismatch(expectedBytes, totalCopied + read)
                }
                output.write(buffer, 0, read)
                totalCopied += read
            }
            output.flush()

            if (totalCopied != expectedBytes) {
                CopyResult.SizeMismatch(expectedBytes = expectedBytes, actualBytes = totalCopied)
            } else {
                CopyResult.Success(bytesCopied = totalCopied)
            }
        } catch (_: IOException) {
            CopyResult.IoFailure("I/O error during stream copy")
        }
    }
}
