package com.example.lrecconverter.engine

/**
 * Error classifications for LREC parsing, inspection, and screen decoding.
 */
enum class LrecErrorCode {
    NOT_LREC_OR_UNSUPPORTED_FORMAT,
    CORRUPT_LREC,
    UNSUPPORTED_LREC,
    DECODER_LIMIT_EXCEEDED,
    IO_ERROR,
    CANCELLED,
}

/**
 * Controlled failure thrown by the LREC reader and screen decoder.
 */
class LrecException(
    val code: LrecErrorCode,
    override val message: String,
    val byteOffset: Long? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Safety and resource bounds enforced before memory allocation or frame decoding.
 */
data class LrecDecoderLimits(
    val maxPacketPayloadBytes: Int = 131_072,
    val maxInputPackets: Int = 1_000_000,
    val maxTotalInputBytes: Long = 512L * 1024L * 1024L,
    val maxDecompressedBytesPerPacket: Int = 16 * 1024 * 1024,
    val maxCanvasWidth: Int = 8_192,
    val maxCanvasHeight: Int = 8_192,
    val maxCanvasPixels: Long = 16_777_216L,
    val maxRectanglesPerPacket: Int = 4_096,
    val maxCumulativeDecodedPixels: Long = 2_000_000_000L,
) {
    init {
        require(maxPacketPayloadBytes in 5..131_072) {
            "maxPacketPayloadBytes must be in 5..131072"
        }
        require(maxInputPackets > 0) { "maxInputPackets must be positive" }
        require(maxTotalInputBytes > 0) { "maxTotalInputBytes must be positive" }
        require(maxDecompressedBytesPerPacket > 0) {
            "maxDecompressedBytesPerPacket must be positive"
        }
        require(maxCanvasWidth > 0) { "maxCanvasWidth must be positive" }
        require(maxCanvasHeight > 0) { "maxCanvasHeight must be positive" }
        require(maxCanvasPixels > 0) { "maxCanvasPixels must be positive" }
        require(maxRectanglesPerPacket > 0) { "maxRectanglesPerPacket must be positive" }
        require(maxCumulativeDecodedPixels > 0) { "maxCumulativeDecodedPixels must be positive" }
    }
}

/**
 * Raw packet parsed from an LREC container stream.
 */
data class LrecPacket(
    val index: Int,
    val byteOffset: Long,
    val timestampMs: Long,
    val channel: Int,
    val subtype: Int,
    val payload: ByteArray,
) {
    val subtypeHighByte: Int get() = (subtype ushr 8) and 0xFF
    val subtypeLowByte: Int get() = subtype and 0xFF

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LrecPacket) return false
        return index == other.index &&
            byteOffset == other.byteOffset &&
            timestampMs == other.timestampMs &&
            channel == other.channel &&
            subtype == other.subtype &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = index
        result = 31 * result + byteOffset.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + channel
        result = 31 * result + subtype
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

/**
 * Probe summary produced by scanning the LREC stream without decoding full media.
 */
data class LrecInspectionResult(
    val productName: String?,
    val productVersion: String?,
    val estimatedDurationMs: Long?,
    val minTimestampMs: Long?,
    val maxTimestampMs: Long?,
    val screenWidth: Int?,
    val screenHeight: Int?,
    /**
     * Structural recognition that a palette and initial screen dimensions were observed.
     * This is not a verified decode of the screen frames.
     */
    val hasScreenTrack: Boolean,
    /**
     * Unverified observation that candidate audio packets were seen in the stream.
     * Does not verify that the audio payload is decodable or playable.
     */
    val hasAudioCandidateTrack: Boolean,
    val totalPackets: Int,
    val totalBytesRead: Long,
    val palettePacketCount: Int,
    val screenUpdateCount: Int,
    val candidateAudioPacketCount: Int,
    val unknownControlPacketCount: Int,
    val hasTimestampRegression: Boolean,
    val packetTypeCounts: Map<String, Int>,
    val latestPacketIsMedia: Boolean = false,
)

/**
 * Read-only view of the working 8-bit indexed screen canvas and active ARGB palette.
 * Allows consumers to sample or copy pixels without per-frame full-canvas allocations.
 */
class LrecScreenCanvasView internal constructor(
    val width: Int,
    val height: Int,
    private val indices: ByteArray,
    private val paletteArgb: IntArray,
) {
    fun indexAt(x: Int, y: Int): Int {
        require(x in 0 until width && y in 0 until height) {
            "Coordinates ($x, $y) outside ${width}x$height canvas"
        }
        return indices[y * width + x].toInt() and 0xFF
    }

    fun argbAt(x: Int, y: Int): Int = paletteArgb[indexAt(x, y)]

    fun copyArgbInto(destination: IntArray) {
        val total = width * height
        require(destination.size >= total) {
            "Destination array size ${destination.size} < required $total"
        }
        for (i in 0 until total) {
            destination[i] = paletteArgb[indices[i].toInt() and 0xFF]
        }
    }

    fun toArgbCopy(): IntArray {
        val out = IntArray(width * height)
        copyArgbInto(out)
        return out
    }
}

/**
 * Summary returned after decoding all screen packets in an LREC stream.
 */
data class LrecScreenDecodeSummary(
    val totalPackets: Int,
    val totalBytesRead: Long,
    val screenFrameCount: Int,
    val rectangleCount: Int,
    val candidateAudioPacketCount: Int,
    val screenWidth: Int?,
    val screenHeight: Int?,
    val minTimestampMs: Long?,
    val maxTimestampMs: Long?,
    val productName: String?,
    val productVersion: String?,
)

internal object LrecProtocolConstants {
    const val OUTER_HEADER_BYTES = 12
    const val OUTER_MAGIC = 0x0410
    const val MIN_PAYLOAD_BYTES = 5

    const val CHANNEL_CONTROL_1 = 1
    const val CHANNEL_AUDIO = 2
    const val CHANNEL_SCREEN = 3
    const val CHANNEL_METADATA = 8

    const val SUBTYPE_METADATA = 0x8000
    const val SUBTYPE_SCREEN_SETUP = 0x8C02
    const val SUBTYPE_SCREEN_PREFIX_BYTE = 0x8E
    const val SUBTYPE_SCREEN_INITIAL = 0x8E02
    const val SUBTYPE_SCREEN_DELTA = 0x8E01
    const val SUBTYPE_AUDIO_DATA = 0x8004

    const val PALETTE_PACKET_LENGTH = 1037
    const val PALETTE_OFFSET = 13
    const val PALETTE_COLOR_COUNT = 256
    const val SCREEN_ZLIB_OFFSET = 12
    const val RECT_HEADER_BYTES = 21
    const val RECT_TYPE_RAW_PALETTE_INDEX = 0

    const val AUDIO_INTERNAL_SEARCH_START = 16
    const val AUDIO_INTERNAL_MARKER_0 = 0x10
    const val AUDIO_INTERNAL_MARKER_1 = 0x04
    const val AUDIO_INTERNAL_REMAINING_BYTES = 277
}
