package com.example.lrecconverter.engine

import java.io.IOException
import java.io.InputStream

internal object LrecBinary {
    enum class ReadResult {
        COMPLETE,
        CLEAN_EOF,
        TRUNCATED,
    }

    /**
     * Reads up to [target.size] bytes from [input].
     * Returns [ReadResult.CLEAN_EOF] only when zero bytes were available before EOF.
     */
    fun readExactOrEof(input: InputStream, target: ByteArray): ReadResult {
        var offset = 0
        while (offset < target.size) {
            val read = try {
                input.read(target, offset, target.size - offset)
            } catch (e: IOException) {
                throw LrecException(
                    code = LrecErrorCode.IO_ERROR,
                    message = "Failed to read LREC stream: ${e.message ?: "I/O error"}",
                    cause = e,
                )
            }
            if (read < 0) {
                return if (offset == 0) ReadResult.CLEAN_EOF else ReadResult.TRUNCATED
            }
            offset += read
        }
        return ReadResult.COMPLETE
    }

    fun readUInt16LE(buffer: ByteArray, offset: Int): Int {
        val b0 = buffer[offset].toInt() and 0xFF
        val b1 = buffer[offset + 1].toInt() and 0xFF
        return b0 or (b1 shl 8)
    }

    fun readUInt32LE(buffer: ByteArray, offset: Int): Long {
        val b0 = buffer[offset].toLong() and 0xFFL
        val b1 = buffer[offset + 1].toLong() and 0xFFL
        val b2 = buffer[offset + 2].toLong() and 0xFFL
        val b3 = buffer[offset + 3].toLong() and 0xFFL
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    /**
     * Reads a 64-bit unsigned little-endian timestamp and rejects values that overflow signed Long.
     */
    fun readUInt64LEChecked(buffer: ByteArray, offset: Int, packetOffset: Long): Long {
        var value = 0L
        for (i in 0 until 8) {
            val b = buffer[offset + i].toLong() and 0xFFL
            value = value or (b shl (i * 8))
        }
        if (value < 0L) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Packet timestamp exceeds signed 64-bit range",
                byteOffset = packetOffset,
            )
        }
        return value
    }
}
