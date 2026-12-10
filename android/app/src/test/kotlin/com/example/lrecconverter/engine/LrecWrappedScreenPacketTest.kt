package com.example.lrecconverter.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Random
import java.util.zip.Deflater

class LrecWrappedScreenPacketTest {

    @Test
    fun wrappedScreenPacket_readsFullPayloadAndFollowingPacket() {
        val zlibBytes = generateIncompressibleZlib(seed = 42L, rawSize = 70_000)
        val fullPayload = buildScreenPayload(subtype = 0x8e01, zlibBytes = zlibBytes)
        require(fullPayload.size > 65_536)

        val wrappedHeader = encodeOuterHeader(
            timestampMs = 1_000L,
            payloadLength = fullPayload.size - 65_536
        )
        val nextPayload = buildAudioPayload(size = 32)
        val nextHeader = encodeOuterHeader(
            timestampMs = 2_000L,
            payloadLength = nextPayload.size
        )

        val streamBytes = wrappedHeader + fullPayload + nextHeader + nextPayload
        val reader = LrecPacketReader(ByteArrayInputStream(streamBytes))

        val first = reader.nextPacket()
        assertNotNull(first)
        first!!
        assertEquals(0, first.index)
        assertEquals(0L, first.byteOffset)
        assertEquals(1_000L, first.timestampMs)
        assertEquals(3, first.channel)
        assertEquals(0x8e01, first.subtype)
        assertArrayEquals(fullPayload, first.payload)

        val second = reader.nextPacket()
        assertNotNull(second)
        second!!
        assertEquals(1, second.index)
        assertEquals((12 + fullPayload.size).toLong(), second.byteOffset)
        assertEquals(2_000L, second.timestampMs)
        assertEquals(1, second.channel)
        assertArrayEquals(nextPayload, second.payload)

        assertNull(reader.nextPacket())
        assertEquals(2, reader.packetsRead)
        assertEquals(streamBytes.size.toLong(), reader.bytesRead)
    }

    @Test
    fun wrappedScreenPacket_acceptsPhysicalEofAfterExtendedPayload() {
        val zlibBytes = generateIncompressibleZlib(seed = 99L, rawSize = 68_000)
        val fullPayload = buildScreenPayload(subtype = 0x8e02, zlibBytes = zlibBytes)
        require(fullPayload.size > 65_536)

        val wrappedHeader = encodeOuterHeader(
            timestampMs = 5_000L,
            payloadLength = fullPayload.size - 65_536
        )

        val streamBytes = wrappedHeader + fullPayload
        val reader = LrecPacketReader(ByteArrayInputStream(streamBytes))

        val packet = reader.nextPacket()
        assertNotNull(packet)
        assertArrayEquals(fullPayload, packet!!.payload)
        assertNull(reader.nextPacket())
        assertEquals(streamBytes.size.toLong(), reader.bytesRead)
    }

    @Test
    fun nonMarkInputStream_isWrappedInternallyAndReadsWrappedPacket() {
        val zlibBytes = generateIncompressibleZlib(seed = 7L, rawSize = 67_000)
        val fullPayload = buildScreenPayload(subtype = 0x8e01, zlibBytes = zlibBytes)
        val wrappedHeader = encodeOuterHeader(
            timestampMs = 3_000L,
            payloadLength = fullPayload.size - 65_536
        )

        val nonMarkStream = NonMarkInputStream(ByteArrayInputStream(wrappedHeader + fullPayload))
        val reader = LrecPacketReader(nonMarkStream)

        val packet = reader.nextPacket()
        assertNotNull(packet)
        assertArrayEquals(fullPayload, packet!!.payload)
        assertNull(reader.nextPacket())
    }

    @Test
    fun audioPacket_isNeverExtended() {
        val audioPayload = buildAudioPayload(size = 66_000)
        val wrappedHeader = encodeOuterHeader(
            timestampMs = 1_500L,
            payloadLength = audioPayload.size - 65_536
        )
        val reader = LrecPacketReader(ByteArrayInputStream(wrappedHeader + audioPayload))

        val first = reader.nextPacket()
        assertNotNull(first)
        assertEquals(audioPayload.size - 65_536, first!!.payload.size)

        try {
            reader.nextPacket()
            fail("Expected CORRUPT_LREC at nominal boundary for non-screen packet")
        } catch (e: LrecException) {
            assertEquals(LrecErrorCode.CORRUPT_LREC, e.code)
        }
    }

    @Test
    fun corruptZlibTail_restoresNominalBoundaryAndFailsOnNextRead() {
        val zlibBytes = generateIncompressibleZlib(seed = 123L, rawSize = 70_000)
        val fullPayload = buildScreenPayload(subtype = 0x8e01, zlibBytes = zlibBytes)
        // Corrupt the last byte of the zlib stream.
        fullPayload[fullPayload.lastIndex] = (fullPayload.last().toInt() xor 0xFF).toByte()

        val wrappedHeader = encodeOuterHeader(
            timestampMs = 4_000L,
            payloadLength = fullPayload.size - 65_536
        )
        val reader = LrecPacketReader(ByteArrayInputStream(wrappedHeader + fullPayload))

        val first = reader.nextPacket()
        assertNotNull(first)
        assertEquals(fullPayload.size - 65_536, first!!.payload.size)

        try {
            reader.nextPacket()
            fail("Expected CORRUPT_LREC after restoring nominal boundary")
        } catch (e: LrecException) {
            assertEquals(LrecErrorCode.CORRUPT_LREC, e.code)
        }
    }

