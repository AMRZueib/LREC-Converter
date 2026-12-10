package com.example.lrecconverter.engine

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal object LrecZlibInflater {
    private const val CHUNK_SIZE = 8192

    /**
     * Decompresses [input] starting at [offset] for [length] bytes while enforcing [maxOutputBytes].
     */
    fun inflateBounded(
        input: ByteArray,
        offset: Int,
        length: Int,
        maxOutputBytes: Int,
        packetByteOffset: Long,
        cancellationCheck: () -> Boolean,
    ): ByteArray {
        return inflateInternal(
            input = input,
            offset = offset,
            length = length,
            maxOutputBytes = maxOutputBytes,
            stopAfterBytes = null,
            packetByteOffset = packetByteOffset,
            cancellationCheck = cancellationCheck,
        )
    }

    /**
     * Decompresses at most [prefixBytes] (bounded by [maxOutputBytes]) for fast header inspection.
     */
    fun inflatePrefix(
        input: ByteArray,
        offset: Int,
        length: Int,
        prefixBytes: Int,
        maxOutputBytes: Int,
        packetByteOffset: Long,
        cancellationCheck: () -> Boolean,
    ): ByteArray {
        return inflateInternal(
            input = input,
            offset = offset,
            length = length,
            maxOutputBytes = maxOutputBytes,
            stopAfterBytes = prefixBytes,
            packetByteOffset = packetByteOffset,
            cancellationCheck = cancellationCheck,
        )
    }

    private fun inflateInternal(
        input: ByteArray,
        offset: Int,
        length: Int,
        maxOutputBytes: Int,
        stopAfterBytes: Int?,
        packetByteOffset: Long,
        cancellationCheck: () -> Boolean,
    ): ByteArray {
        require(maxOutputBytes >= 0) { "maxOutputBytes must be non-negative" }
        if (stopAfterBytes != null) {
            require(stopAfterBytes >= 0) { "prefixBytes must be non-negative" }
        }
        if (length <= 0 || offset < 0 || length > input.size - offset) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Invalid compressed screen payload range",
                byteOffset = packetByteOffset,
            )
        }

        val inflater = Inflater()
        val chunk = ByteArray(CHUNK_SIZE)
        val initialCapacity = minOf(stopAfterBytes ?: maxOutputBytes, maxOutputBytes, 65_536)
        val out = ByteArrayOutputStream(initialCapacity)
        try {
            inflater.setInput(input, offset, length)
            while (!inflater.finished()) {
                if (cancellationCheck()) {
                    throw LrecException(
                        code = LrecErrorCode.CANCELLED,
                        message = "LREC screen decompression cancelled",
                        byteOffset = packetByteOffset,
                    )
                }

                if (stopAfterBytes != null && out.size() >= stopAfterBytes) {
                    return out.toByteArray()
                }

                val remainingAllowed = maxOutputBytes - out.size()
                val atBudgetCap = remainingAllowed <= 0
                val toRead = if (atBudgetCap) {
                    // Allow a 1-byte probe at the budget cap so zlib can finalize the
                    // end-of-block / Adler-32 trailer without falsely rejecting exact-limit streams.
                    1
                } else {
                    val prefixRemaining = stopAfterBytes?.let { it - out.size() } ?: Int.MAX_VALUE
                    minOf(chunk.size, remainingAllowed, prefixRemaining)
                }

                val bytesInBefore = inflater.bytesRead
                val bytesOutBefore = inflater.bytesWritten
                val produced = try {
                    inflater.inflate(chunk, 0, toRead)
                } catch (e: DataFormatException) {
                    throw LrecException(
                        code = LrecErrorCode.CORRUPT_LREC,
                        message = "Corrupt zlib stream in screen packet: ${e.message ?: "invalid data"}",
                        byteOffset = packetByteOffset,
                        cause = e,
                    )
                }

                if (produced > 0) {
                    if (atBudgetCap) {
                        throw LrecException(
                            code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                            message = "Decompressed screen payload exceeds limit of $maxOutputBytes bytes",
                            byteOffset = packetByteOffset,
                        )
                    }
                    out.write(chunk, 0, produced)
                    if (stopAfterBytes != null && out.size() >= stopAfterBytes) {
                        return out.toByteArray()
                    }
                } else if (!inflater.finished()) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        throw LrecException(
                            code = LrecErrorCode.CORRUPT_LREC,
                            message = "Truncated or unsupported zlib stream in screen packet",
                            byteOffset = packetByteOffset,
                        )
                    }
                    if (inflater.bytesRead == bytesInBefore && inflater.bytesWritten == bytesOutBefore) {
                        throw LrecException(
                            code = LrecErrorCode.CORRUPT_LREC,
                            message = "Stalled zlib stream in screen packet",
                            byteOffset = packetByteOffset,
                        )
                    }
                }
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }
}
