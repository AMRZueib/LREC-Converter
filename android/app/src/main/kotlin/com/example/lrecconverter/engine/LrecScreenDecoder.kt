package com.example.lrecconverter.engine

import java.io.InputStream

/**
 * Streaming LREC screen decoder: validates palette, decompresses zlib rectangle streams
 * within strict memory limits, and reconstructs an 8-bit indexed working canvas.
 */
class LrecScreenDecoder(
    private val limits: LrecDecoderLimits = LrecDecoderLimits(),
) {
    fun interface FrameListener {
        fun onFrame(
            frameIndex: Int,
            timestampMs: Long,
            isInitialFrame: Boolean,
            canvas: LrecScreenCanvasView,
        )
    }

    fun decodeScreen(
        input: InputStream,
        cancellationCheck: () -> Boolean = { false },
        listener: FrameListener? = null,
    ): LrecScreenDecodeSummary {
        val reader = LrecPacketReader(input, limits, cancellationCheck)

        var paletteArgb: IntArray? = null
        var canvasWidth = 0
        var canvasHeight = 0
        var canvasIndices: ByteArray? = null
        var canvasView: LrecScreenCanvasView? = null

        var frameCount = 0
        var totalRectangles = 0
        var candidateAudioCount = 0
        var cumulativeDecodedPixels = 0L
        var minTs: Long? = null
        var maxTs: Long? = null
        var productName: String? = null
        var productVersion: String? = null

        reader.forEachPacket { packet ->
            val ts = packet.timestampMs
            val currentMin = minTs
            val currentMax = maxTs
            minTs = if (currentMin == null) ts else minOf(currentMin, ts)
            maxTs = if (currentMax == null) ts else maxOf(currentMax, ts)

            when {
                packet.channel == LrecProtocolConstants.CHANNEL_METADATA &&
                    packet.subtype == LrecProtocolConstants.SUBTYPE_METADATA -> {
                    val info = LrecMetadataParser.parseMetadata(packet.payload)
                    if (productName == null) productName = info.productName
                    if (productVersion == null) productVersion = info.productVersion
                }

                packet.channel == LrecProtocolConstants.CHANNEL_SCREEN &&
                    packet.subtype == LrecProtocolConstants.SUBTYPE_SCREEN_SETUP -> {
                    if (packet.payload.size == LrecProtocolConstants.PALETTE_PACKET_LENGTH) {
                        val updatedPalette = parsePalette(packet.payload)
                        paletteArgb = updatedPalette
                        val currentIndices = canvasIndices
                        if (currentIndices != null) {
                            canvasView = LrecScreenCanvasView(
                                width = canvasWidth,
                                height = canvasHeight,
                                indices = currentIndices,
                                paletteArgb = updatedPalette,
                            )
                        }
                    }
                }

                packet.channel == LrecProtocolConstants.CHANNEL_SCREEN &&
                    packet.subtypeHighByte == LrecProtocolConstants.SUBTYPE_SCREEN_PREFIX_BYTE -> {
                    val activePalette = paletteArgb ?: throw LrecException(
                        code = LrecErrorCode.CORRUPT_LREC,
                        message = "Screen update encountered before color palette initialization",
                        byteOffset = packet.byteOffset,
                    )

                    if (packet.payload.size <= LrecProtocolConstants.SCREEN_ZLIB_OFFSET) {
                        throw LrecException(
                            code = LrecErrorCode.CORRUPT_LREC,
                            message = "Empty or truncated zlib screen packet",
                            byteOffset = packet.byteOffset,
                        )
                    }

                    val decompressed = LrecZlibInflater.inflateBounded(
                        input = packet.payload,
                        offset = LrecProtocolConstants.SCREEN_ZLIB_OFFSET,
                        length = packet.payload.size - LrecProtocolConstants.SCREEN_ZLIB_OFFSET,
                        maxOutputBytes = limits.maxDecompressedBytesPerPacket,
                        packetByteOffset = packet.byteOffset,
                        cancellationCheck = cancellationCheck,
                    )

                    if (decompressed.isEmpty()) {
                        throw LrecException(
                            code = LrecErrorCode.CORRUPT_LREC,
                            message = "Screen packet decompressed to zero bytes",
                            byteOffset = packet.byteOffset,
                        )
                    }

                    var offset = 0
                    var packetRectCount = 0
                    val isInitialFrame = canvasIndices == null
                    val leadingDelta = isInitialFrame && packet.subtype == LrecProtocolConstants.SUBTYPE_SCREEN_DELTA

                    while (offset < decompressed.size) {
                        if (cancellationCheck()) {
                            throw LrecException(
                                code = LrecErrorCode.CANCELLED,
                                message = "LREC screen decoding cancelled",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        packetRectCount += 1
                        if (packetRectCount > limits.maxRectanglesPerPacket) {
                            throw LrecException(
                                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                                message = "Rectangle count exceeds limit ${limits.maxRectanglesPerPacket}",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        if (offset + LrecProtocolConstants.RECT_HEADER_BYTES > decompressed.size) {
                            throw LrecException(
                                code = LrecErrorCode.CORRUPT_LREC,
                                message = "Truncated rectangle header at decompressed offset $offset",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        val rectType = decompressed[offset].toInt() and 0xFF
                        val x = LrecBinary.readUInt32LE(decompressed, offset + 1)
                        val y = LrecBinary.readUInt32LE(decompressed, offset + 5)
                        val w = LrecBinary.readUInt32LE(decompressed, offset + 9)
                        val h = LrecBinary.readUInt32LE(decompressed, offset + 13)
                        val dataLen = LrecBinary.readUInt32LE(decompressed, offset + 17)
                        offset += LrecProtocolConstants.RECT_HEADER_BYTES

                        if (rectType != LrecProtocolConstants.RECT_TYPE_RAW_PALETTE_INDEX) {
                            throw LrecException(
                                code = LrecErrorCode.UNSUPPORTED_LREC,
                                message = "Unsupported rectangle type: $rectType",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        if (w <= 0L || h <= 0L) {
                            throw LrecException(
                                code = LrecErrorCode.CORRUPT_LREC,
                                message = "Rectangle dimensions must be positive: ${w}x$h",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        val expectedPixels = safeMultiply(w, h, packet.byteOffset)
                        if (dataLen != expectedPixels) {
                            throw LrecException(
                                code = LrecErrorCode.CORRUPT_LREC,
                                message = "Rectangle data length $dataLen does not match ${w}x$h",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        val remaining = (decompressed.size - offset).toLong()
                        if (dataLen > remaining) {
                            throw LrecException(
                                code = LrecErrorCode.CORRUPT_LREC,
                                message = "Rectangle data length $dataLen exceeds remaining buffer $remaining",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        cumulativeDecodedPixels += expectedPixels
                        if (cumulativeDecodedPixels > limits.maxCumulativeDecodedPixels) {
                            throw LrecException(
                                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                                message = "Cumulative decoded pixels exceed limit ${limits.maxCumulativeDecodedPixels}",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        if (leadingDelta) {
                            if (x + w > limits.maxCanvasWidth.toLong() || y + h > limits.maxCanvasHeight.toLong()) {
                                throw LrecException(
                                    LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                                    "Leading delta rectangle exceeds canvas limits",
                                    packet.byteOffset,
                                )
                            }
                            // The full image supersedes updates made before a canvas exists.
                            offset += dataLen.toInt()
                            totalRectangles += 1
                            continue
                        }

                        var workingIndices = canvasIndices
                        if (workingIndices == null) {
                            if (x != 0L || y != 0L) {
                                throw LrecException(
                                    code = LrecErrorCode.CORRUPT_LREC,
                                    message = "Initial screen rectangle must start at (0,0), found ($x,$y)",
                                    byteOffset = packet.byteOffset,
                                )
                            }
                            if (w > limits.maxCanvasWidth || h > limits.maxCanvasHeight ||
                                expectedPixels > limits.maxCanvasPixels
                            ) {
                                throw LrecException(
                                    code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                                    message = "Initial canvas ${w}x$h exceeds decoder limits",
                                    byteOffset = packet.byteOffset,
                                )
                            }
                            canvasWidth = w.toInt()
                            canvasHeight = h.toInt()
                            workingIndices = ByteArray(expectedPixels.toInt())
                            canvasIndices = workingIndices
                            canvasView = LrecScreenCanvasView(
                                width = canvasWidth,
                                height = canvasHeight,
                                indices = workingIndices,
                                paletteArgb = activePalette,
                            )
                        }

                        if (x + w > canvasWidth.toLong() || y + h > canvasHeight.toLong()) {
                            throw LrecException(
                                code = LrecErrorCode.CORRUPT_LREC,
                                message = "Rectangle ($x,$y,${w}x$h) exceeds ${canvasWidth}x$canvasHeight canvas",
                                byteOffset = packet.byteOffset,
                            )
                        }

                        applyRectangle(
                            canvas = workingIndices,
                            canvasWidth = canvasWidth,
                            src = decompressed,
                            srcOffset = offset,
                            x = x.toInt(),
                            y = y.toInt(),
                            rectWidth = w.toInt(),
                            rectHeight = h.toInt(),
                        )
                        offset += dataLen.toInt()
                        totalRectangles += 1
                    }

                    val currentView = canvasView
                    if (currentView != null) {
                        listener?.onFrame(
                            frameIndex = frameCount,
                            timestampMs = ts,
                            isInitialFrame = isInitialFrame,
                            canvas = currentView,
                        )
                        frameCount += 1
                    }
                }

                packet.channel == LrecProtocolConstants.CHANNEL_AUDIO &&
                    packet.subtype == LrecProtocolConstants.SUBTYPE_AUDIO_DATA -> {
                    if (LrecMetadataParser.isCandidateAudioPacket(packet)) {
                        candidateAudioCount += 1
                    }
                }
            }
        }

        if (reader.packetsRead == 0) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Empty input stream: no LREC packets found",
                byteOffset = 0L,
            )
        }

        return LrecScreenDecodeSummary(
            totalPackets = reader.packetsRead,
            totalBytesRead = reader.bytesRead,
            screenFrameCount = frameCount,
            rectangleCount = totalRectangles,
            candidateAudioPacketCount = candidateAudioCount,
            screenWidth = if (canvasWidth > 0) canvasWidth else null,
            screenHeight = if (canvasHeight > 0) canvasHeight else null,
            minTimestampMs = minTs,
            maxTimestampMs = maxTs,
            productName = productName,
            productVersion = productVersion,
        )
    }

    private fun parsePalette(payload: ByteArray): IntArray {
        val palette = IntArray(LrecProtocolConstants.PALETTE_COLOR_COUNT)
        for (i in 0 until LrecProtocolConstants.PALETTE_COLOR_COUNT) {
            val base = LrecProtocolConstants.PALETTE_OFFSET + (i * 4)
            val b = payload[base].toInt() and 0xFF
            val g = payload[base + 1].toInt() and 0xFF
            val r = payload[base + 2].toInt() and 0xFF
            palette[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return palette
    }

    private fun applyRectangle(
        canvas: ByteArray,
        canvasWidth: Int,
        src: ByteArray,
        srcOffset: Int,
        x: Int,
        y: Int,
        rectWidth: Int,
        rectHeight: Int,
    ) {
        for (row in 0 until rectHeight) {
            val destPos = (y + row) * canvasWidth + x
            val srcPos = srcOffset + (row * rectWidth)
            System.arraycopy(src, srcPos, canvas, destPos, rectWidth)
        }
    }

    private fun safeMultiply(w: Long, h: Long, byteOffset: Long): Long {
        if (w > 0L && h > Long.MAX_VALUE / w) {
            throw LrecException(
                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                message = "Rectangle pixel count overflows 64-bit integer",
                byteOffset = byteOffset,
            )
        }
        return w * h
    }
}
