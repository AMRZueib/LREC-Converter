package com.example.lrecconverter.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

class LrecEngineTest {

    @Test
    fun leadingDeltaUsesTheFirstFullCanvasAndKeepsOriginalFrameTimes() {
        val leading = SyntheticLrecBuilder.RectSpec(x = 2, y = 3, width = 2, height = 2, pixels = ByteArray(4) { 1 })
        val full = SyntheticLrecBuilder.RectSpec(x = 0, y = 0, width = 8, height = 6, pixels = ByteArray(48))
        val builder = SyntheticLrecBuilder()
            .addPalettePacket(0L, mapOf(0 to Triple(0, 0, 0), 1 to Triple(255, 0, 0)))
            .addScreenPacket(20L, false, listOf(leading))
        val noFull = LrecInspector().inspect(ByteArrayInputStream(builder.build()))
        assertFalse(noFull.hasScreenTrack)
        assertNull(noFull.screenWidth)

        val bytes = builder.addScreenPacket(70L, true, listOf(full))
            .addScreenPacket(120L, false, listOf(leading))
            .build()
        val inspection = LrecInspector().inspect(ByteArrayInputStream(bytes))
        assertTrue(inspection.hasScreenTrack)
        assertEquals(8, inspection.screenWidth)
        assertEquals(6, inspection.screenHeight)
        val frames = mutableListOf<Pair<Long, Int>>()
        val summary = LrecScreenDecoder().decodeScreen(ByteArrayInputStream(bytes)) { _, timestamp, _, frame ->
            frames.add(timestamp to frame.indexAt(2, 3))
        }
        assertEquals(listOf(70L to 0, 120L to 1), frames)
        assertEquals(3, summary.rectangleCount)
    }

