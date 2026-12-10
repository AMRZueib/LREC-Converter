package com.example.lrecconverter.export

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

class StreamCopierTest {

    @Test
    fun `copies multi-chunk constructed bytes and validates exact byte count`() {
        val payloadSize = (StreamCopier.BUFFER_SIZE_BYTES * 2) + 1234
        val inputBytes = ByteArray(payloadSize) { index -> (index % 251).toByte() }
        val output = ByteArrayOutputStream()
        val cancelled = AtomicBoolean(false)

        val result = StreamCopier.copyBounded(
            input = ByteArrayInputStream(inputBytes),
            output = output,
            expectedBytes = payloadSize.toLong(),
            cancelled = cancelled,
        )

        assertTrue(result is CopyResult.Success)
        assertEquals(payloadSize.toLong(), (result as CopyResult.Success).bytesCopied)
        assertArrayEquals(inputBytes, output.toByteArray())
    }

    @Test
    fun `detects size mismatch when stream is truncated`() {
        val inputBytes = ByteArray(1024) { 0x2A }
        val output = ByteArrayOutputStream()
        val cancelled = AtomicBoolean(false)

        val result = StreamCopier.copyBounded(
            input = ByteArrayInputStream(inputBytes),
            output = output,
            expectedBytes = 2048L,
            cancelled = cancelled,
        )

        assertTrue(result is CopyResult.SizeMismatch)
        val mismatch = result as CopyResult.SizeMismatch
        assertEquals(2048L, mismatch.expectedBytes)
        assertEquals(1024L, mismatch.actualBytes)
    }

    @Test
    fun `aborts copy when cancelled mid-stream`() {
        val cancelled = AtomicBoolean(false)
        val chunkedInput = object : InputStream() {
            private var reads = 0
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reads++
                if (reads == 2) {
                    cancelled.set(true)
                }
                if (reads > 3) return -1
                b.fill(0x11, off, off + minOf(len, 1024))
                return minOf(len, 1024)
            }
        }
        val output = ByteArrayOutputStream()

        val result = StreamCopier.copyBounded(
            input = chunkedInput,
            output = output,
            expectedBytes = 3072L,
            cancelled = cancelled,
        )

        assertTrue(result is CopyResult.Cancelled)
    }

    @Test
    fun `returns IoFailure when input stream throws IOException`() {
        val failingInput = object : InputStream() {
            override fun read(): Int = throw IOException("Synthetic read failure")
        }
        val output = ByteArrayOutputStream()
        val cancelled = AtomicBoolean(false)

        val result = StreamCopier.copyBounded(
            input = failingInput,
            output = output,
            expectedBytes = 100L,
            cancelled = cancelled,
        )

        assertTrue(result is CopyResult.IoFailure)
    }
}