    @Test
    fun extraJunkAfterZlib_restoresNominalBoundary() {
        val zlibBytes = generateIncompressibleZlib(seed = 55L, rawSize = 68_000)
        val junk = ByteArray(16) { 0x7A }
        val fullPayload = buildScreenPayload(subtype = 0x8e01, zlibBytes = zlibBytes + junk)
        val wrappedHeader = encodeOuterHeader(
            timestampMs = 6_000L,
            payloadLength = fullPayload.size - 65_536
        )

        val reader = LrecPacketReader(ByteArrayInputStream(wrappedHeader + fullPayload))
        val first = reader.nextPacket()
        assertNotNull(first)
        assertEquals(fullPayload.size - 65_536, first!!.payload.size)

        try {
            reader.nextPacket()
            fail("Expected CORRUPT_LREC when extra junk follows zlib frame")
        } catch (e: LrecException) {
            assertEquals(LrecErrorCode.CORRUPT_LREC, e.code)
        }
    }

    @Test
    fun explicitSmallerMaxPacketPayloadBytes_preventsExtension() {
        val zlibBytes = generateIncompressibleZlib(seed = 88L, rawSize = 70_000)
        val fullPayload = buildScreenPayload(subtype = 0x8e01, zlibBytes = zlibBytes)
        val wrappedHeader = encodeOuterHeader(
            timestampMs = 7_000L,
            payloadLength = fullPayload.size - 65_536
        )

        val limits = LrecDecoderLimits(maxPacketPayloadBytes = 65_536)
        val reader = LrecPacketReader(
            rawInput = ByteArrayInputStream(wrappedHeader + fullPayload),
            limits = limits
        )

        val first = reader.nextPacket()
        assertNotNull(first)
        assertEquals(fullPayload.size - 65_536, first!!.payload.size)

        try {
            reader.nextPacket()
            fail("Expected CORRUPT_LREC when extension is blocked by maxPacketPayloadBytes")
        } catch (e: LrecException) {
            assertEquals(LrecErrorCode.CORRUPT_LREC, e.code)
        }
    }

    @Test
    fun normalPackets_truncationCancellationAndEof() {
        val payload = buildAudioPayload(size = 24)
        val header = encodeOuterHeader(timestampMs = 100L, payloadLength = payload.size)

        // Normal + EOF
        val normalReader = LrecPacketReader(ByteArrayInputStream(header + payload))
        assertNotNull(normalReader.nextPacket())
        assertNull(normalReader.nextPacket())

        // Truncated payload
        val truncated = header + payload.copyOf(10)
        val truncatedReader = LrecPacketReader(ByteArrayInputStream(truncated))
        try {
            truncatedReader.nextPacket()
            fail("Expected CORRUPT_LREC for truncated payload")
        } catch (e: LrecException) {
            assertEquals(LrecErrorCode.CORRUPT_LREC, e.code)
        }

        // Cancellation
        val cancelledReader = LrecPacketReader(
            rawInput = ByteArrayInputStream(header + payload),
            cancellationCheck = { true }
        )
        try {
            cancelledReader.nextPacket()
            fail("Expected CANCELLED")
        } catch (e: LrecException) {
            assertEquals(LrecErrorCode.CANCELLED, e.code)
        }
    }

    private fun generateIncompressibleZlib(seed: Long, rawSize: Int): ByteArray {
        val random = Random(seed)
        val raw = ByteArray(rawSize)
        random.nextBytes(raw)

        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        deflater.setInput(raw)
        deflater.finish()

        val out = ByteArrayOutputStream(rawSize + 64)
        val buffer = ByteArray(4096)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            out.write(buffer, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun buildScreenPayload(subtype: Int, zlibBytes: ByteArray): ByteArray {
        val payload = ByteArray(12 + zlibBytes.size)
        payload[1] = 3
        payload[3] = ((subtype ushr 8) and 0xFF).toByte()
        payload[4] = (subtype and 0xFF).toByte()
        System.arraycopy(zlibBytes, 0, payload, 12, zlibBytes.size)
        return payload
    }

    private fun buildAudioPayload(size: Int): ByteArray {
        val payload = ByteArray(size)
        payload[1] = 1
        payload[3] = 0x00
        payload[4] = 0x01
        return payload
    }

    private fun encodeOuterHeader(timestampMs: Long, payloadLength: Int): ByteArray {
        val header = ByteArray(12)
        for (i in 0 until 8) {
            header[i] = ((timestampMs ushr (i * 8)) and 0xFFL).toByte()
        }
        // Magic 0x0410 LE
        header[8] = 0x10
        header[9] = 0x04
        // Stored length = payloadLength - 1 (modulo 16-bit)
        val storedLen = (payloadLength - 1) and 0xFFFF
        header[10] = (storedLen and 0xFF).toByte()
        header[11] = ((storedLen ushr 8) and 0xFF).toByte()
        return header
    }

    private class NonMarkInputStream(private val delegate: InputStream) : InputStream() {
        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
        override fun markSupported(): Boolean = false
    }
}
