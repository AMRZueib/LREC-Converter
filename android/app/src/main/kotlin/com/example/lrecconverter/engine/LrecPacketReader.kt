package com.example.lrecconverter.engine

import java.io.BufferedInputStream
import java.io.InputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Streams LREC packets sequentially from a read-only [InputStream] while enforcing
 * framing, magic marker, truncation, and resource limits.
 */
class LrecPacketReader(
    rawInput: InputStream,
    private val limits: LrecDecoderLimits = LrecDecoderLimits(),
    private val cancellationCheck: () -> Boolean = { false },
) {
    private val input: BufferedInputStream =
        rawInput as? BufferedInputStream ?: BufferedInputStream(rawInput, 16 * 1024)
    private val headerBuffer = ByteArray(LrecProtocolConstants.OUTER_HEADER_BYTES)
    private val boundaryProbe = ByteArray(LrecProtocolConstants.OUTER_HEADER_BYTES)

    var packetsRead: Int = 0
        private set

    var bytesRead: Long = 0L
        private set

    fun nextPacket(): LrecPacket? {
        if (cancellationCheck()) {
            throw LrecException(
                code = LrecErrorCode.CANCELLED,
                message = "LREC packet reading cancelled",
                byteOffset = bytesRead,
            )
        }

        val packetOffset = bytesRead
        when (LrecBinary.readExactOrEof(input, headerBuffer)) {
            LrecBinary.ReadResult.CLEAN_EOF -> return null
            LrecBinary.ReadResult.TRUNCATED -> {
                throw LrecException(
                    code = LrecErrorCode.CORRUPT_LREC,
                    message = "Truncated 12-byte packet header at offset $packetOffset",
                    byteOffset = packetOffset,
                )
            }
            LrecBinary.ReadResult.COMPLETE -> Unit
        }

        val timestampMs = LrecBinary.readUInt64LEChecked(headerBuffer, 0, packetOffset)
        val magic = LrecBinary.readUInt16LE(headerBuffer, 8)
        if (magic != LrecProtocolConstants.OUTER_MAGIC) {
            val code = if (packetsRead == 0 && packetOffset == 0L) {
                LrecErrorCode.NOT_LREC_OR_UNSUPPORTED_FORMAT
            } else {
                LrecErrorCode.CORRUPT_LREC
            }
            throw LrecException(
                code = code,
                message = "Invalid packet marker 0x${magic.toString(16).padStart(4, '0')} at offset $packetOffset",
                byteOffset = packetOffset,
            )
        }

        val lengthField = LrecBinary.readUInt16LE(headerBuffer, 10)
        val payloadLength = lengthField + 1

        if (payloadLength > limits.maxPacketPayloadBytes) {
            throw LrecException(
                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                message = "Packet payload length $payloadLength exceeds limit ${limits.maxPacketPayloadBytes}",
                byteOffset = packetOffset,
            )
        }
        if (packetsRead + 1 > limits.maxInputPackets) {
            throw LrecException(
                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                message = "Input packet count exceeds limit ${limits.maxInputPackets}",
                byteOffset = packetOffset,
            )
        }

        val nextBytesRead = bytesRead + LrecProtocolConstants.OUTER_HEADER_BYTES + payloadLength.toLong()
        if (nextBytesRead > limits.maxTotalInputBytes) {
            throw LrecException(
                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                message = "Total LREC stream size exceeds limit ${limits.maxTotalInputBytes} bytes",
                byteOffset = packetOffset,
            )
        }

        val payload = ByteArray(payloadLength)
        when (LrecBinary.readExactOrEof(input, payload)) {
            LrecBinary.ReadResult.COMPLETE -> Unit
            LrecBinary.ReadResult.CLEAN_EOF, LrecBinary.ReadResult.TRUNCATED -> {
                throw LrecException(
                    code = LrecErrorCode.CORRUPT_LREC,
                    message = "Truncated packet payload at offset $packetOffset (expected $payloadLength bytes)",
                    byteOffset = packetOffset,
                )
            }
        }

        if (payload.size < LrecProtocolConstants.MIN_PAYLOAD_BYTES) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Packet payload length ${payload.size} is shorter than minimum 5 bytes",
                byteOffset = packetOffset,
            )
        }

        val channel = payload[1].toInt() and 0xFF
        val subtype = ((payload[3].toInt() and 0xFF) shl 8) or (payload[4].toInt() and 0xFF)

        val canWrap = channel == LrecProtocolConstants.CHANNEL_SCREEN &&
            subtype in LrecProtocolConstants.SUBTYPE_SCREEN_DELTA..LrecProtocolConstants.SUBTYPE_SCREEN_INITIAL &&
            payload.size > LrecProtocolConstants.SCREEN_ZLIB_OFFSET
        val packetPayload = if (canWrap) readWrappedScreenPayload(payload, packetOffset, nextBytesRead) else payload
        val packetIndex = packetsRead
        packetsRead += 1
        bytesRead = packetOffset + LrecProtocolConstants.OUTER_HEADER_BYTES + packetPayload.size

        return LrecPacket(
            index = packetIndex,
            byteOffset = packetOffset,
            timestampMs = timestampMs,
            channel = channel,
            subtype = subtype,
            payload = packetPayload,
        )
    }

    private fun readWrappedScreenPayload(nominal: ByteArray, packetOffset: Long, nominalEnd: Long): ByteArray {
        val expandedLength = nominal.size + LENGTH_WRAP_BYTES
        if (expandedLength > limits.maxPacketPayloadBytes || LENGTH_WRAP_BYTES > limits.maxTotalInputBytes - nominalEnd) {
            return nominal
        }
        input.mark(boundaryProbe.size + 1)
        val normalBoundary = validBoundaryOrEof()
        input.reset()
        if (normalBoundary) return nominal

        // Older recorders can store only the low 16 bits of one long compressed screen update.
        // Keep the nominal boundary unless zlib and the exact next boundary both validate.
        input.mark(LENGTH_WRAP_BYTES + boundaryProbe.size + 1)
        val tail = ByteArray(LENGTH_WRAP_BYTES)
        val expanded = try {
            if (LrecBinary.readExactOrEof(input, tail) != LrecBinary.ReadResult.COMPLETE || !validBoundaryOrEof()) {
                return nominal
            }
            (nominal + tail).takeIf { hasExactBoundedZlibFrame(it, packetOffset) } ?: return nominal
        } finally {
            input.reset()
        }
        if (LrecBinary.readExactOrEof(input, tail) != LrecBinary.ReadResult.COMPLETE) {
            throw LrecException(LrecErrorCode.CORRUPT_LREC, "Cannot consume wrapped screen payload", packetOffset)
        }
        return expanded
    }

    private fun validBoundaryOrEof(): Boolean = when (LrecBinary.readExactOrEof(input, boundaryProbe)) {
        LrecBinary.ReadResult.CLEAN_EOF -> true
        LrecBinary.ReadResult.TRUNCATED -> false
        LrecBinary.ReadResult.COMPLETE ->
            LrecBinary.readUInt16LE(boundaryProbe, 8) == LrecProtocolConstants.OUTER_MAGIC &&
                boundaryProbe[7] >= 0 &&
                LrecBinary.readUInt16LE(boundaryProbe, 10) + 1 >= LrecProtocolConstants.MIN_PAYLOAD_BYTES
    }

    private fun hasExactBoundedZlibFrame(payload: ByteArray, packetOffset: Long): Boolean {
        val inflater = Inflater()
        val scratch = ByteArray(8192)
        val start = LrecProtocolConstants.SCREEN_ZLIB_OFFSET
        try {
            inflater.setInput(payload, start, payload.size - start)
            while (!inflater.finished()) {
                if (cancellationCheck()) {
                    throw LrecException(LrecErrorCode.CANCELLED, "Wrapped screen verification cancelled", packetOffset)
                }
                val before = inflater.bytesRead
                val produced = inflater.inflate(scratch)
                if (inflater.bytesWritten > limits.maxDecompressedBytesPerPacket) {
                    throw LrecException(
                        LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                        "Wrapped screen payload exceeds decompression limit",
                        packetOffset,
                    )
                }
                if (!inflater.finished() && (inflater.needsInput() || inflater.needsDictionary() ||
                        (produced == 0 && inflater.bytesRead == before))) return false
            }
            return inflater.remaining == 0
        } catch (_: DataFormatException) {
            return false
        } finally {
            inflater.end()
        }
    }

    inline fun forEachPacket(action: (LrecPacket) -> Unit) {
        while (true) {
            val packet = nextPacket() ?: break
            action(packet)
        }
    }

    private companion object {
        const val LENGTH_WRAP_BYTES = 65_536
    }
}