    @Test
    fun inspectAndDecodeValidSyntheticSampleWithOddDimensionsAndDeltaRectangles() {
        val palette = mapOf(
            0 to Triple(10, 20, 30),    // dark background
            1 to Triple(255, 0, 0),     // pure red
            2 to Triple(0, 255, 0),     // pure green
            200 to Triple(12, 34, 200), // high-index (>=128 signed byte check)
        )

        val streamBytes = SyntheticLrecBuilder()
            .addMetadataPacket(timestampMs = 0L, product = "Linktivity", version = "V1.0.1.0")
            .addScreenSetupHeaderPacket(timestampMs = 0L)
            .addPalettePacket(timestampMs = 0L, rgbColors = palette)
            .addScreenPacket(
                timestampMs = 0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 13,
                        height = 9,
                        pixels = SyntheticLrecBuilder.filledPixels(13, 9, 0),
                    ),
                ),
            )
            .addCandidateAudioPacket(timestampMs = 240L)
            .addControlPacket(timestampMs = 300L, channel = 2, subtypeHigh = 0x80, subtypeLow = 0x00)
            .addControlPacket(timestampMs = 400L, channel = 1, subtypeHigh = 0xF0, subtypeLow = 0x00)
            // Audio-channel packet with remaining 17 bytes instead of 277: not candidate audio
            .addControlPacket(timestampMs = 450L, channel = 2, subtypeHigh = 0x80, subtypeLow = 0x04, length = 33)
            .addScreenPacket(
                timestampMs = 1500L,
                isInitial = false,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 2,
                        y = 1,
                        width = 3,
                        height = 2,
                        pixels = SyntheticLrecBuilder.filledPixels(3, 2, 1),
                    ),
                    SyntheticLrecBuilder.RectSpec(
                        x = 8,
                        y = 5,
                        width = 4,
                        height = 3,
                        pixels = SyntheticLrecBuilder.filledPixels(4, 3, 200),
                    ),
                ),
            )
            .build()

        // 1. Inspection check
        val inspection = LrecInspector().inspect(ByteArrayInputStream(streamBytes))
        assertEquals("Linktivity", inspection.productName)
        assertEquals("V1.0.1.0", inspection.productVersion)
        assertEquals(1500L, inspection.estimatedDurationMs)
        assertEquals(0L, inspection.minTimestampMs)
        assertEquals(1500L, inspection.maxTimestampMs)
        assertEquals(13, inspection.screenWidth)
        assertEquals(9, inspection.screenHeight)
        assertTrue(inspection.hasScreenTrack)
        assertTrue(inspection.hasAudioCandidateTrack)
        assertEquals(9, inspection.totalPackets)
        assertEquals(streamBytes.size.toLong(), inspection.totalBytesRead)
        assertEquals(1, inspection.palettePacketCount)
        assertEquals(2, inspection.screenUpdateCount)
        assertEquals(1, inspection.candidateAudioPacketCount)
        assertEquals(3, inspection.unknownControlPacketCount)
        assertFalse(inspection.hasTimestampRegression)

        // 2. Screen decoding check
        val frameTimestamps = mutableListOf<Long>()
        val initialFlags = mutableListOf<Boolean>()
        var frame0TopLeftArgb = 0
        var frame1BackgroundArgb = 0
        var frame1RedRectArgb = 0
        var frame1HighIndexRectArgb = 0

        val summary = LrecScreenDecoder().decodeScreen(ByteArrayInputStream(streamBytes)) { idx, ts, isInit, canvas ->
            frameTimestamps.add(ts)
            initialFlags.add(isInit)
            assertEquals(13, canvas.width)
            assertEquals(9, canvas.height)
            if (idx == 0) {
                frame0TopLeftArgb = canvas.argbAt(0, 0)
            } else if (idx == 1) {
                frame1BackgroundArgb = canvas.argbAt(0, 0)
                frame1RedRectArgb = canvas.argbAt(2, 1)
                frame1HighIndexRectArgb = canvas.argbAt(11, 7)
            }
        }

        assertEquals(2, summary.screenFrameCount)
        assertEquals(3, summary.rectangleCount)
        assertEquals(listOf(0L, 1500L), frameTimestamps)
        assertEquals(listOf(true, false), initialFlags)
        // Verify BGR -> RGB reversal and unsigned index >= 128 lookup
        assertEquals(0xFF0A141E.toInt(), frame0TopLeftArgb)       // (10, 20, 30)
        assertEquals(0xFF0A141E.toInt(), frame1BackgroundArgb)   // preserved outside delta
        assertEquals(0xFFFF0000.toInt(), frame1RedRectArgb)      // (255, 0, 0)
        assertEquals(0xFF0C22C8.toInt(), frame1HighIndexRectArgb)// (12, 34, 200)
    }

    @Test
    fun inspectWithoutMetadataOrAudioMarksUnknownAndNoAudio() {
        val streamBytes = SyntheticLrecBuilder()
            .addPalettePacket(timestampMs = 100L, rgbColors = mapOf(0 to Triple(0, 0, 0)))
            .addScreenPacket(
                timestampMs = 100L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 4,
                        height = 4,
                        pixels = SyntheticLrecBuilder.filledPixels(4, 4, 0),
                    ),
                ),
            )
            .addScreenPacket(
                timestampMs = 50L, // out-of-order timestamp regression
                isInitial = false,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 2,
                        height = 2,
                        pixels = SyntheticLrecBuilder.filledPixels(2, 2, 0),
                    ),
                ),
            )
            .build()

        val result = LrecInspector().inspect(ByteArrayInputStream(streamBytes))
        assertNull(result.productName)
        assertNull(result.productVersion)
        assertTrue(result.hasScreenTrack)
        assertFalse(result.hasAudioCandidateTrack)
        assertTrue(result.hasTimestampRegression)
        assertEquals(50L, result.estimatedDurationMs)
    }

    @Test
    fun rejectsEmptyFileWithCorruptError() {
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecInspector().inspect(ByteArrayInputStream(ByteArray(0)))
        }
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecScreenDecoder().decodeScreen(ByteArrayInputStream(ByteArray(0)))
        }
    }

    @Test
    fun rejectsNonLrecBytesAtOffsetZeroAsUnsupportedFormat() {
        val pngHeaderLike = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val ex = assertLrecError(LrecErrorCode.NOT_LREC_OR_UNSUPPORTED_FORMAT) {
            LrecInspector().inspect(ByteArrayInputStream(pngHeaderLike))
        }
        assertEquals(0L, ex.byteOffset)
    }

    @Test
    fun rejectsTruncatedHeaderAndTruncatedPayload() {
        val valid = SyntheticLrecBuilder()
            .addMetadataPacket()
            .build()

        // Truncated header (7 bytes)
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecPacketReader(ByteArrayInputStream(valid.copyOf(7))).nextPacket()
        }

        // Truncated payload (cut midway into first packet)
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecPacketReader(ByteArrayInputStream(valid.copyOf(25))).nextPacket()
        }

        // Payload shorter than 5 bytes
        val shortPayload = SyntheticLrecBuilder()
            .addRawPacket(0L, byteArrayOf(1, 2, 3))
            .build()
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecPacketReader(ByteArrayInputStream(shortPayload)).nextPacket()
        }
    }

    @Test
    fun rejectsMidStreamBadMagicAndMissingPaletteAndCorruptZlib() {
        val badMidMagic = SyntheticLrecBuilder()
            .addMetadataPacket(0L)
            .addRawPacket(10L, ByteArray(10), magic = 0x9999)
            .build()
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecInspector().inspect(ByteArrayInputStream(badMidMagic))
        }

        val noPalette = SyntheticLrecBuilder()
            .addScreenPacket(
                timestampMs = 0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 4,
                        height = 4,
                        pixels = SyntheticLrecBuilder.filledPixels(4, 4, 0),
                    ),
                ),
            )
            .build()
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecScreenDecoder().decodeScreen(ByteArrayInputStream(noPalette))
        }

        val badZlib = SyntheticLrecBuilder()
            .addPalettePacket(0L, mapOf(0 to Triple(1, 2, 3)))
            .addRawScreenZlibPacket(0L, isInitial = true, compressedOrCorruptBytes = byteArrayOf(1, 2, 3, 4, 5))
            .build()
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecScreenDecoder().decodeScreen(ByteArrayInputStream(badZlib))
        }
    }

    @Test
    fun rejectsInvalidRectanglesAndOutOfBoundsAndUnsupportedRectType() {
        val badType = SyntheticLrecBuilder()
            .addPalettePacket(0L, mapOf(0 to Triple(1, 2, 3)))
            .addScreenPacket(
                0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        type = 2,
                        x = 0,
                        y = 0,
                        width = 2,
                        height = 2,
                        pixels = SyntheticLrecBuilder.filledPixels(2, 2, 0),
                    ),
                ),
            )
            .build()
        assertLrecError(LrecErrorCode.UNSUPPORTED_LREC) {
            LrecScreenDecoder().decodeScreen(ByteArrayInputStream(badType))
        }

        val mismatchedSize = SyntheticLrecBuilder()
            .addPalettePacket(0L, mapOf(0 to Triple(1, 2, 3)))
            .addScreenPacket(
                0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 4,
                        height = 4,
                        pixels = ByteArray(10),
                        declaredSize = 10L,
                    ),
                ),
            )
            .build()
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecScreenDecoder().decodeScreen(ByteArrayInputStream(mismatchedSize))
        }

        val outOfBounds = SyntheticLrecBuilder()
            .addPalettePacket(0L, mapOf(0 to Triple(1, 2, 3)))
            .addScreenPacket(
                0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 4,
                        height = 4,
                        pixels = SyntheticLrecBuilder.filledPixels(4, 4, 0),
                    ),
                ),
            )
            .addScreenPacket(
                100L,
                isInitial = false,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 2,
                        y = 2,
                        width = 3, // 2+3 > 4
                        height = 2,
                        pixels = SyntheticLrecBuilder.filledPixels(3, 2, 0),
                    ),
                ),
            )
            .build()
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecScreenDecoder().decodeScreen(ByteArrayInputStream(outOfBounds))
        }
    }

    @Test
    fun enforcesBoundaryLimitsForPayloadZlibDimensionsRectsAndCumulativePixels() {
        val stream10x10 = SyntheticLrecBuilder()
            .addPalettePacket(0L, mapOf(0 to Triple(0, 0, 0)))
            .addScreenPacket(
                0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 10,
                        height = 10,
                        pixels = SyntheticLrecBuilder.filledPixels(10, 10, 0),
                    ),
                ),
            )
            .build()

        // Exact limit passes (21 header + 100 pixels = 121 bytes)
        val exactZlibLimits = LrecDecoderLimits(
            maxDecompressedBytesPerPacket = 121,
            maxCanvasWidth = 10,
            maxCanvasHeight = 10,
            maxCanvasPixels = 100L,
            maxCumulativeDecodedPixels = 100L,
        )
        val okSummary = LrecScreenDecoder(exactZlibLimits).decodeScreen(ByteArrayInputStream(stream10x10))
        assertEquals(1, okSummary.screenFrameCount)

        // One byte below zlib decompressed size fails cleanly
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecScreenDecoder(exactZlibLimits.copy(maxDecompressedBytesPerPacket = 120))
                .decodeScreen(ByteArrayInputStream(stream10x10))
        }

        // Dimension & canvas pixel limits fail before allocation
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecScreenDecoder(exactZlibLimits.copy(maxCanvasWidth = 9))
                .decodeScreen(ByteArrayInputStream(stream10x10))
        }
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecScreenDecoder(exactZlibLimits.copy(maxCanvasPixels = 99L))
                .decodeScreen(ByteArrayInputStream(stream10x10))
        }

        // Cumulative pixel limit
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecScreenDecoder(exactZlibLimits.copy(maxCumulativeDecodedPixels = 99L))
                .decodeScreen(ByteArrayInputStream(stream10x10))
        }

        // Packet payload limit (palette packet is 1037 bytes)
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecScreenDecoder(LrecDecoderLimits(maxPacketPayloadBytes = 1036))
                .decodeScreen(ByteArrayInputStream(stream10x10))
        }

        // Packet count limit
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecScreenDecoder(LrecDecoderLimits(maxInputPackets = 1))
                .decodeScreen(ByteArrayInputStream(stream10x10))
        }

        // Total byte limit
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecScreenDecoder(LrecDecoderLimits(maxTotalInputBytes = stream10x10.size.toLong() - 1L))
                .decodeScreen(ByteArrayInputStream(stream10x10))
        }

        // Rectangle count per packet limit (2 rectangles in 1 packet with limit=1)
        val twoRectStream = SyntheticLrecBuilder()
            .addPalettePacket(0L, mapOf(0 to Triple(0, 0, 0)))
            .addScreenPacket(
                0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 4,
                        height = 4,
                        pixels = SyntheticLrecBuilder.filledPixels(4, 4, 0),
                    ),
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 2,
                        height = 2,
                        pixels = SyntheticLrecBuilder.filledPixels(2, 2, 0),
                    ),
                ),
            )
            .build()
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecScreenDecoder(LrecDecoderLimits(maxRectanglesPerPacket = 1))
                .decodeScreen(ByteArrayInputStream(twoRectStream))
        }

        // Initial rectangle must start at (0, 0)
        val nonZeroOriginInitial = SyntheticLrecBuilder()
            .addPalettePacket(0L, mapOf(0 to Triple(0, 0, 0)))
            .addScreenPacket(
                0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 1,
                        y = 0,
                        width = 4,
                        height = 4,
                        pixels = SyntheticLrecBuilder.filledPixels(4, 4, 0),
                    ),
                ),
            )
            .build()
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecScreenDecoder().decodeScreen(ByteArrayInputStream(nonZeroOriginInitial))
        }
    }

    @Test
    fun supportsCleanCancellationMidStream() {
        val stream = SyntheticLrecBuilder()
            .addMetadataPacket(0L)
            .addPalettePacket(0L, mapOf(0 to Triple(0, 0, 0)))
            .addScreenPacket(
                0L,
                isInitial = true,
                rectangles = listOf(
                    SyntheticLrecBuilder.RectSpec(
                        x = 0,
                        y = 0,
                        width = 4,
                        height = 4,
                        pixels = SyntheticLrecBuilder.filledPixels(4, 4, 0),
                    ),
                ),
            )
            .build()

        var checks = 0
        assertLrecError(LrecErrorCode.CANCELLED) {
            LrecScreenDecoder().decodeScreen(
                input = ByteArrayInputStream(stream),
                cancellationCheck = {
                    checks += 1
                    checks >= 2
                },
            )
        }
    }

    @Test
    fun inspectCandidateAudioOnlyStreamReportsObservationWithoutScreenTrack() {
        val audioOnly = SyntheticLrecBuilder()
            .addCandidateAudioPacket(timestampMs = 100L)
            .addCandidateAudioPacket(timestampMs = 350L)
            .build()

        val audioOnlyResult = LrecInspector().inspect(ByteArrayInputStream(audioOnly))
        assertFalse(audioOnlyResult.hasScreenTrack)
        assertTrue(audioOnlyResult.hasAudioCandidateTrack)
        assertNull(audioOnlyResult.productName)
        assertNull(audioOnlyResult.productVersion)
        assertNull(audioOnlyResult.screenWidth)
        assertNull(audioOnlyResult.screenHeight)
        assertEquals(0, audioOnlyResult.palettePacketCount)
        assertEquals(0, audioOnlyResult.screenUpdateCount)
        assertEquals(2, audioOnlyResult.candidateAudioPacketCount)
        assertEquals(2, audioOnlyResult.totalPackets)
        assertEquals(100L, audioOnlyResult.minTimestampMs)
        assertEquals(350L, audioOnlyResult.maxTimestampMs)
        assertEquals(250L, audioOnlyResult.estimatedDurationMs)

        val withMetadata = SyntheticLrecBuilder()
            .addMetadataPacket(timestampMs = 0L, product = "Linktivity", version = "V1.0.1.0")
            .addCandidateAudioPacket(timestampMs = 240L)
            .build()

        val withMetadataResult = LrecInspector().inspect(ByteArrayInputStream(withMetadata))
        assertFalse(withMetadataResult.hasScreenTrack)
        assertTrue(withMetadataResult.hasAudioCandidateTrack)
        assertEquals("Linktivity", withMetadataResult.productName)
        assertEquals("V1.0.1.0", withMetadataResult.productVersion)
        assertNull(withMetadataResult.screenWidth)
        assertNull(withMetadataResult.screenHeight)
        assertEquals(1, withMetadataResult.candidateAudioPacketCount)
        assertEquals(2, withMetadataResult.totalPackets)
        assertEquals(240L, withMetadataResult.estimatedDurationMs)
    }

    @Test
    fun inspectRejectsOverflowingInitialRectangleDimensionsWithoutArithmeticWrap() {
        val header = ByteBuffer.allocate(21).order(ByteOrder.LITTLE_ENDIAN)
            .put(0) // RECT_TYPE_RAW_PALETTE_INDEX
            .putInt(0) // x = 0
            .putInt(0) // y = 0
            .putInt(-1) // w = 0xFFFFFFFF
            .putInt(-1) // h = 0xFFFFFFFF
            .putInt(16) // dataSize = 16
            .array()

        val streamBytes = SyntheticLrecBuilder()
            .addPalettePacket(timestampMs = 0L, rgbColors = mapOf(0 to Triple(0, 0, 0)))
            .addRawScreenZlibPacket(
                timestampMs = 0L,
                isInitial = true,
                compressedOrCorruptBytes = deflateStandard(header),
            )
            .build()

        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecInspector().inspect(ByteArrayInputStream(streamBytes))
        }
    }

    @Test
    fun zlibInflaterCapsPrefixAndHandlesExactLimitWithSeparateTrailerCall() {
        val longData = ByteArray(10_000) { (it * 31 + 7).toByte() }
        val longCompressed = deflateStandard(longData)

        // Prefix output is capped at the requested prefix length, not chunk size or budget,
        // and does not verify or reject remaining stream bytes beyond the prefix.
        val prefix = LrecZlibInflater.inflatePrefix(
            input = longCompressed,
            offset = 0,
            length = longCompressed.size,
            prefixBytes = 21,
            maxOutputBytes = 200,
            packetByteOffset = 0L,
            cancellationCheck = { false },
        )
        assertEquals(21, prefix.size)
        assertArrayEquals(longData.copyOf(21), prefix)

        // Full verification rejects the same stream when budget is below total uncompressed size.
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecZlibInflater.inflateBounded(
                input = longCompressed,
                offset = 0,
                length = longCompressed.size,
                maxOutputBytes = 200,
                packetByteOffset = 0L,
                cancellationCheck = { false },
            )
        }

        // Prefix budget smaller than requested prefix cannot emit beyond configured output budget.
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecZlibInflater.inflatePrefix(
                input = longCompressed,
                offset = 0,
                length = longCompressed.size,
                prefixBytes = 21,
                maxOutputBytes = 10,
                packetByteOffset = 0L,
                cancellationCheck = { false },
            )
        }

        // Exact-limit success when trailer requires a separate inflate() call after all bytes are out.
        val exactPayload = ByteArray(256) { (it * 7 + 3).toByte() }
        val trailerSeparated = deflateWithSyncFlushTrailer(exactPayload)
        val exactOut = LrecZlibInflater.inflateBounded(
            input = trailerSeparated,
            offset = 0,
            length = trailerSeparated.size,
            maxOutputBytes = exactPayload.size,
            packetByteOffset = 0L,
            cancellationCheck = { false },
        )
        assertArrayEquals(exactPayload, exactOut)

        // One-byte-over rejection on the same payload.
        assertLrecError(LrecErrorCode.DECODER_LIMIT_EXCEEDED) {
            LrecZlibInflater.inflateBounded(
                input = trailerSeparated,
                offset = 0,
                length = trailerSeparated.size,
                maxOutputBytes = exactPayload.size - 1,
                packetByteOffset = 0L,
                cancellationCheck = { false },
            )
        }

        // Truncated stream and cancellation mapping.
        assertLrecError(LrecErrorCode.CORRUPT_LREC) {
            LrecZlibInflater.inflateBounded(
                input = trailerSeparated.copyOf(trailerSeparated.size - 2),
                offset = 0,
                length = trailerSeparated.size - 2,
                maxOutputBytes = exactPayload.size,
                packetByteOffset = 0L,
                cancellationCheck = { false },
            )
        }
        assertLrecError(LrecErrorCode.CANCELLED) {
            LrecZlibInflater.inflateBounded(
                input = trailerSeparated,
                offset = 0,
                length = trailerSeparated.size,
                maxOutputBytes = exactPayload.size,
                packetByteOffset = 0L,
                cancellationCheck = { true },
            )
        }
    }

    private fun deflateStandard(data: ByteArray): ByteArray {
        val deflater = Deflater()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        try {
            deflater.setInput(data)
            deflater.finish()
            while (!deflater.finished()) {
                val n = deflater.deflate(buf, 0, buf.size)
                if (n > 0) out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun deflateWithSyncFlushTrailer(data: ByteArray): ByteArray {
        val deflater = Deflater()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        try {
            deflater.setInput(data)
            while (!deflater.needsInput()) {
                val n = deflater.deflate(buf, 0, buf.size, Deflater.SYNC_FLUSH)
                if (n > 0) out.write(buf, 0, n)
            }
            var flushed: Int
            do {
                flushed = deflater.deflate(buf, 0, buf.size, Deflater.SYNC_FLUSH)
                if (flushed > 0) out.write(buf, 0, flushed)
            } while (flushed == buf.size)

            deflater.finish()
            while (!deflater.finished()) {
                val n = deflater.deflate(buf, 0, buf.size)
                if (n > 0) out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun assertLrecError(expected: LrecErrorCode, block: () -> Unit): LrecException {
        try {
            block()
            fail("Expected LrecException($expected) but succeeded")
        } catch (e: LrecException) {
            assertEquals("Unexpected error code (${e.message})", expected, e.code)
            return e
        }
        throw AssertionError("Unreachable")
    }
}
