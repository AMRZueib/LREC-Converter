package com.example.lrecconverter.engine

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

/**
 * Generates synthetic LREC byte streams in memory for unit and boundary testing.
 * Contains zero private/real lecture data.
 */
internal class SyntheticLrecBuilder {
    private val out = ByteArrayOutputStream()

    fun addRawPacket(
        timestampMs: Long,
        payload: ByteArray,
        magic: Int = LrecProtocolConstants.OUTER_MAGIC,
        declaredLengthField: Int = payload.size - 1,
    ): SyntheticLrecBuilder {
        val header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        header.putLong(timestampMs)
        header.putShort(magic.toShort())
        header.putShort(declaredLengthField.toShort())
        out.write(header.array())
        out.write(payload)
        return this
    }

    fun addMetadataPacket(
        timestampMs: Long = 0L,
        product: String = "Linktivity",
        version: String = "V1.0.1.0",
        totalLength: Int = 1037,
    ): SyntheticLrecBuilder {
        val payload = ByteArray(totalLength)
        payload[1] = LrecProtocolConstants.CHANNEL_METADATA.toByte()
        payload[3] = 0x80.toByte()
        payload[4] = 0x00.toByte()
        val text = "$product\u0000$version\u0000".toByteArray(Charsets.US_ASCII)
        System.arraycopy(text, 0, payload, 16, minOf(text.size, totalLength - 16))
        return addRawPacket(timestampMs, payload)
    }

    fun addScreenSetupHeaderPacket(timestampMs: Long = 0L): SyntheticLrecBuilder {
        val payload = ByteArray(32)
        payload[1] = LrecProtocolConstants.CHANNEL_SCREEN.toByte()
        payload[3] = 0x8C.toByte()
        payload[4] = 0x02.toByte()
        return addRawPacket(timestampMs, payload)
    }

    /**
     * Adds a 1037-byte palette packet with BGR + ignored byte entries starting at offset 13.
     */
    fun addPalettePacket(
        timestampMs: Long = 0L,
        rgbColors: Map<Int, Triple<Int, Int, Int>>,
    ): SyntheticLrecBuilder {
        val payload = ByteArray(LrecProtocolConstants.PALETTE_PACKET_LENGTH)
        payload[1] = LrecProtocolConstants.CHANNEL_SCREEN.toByte()
        payload[3] = 0x8C.toByte()
        payload[4] = 0x02.toByte()
        for ((index, rgb) in rgbColors) {
            val base = LrecProtocolConstants.PALETTE_OFFSET + index * 4
            payload[base] = rgb.third.toByte()     // B
            payload[base + 1] = rgb.second.toByte() // G
            payload[base + 2] = rgb.first.toByte()  // R
            payload[base + 3] = 0x7F.toByte()       // ignored byte
        }
        return addRawPacket(timestampMs, payload)
    }

    data class RectSpec(
        val type: Int = 0,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val pixels: ByteArray,
        val declaredSize: Long = pixels.size.toLong(),
    )

    fun addScreenPacket(
        timestampMs: Long,
        isInitial: Boolean,
        rectangles: List<RectSpec>,
    ): SyntheticLrecBuilder {
        val rawRects = ByteArrayOutputStream()
        for (rect in rectangles) {
            val rh = ByteBuffer.allocate(21).order(ByteOrder.LITTLE_ENDIAN)
            rh.put(rect.type.toByte())
            rh.putInt(rect.x)
            rh.putInt(rect.y)
            rh.putInt(rect.width)
            rh.putInt(rect.height)
            rh.putInt(rect.declaredSize.toInt())
            rawRects.write(rh.array())
            rawRects.write(rect.pixels)
        }
        return addRawScreenZlibPacket(timestampMs, isInitial, deflate(rawRects.toByteArray()))
    }

    fun addRawScreenZlibPacket(
        timestampMs: Long,
        isInitial: Boolean,
        compressedOrCorruptBytes: ByteArray,
    ): SyntheticLrecBuilder {
        val payload = ByteArray(12 + compressedOrCorruptBytes.size)
        payload[1] = LrecProtocolConstants.CHANNEL_SCREEN.toByte()
        payload[3] = 0x8E.toByte()
        payload[4] = if (isInitial) 0x02.toByte() else 0x01.toByte()
        System.arraycopy(compressedOrCorruptBytes, 0, payload, 12, compressedOrCorruptBytes.size)
        return addRawPacket(timestampMs, payload)
    }

    fun addCandidateAudioPacket(timestampMs: Long, audioSeed: Byte = 0x5A): SyntheticLrecBuilder {
        val payload = ByteArray(16 + 277)
        payload[1] = LrecProtocolConstants.CHANNEL_AUDIO.toByte()
        payload[3] = 0x80.toByte()
        payload[4] = 0x04.toByte()
        payload[16] = 0x10.toByte()
        payload[17] = 0x04.toByte()
        for (i in 16 + 21 until payload.size) {
            payload[i] = audioSeed
        }
        return addRawPacket(timestampMs, payload)
    }

    fun addControlPacket(
        timestampMs: Long,
        channel: Int,
        subtypeHigh: Int,
        subtypeLow: Int,
        length: Int = 16,
    ): SyntheticLrecBuilder {
        val payload = ByteArray(length)
        payload[1] = channel.toByte()
        payload[3] = subtypeHigh.toByte()
        payload[4] = subtypeLow.toByte()
        return addRawPacket(timestampMs, payload)
    }

    fun build(): ByteArray = out.toByteArray()

    companion object {
        fun deflate(input: ByteArray): ByteArray {
            val deflater = Deflater()
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                out.write(buf, 0, n)
            }
            deflater.end()
            return out.toByteArray()
        }

        fun filledPixels(width: Int, height: Int, paletteIndex: Int): ByteArray {
            return ByteArray(width * height) { paletteIndex.toByte() }
        }
    }
}
