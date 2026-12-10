package com.example.lrecconverter.engine

import java.io.InputStream

/**
 * Inspects an LREC container stream incrementally (FR-02 & FR-03) without decoding all frames.
 */
class LrecInspector(
    private val limits: LrecDecoderLimits = LrecDecoderLimits(),
) {
    fun inspect(
        input: InputStream,
        cancellationCheck: () -> Boolean = { false },
    ): LrecInspectionResult {
        val reader = LrecPacketReader(input, limits, cancellationCheck)
        val typeCounts = linkedMapOf<String, Int>()

        var productName: String? = null
        var productVersion: String? = null
        var minTs: Long? = null
        var maxTs: Long? = null
        var latestPacketIsMedia = false
        var prevTs: Long? = null
        var hasTimestampRegression = false

        var palettePacketCount = 0
        var screenUpdateCount = 0
        var candidateAudioCount = 0
        var unknownControlCount = 0

        var screenWidth: Int? = null
        var screenHeight: Int? = null
        var hasPalette = false

        reader.forEachPacket { packet ->
            val ts = packet.timestampMs
            val currentMin = minTs
            val currentMax = maxTs
            minTs = if (currentMin == null) ts else minOf(currentMin, ts)
            val isScreenUpdate = packet.channel == LrecProtocolConstants.CHANNEL_SCREEN &&
                packet.subtypeHighByte == LrecProtocolConstants.SUBTYPE_SCREEN_PREFIX_BYTE
            val isCandidateAudio = LrecMetadataParser.isCandidateAudioPacket(packet)
            if (currentMax == null || ts >= currentMax) {
                maxTs = ts
                latestPacketIsMedia = isScreenUpdate || isCandidateAudio
            }
            val previousTs = prevTs
            if (previousTs != null && ts < previousTs) {
                hasTimestampRegression = true
            }
            prevTs = ts

            val typeKey = LrecMetadataParser.formatTypeKey(packet.channel, packet.subtype)
            typeCounts[typeKey] = (typeCounts[typeKey] ?: 0) + 1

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
                        palettePacketCount += 1
                        hasPalette = true
                    }
                }

                isScreenUpdate -> {
                    screenUpdateCount += 1
                    if (screenWidth == null && packet.subtype == LrecProtocolConstants.SUBTYPE_SCREEN_INITIAL) {
                        val dims = probeInitialDimensions(packet, cancellationCheck)
                        screenWidth = dims.first
                        screenHeight = dims.second
                    }
                }

                packet.channel == LrecProtocolConstants.CHANNEL_AUDIO &&
                    packet.subtype == LrecProtocolConstants.SUBTYPE_AUDIO_DATA -> {
                    if (isCandidateAudio) {
                        candidateAudioCount += 1
                    } else {
                        unknownControlCount += 1
                    }
                }

                else -> {
                    unknownControlCount += 1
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

        val hasScreenTrack = screenUpdateCount > 0 && hasPalette &&
            screenWidth != null && screenHeight != null
        val finalMinTs = minTs
        val finalMaxTs = maxTs
        val estimatedDurationMs = if (finalMinTs != null && finalMaxTs != null) {
            maxOf(0L, finalMaxTs - finalMinTs)
        } else {
            null
        }

        return LrecInspectionResult(
            productName = productName,
            productVersion = productVersion,
            estimatedDurationMs = estimatedDurationMs,
            minTimestampMs = minTs,
            maxTimestampMs = maxTs,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            hasScreenTrack = hasScreenTrack,
            hasAudioCandidateTrack = candidateAudioCount > 0,
            totalPackets = reader.packetsRead,
            totalBytesRead = reader.bytesRead,
            palettePacketCount = palettePacketCount,
            screenUpdateCount = screenUpdateCount,
            candidateAudioPacketCount = candidateAudioCount,
            unknownControlPacketCount = unknownControlCount,
            hasTimestampRegression = hasTimestampRegression,
            packetTypeCounts = typeCounts.toMap(),
            latestPacketIsMedia = latestPacketIsMedia,
        )
    }

    private fun probeInitialDimensions(
        packet: LrecPacket,
        cancellationCheck: () -> Boolean,
    ): Pair<Int, Int> {
        val payload = packet.payload
        if (payload.size <= LrecProtocolConstants.SCREEN_ZLIB_OFFSET) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Empty or truncated zlib screen packet during inspection",
                byteOffset = packet.byteOffset,
            )
        }

        val prefix = LrecZlibInflater.inflatePrefix(
            input = payload,
            offset = LrecProtocolConstants.SCREEN_ZLIB_OFFSET,
            length = payload.size - LrecProtocolConstants.SCREEN_ZLIB_OFFSET,
            prefixBytes = LrecProtocolConstants.RECT_HEADER_BYTES,
            maxOutputBytes = limits.maxDecompressedBytesPerPacket,
            packetByteOffset = packet.byteOffset,
            cancellationCheck = cancellationCheck,
        )

        if (prefix.size < LrecProtocolConstants.RECT_HEADER_BYTES) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Truncated initial rectangle header during inspection",
                byteOffset = packet.byteOffset,
            )
        }

        val rectType = prefix[0].toInt() and 0xFF
        if (rectType != LrecProtocolConstants.RECT_TYPE_RAW_PALETTE_INDEX) {
            throw LrecException(
                code = LrecErrorCode.UNSUPPORTED_LREC,
                message = "Unsupported rectangle type: $rectType",
                byteOffset = packet.byteOffset,
            )
        }

        val x = LrecBinary.readUInt32LE(prefix, 1)
        val y = LrecBinary.readUInt32LE(prefix, 5)
        val w = LrecBinary.readUInt32LE(prefix, 9)
        val h = LrecBinary.readUInt32LE(prefix, 13)
        val dataSize = LrecBinary.readUInt32LE(prefix, 17)

        if (x != 0L || y != 0L) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Initial screen rectangle must start at (0,0), found ($x,$y)",
                byteOffset = packet.byteOffset,
            )
        }
        if (w <= 0L || h <= 0L || w > Long.MAX_VALUE / h || dataSize != w * h) {
            throw LrecException(
                code = LrecErrorCode.CORRUPT_LREC,
                message = "Invalid initial rectangle dimensions ${w}x$h (size=$dataSize)",
                byteOffset = packet.byteOffset,
            )
        }
        if (w > limits.maxCanvasWidth || h > limits.maxCanvasHeight ||
            w > limits.maxCanvasPixels / h
        ) {
            throw LrecException(
                code = LrecErrorCode.DECODER_LIMIT_EXCEEDED,
                message = "Screen dimensions ${w}x$h exceed decoder limits",
                byteOffset = packet.byteOffset,
            )
        }

        return w.toInt() to h.toInt()
    }
}
