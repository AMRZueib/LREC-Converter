package com.example.lrecconverter.engine.encoding

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.example.lrecconverter.bridge.LrecMp4EndTime
import com.example.lrecconverter.bridge.RepoCodecPortFactory
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Self-contained on-device instrumentation test suite for Batch 03 (MP4 H.264/AAC-LC and LAME MP3).
 */
class EncodingInstrumentationTestSuite(
    private val cacheRoot: File
) {

    data class TestCase(
        val name: String,
        val block: () -> String
    )

    fun allTests(): List<TestCase> = listOf(
        TestCase("testMp4H264AacStreaming", ::testMp4H264AacStreaming),
        TestCase("testMp4OddDimensionsPaddingWithoutStretching", ::testMp4OddDimensionsPaddingWithoutStretching),
        TestCase("testMp4VideoOnly", ::testMp4VideoOnly),
        TestCase("testMp4AudioRequestedWithoutPcmOmitsAacTrack", ::testMp4AudioRequestedWithoutPcmOmitsAacTrack),
        TestCase("testMp4SparseLastFrameHoldDuration", ::testMp4SparseLastFrameHoldDuration),
        TestCase("testMp4ValidationAndPcmOverlap", ::testMp4ValidationAndPcmOverlap),
        TestCase("testMp4CorrelatedAvMarkersAndDecodedProof", ::testMp4CorrelatedAvMarkersAndDecodedProof),
        TestCase("testLrecMp4AacPrimingAndContainerEnd", ::testLrecMp4AacPrimingAndContainerEnd),
        TestCase("testMp4CancellationAndExistingFileSafety", ::testMp4CancellationAndExistingFileSafety),
        TestCase("testMp3EightKhzAllBitrates", ::testMp3EightKhzAllBitrates),
        TestCase("testMp3DecodedPcmProofAndResamplingTiming", ::testMp3DecodedPcmProofAndResamplingTiming),
        TestCase("testMp3CancellationAndExistingFileSafety", ::testMp3CancellationAndExistingFileSafety)
    )

    private fun withTempWorkDir(name: String, block: (File) -> String): String {
        val dir = File(cacheRoot, "b03_${name}_${System.nanoTime()}")
        if (!dir.mkdirs() && !dir.exists()) {
            throw AssertionError("Failed to create test directory: ${dir.absolutePath}")
        }
        return try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun testMp4H264AacStreaming(): String = withTempWorkDir("mp4_av") { dir ->
        val outFile = File(dir, "av_320x240.mp4")
        val width = 320
        val height = 240
        val fps = 30
        val totalFrames = 75 // 2.5 seconds
        val sampleRate = 44_100
        val totalPcmSamples = (sampleRate * 25) / 10 // 2.5 seconds = 110,250 samples
        val recordingEndPtsUs = 2_500_000L

        val pcm = generatePcmPulsesToneAndSilence(sampleRate, totalPcmSamples)
        val config = Mp4EncodingConfig(
            width = width,
            height = height,
            videoBitrate = 1_000_000,
            frameRate = fps,
            iFrameIntervalSeconds = 1,
            includeAudio = true,
            audioSampleRateHz = sampleRate,
            audioBitrate = 64_000
        )

        val result = Mp4StreamEncoder(outFile, config).use { encoder ->
            streamInterleavedVideoAndAudio(
                encoder = encoder,
                width = width,
                height = height,
                totalFrames = totalFrames,
                fps = fps,
                pcm = pcm,
                sampleRate = sampleRate,
                useRgb24 = false
            )
            encoder.finish(recordingEndPtsUs)
        }

        assertTrue(outFile.exists() && outFile.length() > 1024L, "MP4 output file is missing or too small")
        assertTrue(result.hasAudioTrack, "Expected AAC audio track in AV MP4")
        assertEquals(totalFrames, result.videoFrameCount, "Video frame count mismatch")

        val inspected = inspectMp4WithExtractor(outFile)
        assertEquals(2, inspected.trackCount, "Expected 2 tracks (H.264 + AAC)")
        val video = inspected.videoTrack ?: throw AssertionError("Missing video/avc track")
        val audio = inspected.audioTrack ?: throw AssertionError("Missing audio/mp4a-latm track")

        assertEquals(width, video.width, "Video track width mismatch")
        assertEquals(height, video.height, "Video track height mismatch")
        assertTrue(video.durationUs >= 2_000_000L, "Video duration too short: ${video.durationUs}")
        assertEquals(totalFrames, video.sampleCount, "Extracted video sample count mismatch")
        assertTrue(video.monotonicPts, "Extracted video PTS not monotonic")
        assertTrue(video.lastPtsUs >= 2_300_000L, "Last video PTS too early: ${video.lastPtsUs}")

        assertEquals(sampleRate, audio.sampleRate, "Audio sample rate mismatch")
        assertEquals(1, audio.channelCount, "Audio channel count should be mono")
        assertTrue(audio.durationUs >= 2_000_000L, "Audio duration too short: ${audio.durationUs}")
        assertTrue(audio.sampleCount > 50, "Too few extracted audio samples: ${audio.sampleCount}")
        assertTrue(audio.monotonicPts, "Extracted audio PTS not monotonic")
        assertTrue(inspected.seekToMidSuccess, "MP4 seekTo mid-stream did not locate valid sync sample")

        "size=${outFile.length()}B videoSamples=${video.sampleCount} videoDurUs=${video.durationUs} " +
            "audioSamples=${audio.sampleCount} audioDurUs=${audio.durationUs}"
    }

    private fun testMp4OddDimensionsPaddingWithoutStretching(): String = withTempWorkDir("mp4_odd") { dir ->
        val outFile = File(dir, "odd_321x241.mp4")
        val width = 321
        val height = 241
        val fps = 24
        val totalFrames = 48 // 2.0 seconds
        val sampleRate = 16_000
        val totalPcmSamples = sampleRate * 2 // 2.0 seconds
        val recordingEndPtsUs = 2_000_000L

        val pcm = generatePcmPulsesToneAndSilence(sampleRate, totalPcmSamples)
        val config = Mp4EncodingConfig(
            width = width,
            height = height,
            videoBitrate = 1_000_000,
            frameRate = fps,
            iFrameIntervalSeconds = 1,
            includeAudio = true,
            audioSampleRateHz = sampleRate,
            audioBitrate = 64_000
        )

        val result = Mp4StreamEncoder(outFile, config).use { encoder ->
            streamInterleavedVideoAndAudio(
                encoder = encoder,
                width = width,
                height = height,
                totalFrames = totalFrames,
                fps = fps,
                pcm = pcm,
                sampleRate = sampleRate,
                useRgb24 = true
            )
            encoder.finish(recordingEndPtsUs)
        }

        assertEquals(width, result.requestedWidth, "Requested width mismatch")
        assertEquals(height, result.requestedHeight, "Requested height mismatch")
        assertTrue(result.encodedWidth >= width + 1 && (result.encodedWidth % 2 == 0),
            "Encoded width should be padded to even >=322, got ${result.encodedWidth}")
        assertTrue(result.encodedHeight >= height + 1 && (result.encodedHeight % 2 == 0),
            "Encoded height should be padded to even >=242, got ${result.encodedHeight}")

        val inspected = inspectMp4WithExtractor(outFile)
        assertEquals(2, inspected.trackCount, "Expected 2 tracks for odd-size AV MP4")
        val video = inspected.videoTrack ?: throw AssertionError("Missing video/avc track")
        assertTrue(video.width >= result.encodedWidth, "Extractor video width < encodedWidth")
        assertTrue(video.height >= result.encodedHeight, "Extractor video height < encodedHeight")
        assertEquals(totalFrames, video.sampleCount, "Odd-size video sample count mismatch")

        val retriever = MediaMetadataRetriever()
        val decodedDims: String
        try {
            retriever.setDataSource(outFile.absolutePath)
            val bmp = retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: throw AssertionError("MediaMetadataRetriever returned null frame for odd-size MP4")
            try {
                assertTrue(bmp.width >= width && bmp.height >= height,
                    "Decoded frame smaller than requested ${width}x${height}: ${bmp.width}x${bmp.height}")
                val activePixel = bmp.getPixel(width - 20, height - 20)
                val activeR = (activePixel ushr 16) and 0xFF
                val activeG = (activePixel ushr 8) and 0xFF
                assertTrue(activeR > 140 && activeG > 140,
                    "Active region bottom-right corner unexpected RGB ($activeR,$activeG) indicating stretch/shift")
                if (bmp.width >= width + 4) {
                    val padPixel = bmp.getPixel(bmp.width - 2, height / 2)
                    val pr = (padPixel ushr 16) and 0xFF
                    val pg = (padPixel ushr 8) and 0xFF
                    val pb = padPixel and 0xFF
                    assertTrue(pr < 65 && pg < 65 && pb < 65,
                        "Right padded border not black: RGB=($pr,$pg,$pb)")
                }
                decodedDims = "${bmp.width}x${bmp.height}"
            } finally {
                bmp.recycle()
            }
        } finally {
            retriever.release()
        }

        "requested=${width}x${height} encoded=${result.encodedWidth}x${result.encodedHeight} " +
            "decoded=$decodedDims videoSamples=${video.sampleCount}"
    }

    private fun testMp4VideoOnly(): String = withTempWorkDir("mp4_vonly") { dir ->
        val outFile = File(dir, "video_only.mp4")
        val width = 320
        val height = 240
        val fps = 25
        val totalFrames = 50 // 2.0 seconds
        val recordingEndPtsUs = 2_000_000L

        val argb = IntArray(width * height)
        val config = Mp4EncodingConfig(
            width = width,
            height = height,
            videoBitrate = 900_000,
            frameRate = fps,
            includeAudio = false
        )

        val result = Mp4StreamEncoder(outFile, config).use { encoder ->
            for (i in 0 until totalFrames) {
                fillSyntheticArgbFrame(argb, width, height, i)
                val ptsUs = (i * 1_000_000L) / fps
                encoder.writeVideoFrameArgb(argb, width, height, ptsUs)
            }
            encoder.finish(recordingEndPtsUs)
        }

        assertTrue(!result.hasAudioTrack, "Video-only MP4 must not have audio track")
        val inspected = inspectMp4WithExtractor(outFile)
        assertEquals(1, inspected.trackCount, "Video-only MP4 must have exactly 1 track")
        val video = inspected.videoTrack ?: throw AssertionError("Missing video/avc track")
        assertTrue(inspected.audioTrack == null, "Video-only MP4 must not contain audio track")
        assertEquals(totalFrames, video.sampleCount, "Video-only sample count mismatch")
        assertTrue(video.durationUs >= 1_900_000L, "Video-only duration too short: ${video.durationUs}")

        "tracks=1 videoSamples=${video.sampleCount} durUs=${video.durationUs}"
    }

    private fun testMp4AudioRequestedWithoutPcmOmitsAacTrack(): String =
        withTempWorkDir("mp4_nopcm") { dir ->
            val outFile = File(dir, "audio_requested_no_pcm.mp4")
            val width = 320
            val height = 240
            val fps = 30
            val totalFrames = 30 // 1.0 second
            val recordingEndPtsUs = 1_000_000L

            val argb = IntArray(width * height)
            val config = Mp4EncodingConfig(
                width = width,
                height = height,
                frameRate = fps,
                includeAudio = true,
                audioSampleRateHz = 44_100,
                audioBitrate = 64_000
            )

            val result = Mp4StreamEncoder(outFile, config).use { encoder ->
                for (i in 0 until totalFrames) {
                    fillSyntheticArgbFrame(argb, width, height, i)
                    encoder.writeVideoFrameArgb(argb, width, height, (i * 1_000_000L) / fps)
                }
                encoder.finish(recordingEndPtsUs)
            }

            assertTrue(!result.hasAudioTrack, "AAC track must be omitted when no PCM was supplied")
            val inspected = inspectMp4WithExtractor(outFile)
            assertEquals(1, inspected.trackCount, "Expected 1 track when PCM is unavailable")
            "tracks=1 videoSamples=${inspected.videoTrack?.sampleCount}"
        }

    private fun testMp4SparseLastFrameHoldDuration(): String = withTempWorkDir("mp4_hold") { dir ->
        val outFile = File(dir, "sparse_hold.mp4")
        val width = 320
        val height = 240
        val referenceDurationUs = 2_000_000L
        val framePts = longArrayOf(0L, 200_000L, 500_000L)
        val frameColors = intArrayOf(
            packRgb(245, 20, 20),
            packRgb(20, 245, 20),
            packRgb(20, 20, 245)
        )
        val argb = IntArray(width * height)
        val config = Mp4EncodingConfig(
            width = width,
            height = height,
            videoBitrate = 800_000,
            frameRate = 30,
            iFrameIntervalSeconds = 1,
            includeAudio = false
        )

        val result = Mp4StreamEncoder(outFile, config).use { encoder ->
            for (idx in framePts.indices) {
                argb.fill(frameColors[idx])
                encoder.writeVideoFrameArgb(argb, width, height, framePts[idx])
            }
            encoder.finish(referenceDurationUs)
        }

        assertEquals(500_000L, result.lastVideoPtsUs, "Last video muxed PTS mismatch")
        assertEquals(referenceDurationUs, result.recordingEndPtsUs, "Recording end PTS mismatch")

        val inspected = inspectMp4WithExtractor(outFile)
        val video = inspected.videoTrack ?: throw AssertionError("Missing video track in sparse hold MP4")
        assertEquals(framePts.size, video.sampleCount, "Sparse video sample count mismatch")
        // Without explicit MediaMuxer empty EOS marker, last frame delta (300ms) yields ~800ms total.
        assertTrue(
            video.durationUs in 1_900_000L..2_100_000L,
            "Sparse/held last frame duration did not reach reference 2.0s: extractorDurUs=${video.durationUs}"
        )

        val retriever = MediaMetadataRetriever()
        val retrieverDurMs: Long
        try {
            retriever.setDataSource(outFile.absolutePath)
            retrieverDurMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            assertTrue(
                retrieverDurMs in 1_900L..2_100L,
                "MediaMetadataRetriever duration mismatch for held last frame: ${retrieverDurMs}ms"
            )
            val heldBmp = retriever.getFrameAtTime(1_800_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: throw AssertionError("Failed to extract held last frame near 1.8s")
            try {
                val rgb = sampleCenterAverageRgb(heldBmp)
                assertTrue(
                    rgb[2] >= 150 && rgb[2] > rgb[0] + 70 && rgb[2] > rgb[1] + 70,
                    "Held frame at 1.8s did not match final BLUE marker: RGB=(${rgb[0]},${rgb[1]},${rgb[2]})"
                )
            } finally {
                heldBmp.recycle()
            }
        } finally {
            retriever.release()
        }

        "refDurUs=$referenceDurationUs extractorDurUs=${video.durationUs} retrieverDurMs=$retrieverDurMs"
    }

    private fun testMp4ValidationAndPcmOverlap(): String = withTempWorkDir("mp4_validate") { dir ->
        // Verify oversized dimension bounds reject before allocation overflow.
        val overflowFile = File(dir, "overflow_dims.mp4")
        var threwOverflow = false
        try {
            Mp4StreamEncoder(
                overflowFile,
                Mp4EncodingConfig(width = 100_000, height = 100_000, includeAudio = false)
            ).use { }
        } catch (_: EncodingException) {
            threwOverflow = true
        }
        assertTrue(threwOverflow, "Expected EncodingException for overflowing video dimensions")
        assertTrue(!overflowFile.exists(), "Overflow config should not leave output file")

        // Verify 8 kHz PCM audio in MP4 works and overlapping chunks / short finish fail cleanly.
        val overlapFile = File(dir, "overlap_8k.mp4")
        val argb = IntArray(320 * 240)
        val pcmChunk = ShortArray(1_000) { 1_000 } // 125_000 us @ 8 kHz
        var threwOverlap = false
        Mp4StreamEncoder(
            overlapFile,
            Mp4EncodingConfig(
                width = 320,
                height = 240,
                frameRate = 10,
                includeAudio = true,
                audioSampleRateHz = 8_000,
                audioBitrate = 32_000
            )
        ).use { encoder ->
            encoder.writeVideoFrameArgb(argb, 320, 240, 0L)
            encoder.writeAudioPcm16(pcmChunk, 0, pcmChunk.size, 0L)
            try {
                encoder.writeAudioPcm16(pcmChunk, 0, pcmChunk.size, 100_000L)
            } catch (_: EncodingException) {
                threwOverlap = true
            }
            assertTrue(threwOverlap, "Expected EncodingException for overlapping 8 kHz PCM chunk")
            // Valid contiguous chunk [125_000, 250_000) and finish at 250_000 us.
            encoder.writeAudioPcm16(pcmChunk, 0, pcmChunk.size, 125_000L)
            encoder.writeVideoFrameArgb(argb, 320, 240, 125_000L)
            encoder.finish(250_000L)
        }
        assertTrue(overlapFile.exists(), "Valid 8 kHz MP4 stream after rejected overlap failed to finish")

        // Verify finish() rejects recordingEndPtsUs preceding submitted PCM extent and Long.MAX_VALUE.
        val earlyFinishFile = File(dir, "early_finish.mp4")
        var threwEarlyFinish = false
        try {
            Mp4StreamEncoder(
                earlyFinishFile,
                Mp4EncodingConfig(
                    width = 320,
                    height = 240,
                    includeAudio = true,
                    audioSampleRateHz = 8_000,
                    audioBitrate = 32_000
                )
            ).use { encoder ->
                encoder.writeVideoFrameArgb(argb, 320, 240, 0L)
                encoder.writeAudioPcm16(pcmChunk, 0, pcmChunk.size, 100_000L) // extent = 225_000 us
                encoder.finish(200_000L)
            }
        } catch (_: EncodingException) {
            threwEarlyFinish = true
        }
        assertTrue(threwEarlyFinish, "Expected EncodingException when finish precedes submitted PCM extent")
        assertTrue(!earlyFinishFile.exists(), "Failed early finish must clean up exclusive output")

        val nonFiniteFile = File(dir, "nonfinite_finish.mp4")
        var threwNonFinite = false
        try {
            Mp4StreamEncoder(
                nonFiniteFile,
                Mp4EncodingConfig(width = 320, height = 240, includeAudio = false)
            ).use { encoder ->
                encoder.writeVideoFrameArgb(argb, 320, 240, 0L)
                encoder.finish(Long.MAX_VALUE)
            }
        } catch (_: EncodingException) {
            threwNonFinite = true
        }
        assertTrue(threwNonFinite, "Expected EncodingException for non-finite Long.MAX_VALUE finish")
        assertTrue(!nonFiniteFile.exists(), "Non-finite finish must clean up exclusive output")

        "8kHzOk=true overlapRejected=true extentValidated=true overflowBounded=true"
    }

    private fun testMp4CorrelatedAvMarkersAndDecodedProof(): String = withTempWorkDir("mp4_proof") { dir ->
        val outFile = File(dir, "correlated_av_markers.mp4")
        val width = 320
        val height = 240
        val fps = 30
        val totalFrames = 75 // 2.5 s
        val sampleRate = 16_000
        val totalPcmSamples = (sampleRate * 25) / 10 // 40,000 samples = 2.5 s
        val recordingEndPtsUs = 2_500_000L

        val windowsMs = listOf(
            0L to 350L,       // Beginning marker (center 175 ms)
            1_050L to 1_400L, // Middle marker (center 1225 ms)
            2_050L to 2_400L  // End marker (center 2225 ms)
        )
        val markerColors = intArrayOf(
            packRgb(245, 20, 20), // Red
            packRgb(20, 245, 20), // Green
            packRgb(20, 20, 245)  // Blue
        )
        val darkBg = packRgb(20, 20, 20)
        val pcm = generateMarkerBurstPcm(sampleRate, totalPcmSamples, windowsMs)

        val config = Mp4EncodingConfig(
            width = width,
            height = height,
            videoBitrate = 1_000_000,
            frameRate = fps,
            iFrameIntervalSeconds = 1,
            includeAudio = true,
            audioSampleRateHz = sampleRate,
            audioBitrate = 64_000
        )

        val result = Mp4StreamEncoder(outFile, config).use { encoder ->
            val argb = IntArray(width * height)
            var nextAudioSample = 0
            val audioChunkSize = 1024
            for (frameIdx in 0 until totalFrames) {
                val videoPtsUs = (frameIdx * 1_000_000L) / fps
                val frameMs = videoPtsUs / 1_000L
                val markerIdx = windowsMs.indexOfFirst { (s, e) -> frameMs in s until e }
                argb.fill(if (markerIdx >= 0) markerColors[markerIdx] else darkBg)
                encoder.writeVideoFrameArgb(argb, width, height, videoPtsUs)

                val targetAudioSample = minOf(
                    pcm.size,
                    (((frameIdx + 1).toLong() * sampleRate) / fps).toInt()
                )
                while (nextAudioSample < targetAudioSample) {
                    val len = minOf(audioChunkSize, pcm.size - nextAudioSample)
                    val audioPtsUs = (nextAudioSample.toLong() * 1_000_000L) / sampleRate
                    encoder.writeAudioPcm16(pcm, nextAudioSample, len, audioPtsUs)
                    nextAudioSample += len
                }
            }
            while (nextAudioSample < pcm.size) {
                val len = minOf(audioChunkSize, pcm.size - nextAudioSample)
                val audioPtsUs = (nextAudioSample.toLong() * 1_000_000L) / sampleRate
                encoder.writeAudioPcm16(pcm, nextAudioSample, len, audioPtsUs)
                nextAudioSample += len
            }
            encoder.finish(recordingEndPtsUs)
        }

        // 1. Decode H.264 RGB frames via MediaMetadataRetriever across [0, 2450ms] every 50ms.
        val videoMarkerTimes = arrayOf(mutableListOf<Long>(), mutableListOf<Long>(), mutableListOf<Long>())
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(outFile.absolutePath)
            var tMs = 0L
            while (tMs <= 2_450L) {
                val bmp = retriever.getFrameAtTime(tMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: throw AssertionError("Null decoded frame at ${tMs}ms")
                try {
                    val rgb = sampleCenterAverageRgb(bmp)
                    val idx = classifyMarkerColor(rgb[0], rgb[1], rgb[2])
                    if (idx >= 0) {
                        videoMarkerTimes[idx].add(tMs)
                    }
                } finally {
                    bmp.recycle()
                }
                tMs += 50L
            }
        } finally {
            retriever.release()
        }

        // 2. Decode AAC track via MediaCodec to measure PCM burst centers and codec padding.
        val decodedAudio = decodeAudioTrackToPcmBuckets(outFile, bucketMs = 25L)
        assertEquals(sampleRate, decodedAudio.sampleRateHz, "Decoded AAC sample rate mismatch")
        val aacPaddingDeltaSamples = decodedAudio.totalDecodedSamples - result.audioSamplesSubmitted
        assertTrue(
            decodedAudio.totalDecodedSamples >= result.audioSamplesSubmitted,
            "Decoded AAC samples (${decodedAudio.totalDecodedSamples}) < submitted (${result.audioSamplesSubmitted})"
        )

        val audioClusters = findActiveAudioClusters(decodedAudio.bucketRms, decodedAudio.bucketMs, rmsThreshold = 1_500.0)
        assertEquals(3, audioClusters.size, "Expected 3 decoded AAC tone bursts, found ${audioClusters.size}")

        val markerNames = listOf("begin", "mid", "end")
        var maxDeltaMs = 0L
        val timingParts = mutableListOf<String>()
        for (i in 0 until 3) {
            val vTimes = videoMarkerTimes[i]
            assertTrue(vTimes.isNotEmpty(), "Missing decoded video ${markerNames[i]} marker")
            val vCenterMs = (vTimes.first() + vTimes.last()) / 2L
            val aCenterMs = audioClusters[i].centerMs
            val deltaMs = abs(vCenterMs - aCenterMs)
            maxDeltaMs = maxOf(maxDeltaMs, deltaMs)
            assertTrue(
                deltaMs <= 250L,
                "A/V marker ${markerNames[i]} delta exceeded 250ms: video=${vCenterMs}ms audio=${aCenterMs}ms delta=${deltaMs}ms"
            )
            timingParts.add("${markerNames[i]}(v=${vCenterMs}ms,a=${aCenterMs}ms,d=${deltaMs}ms)")
        }

        "${timingParts.joinToString(" ")} maxDeltaMs=$maxDeltaMs " +
            "aacSubmitted=${result.audioSamplesSubmitted} aacDecoded=${decodedAudio.totalDecodedSamples} " +
            "aacPaddingSamples=$aacPaddingDeltaSamples"
    }

    private fun testLrecMp4AacPrimingAndContainerEnd(): String = withTempWorkDir("lrec_mp4_timing") { dir ->
        val output = File(dir, "lrec_timing.mp4")
        val sampleRate = 8_000
        val sourceDurationUs = 2_400_000L
        val windowsMs = listOf(150L to 350L, 1_000L to 1_200L, 1_900L to 2_100L)
        val pcm = generateMarkerBurstPcm(sampleRate, 19_200, windowsMs)
        val width = 160
        val height = 120
        val frame = IntArray(width * height) { packRgb(60, 90, 120) }
        val endPtsUs = LrecMp4EndTime.computeEndPtsUs(sourceDurationUs, 2_700L, 0L, true)
        RepoCodecPortFactory().createMp4Encoder(
            output, width, height, true, sampleRate, EncodingCancellationSignal()
        ).use { encoder ->
            val samplesPerFrame = 320
            for (offset in pcm.indices step samplesPerFrame) {
                val ptsUs = offset * 1_000_000L / sampleRate
                encoder.writeVideoFrameArgb(frame, width, height, ptsUs)
                encoder.writeAudioPcm16(pcm, offset, samplesPerFrame, ptsUs)
            }
            encoder.finish(endPtsUs)
        }

        val decoded = decodeAudioTrackToPcmBuckets(output, bucketMs = 10L)
        assertEquals(24_000, decoded.sampleRateHz, "LREC AAC rate mismatch")
        val markers = findActiveAudioClusters(decoded.bucketRms, decoded.bucketMs, rmsThreshold = 1_500.0)
        assertEquals(windowsMs.size, markers.size, "Missing decoded AAC markers")
        val worstLagMs = markers.zip(windowsMs).maxOf { (marker, window) ->
            abs(marker.centerMs - (window.first + window.second) / 2L)
        }
        assertTrue(worstLagMs < 180L, "Decoded AAC marker lag too high: ${worstLagMs}ms")
        val video = inspectMp4WithExtractor(output).videoTrack ?: throw AssertionError("Missing video")
        assertTrue(abs(video.durationUs - endPtsUs) <= 40_000L, "Container-end hold missing")
        "sampleRate=${decoded.sampleRateHz} lagMs=$worstLagMs videoEndUs=${video.durationUs}"
    }

    private fun testMp4CancellationAndExistingFileSafety(): String =
        withTempWorkDir("mp4_safety") { dir ->
            val sentinelFile = File(dir, "existing_sentinel.mp4")
            val sentinelText = "DO_NOT_OVERWRITE_OR_DELETE_MP4"
            sentinelFile.writeText(sentinelText, Charsets.UTF_8)

            var threwExisting = false
            try {
                Mp4StreamEncoder(
                    sentinelFile,
                    Mp4EncodingConfig(width = 320, height = 240, includeAudio = false)
                ).use { }
            } catch (_: OutputFileExistsException) {
                threwExisting = true
            }
            assertTrue(threwExisting, "Expected OutputFileExistsException for existing MP4 target")
            assertTrue(sentinelFile.exists(), "Existing sentinel MP4 file was deleted")
            assertEquals(sentinelText, sentinelFile.readText(Charsets.UTF_8), "Existing MP4 file was modified")

            val cancelledFile = File(dir, "cancelled_output.mp4")
            val signal = EncodingCancellationSignal()
            val argb = IntArray(320 * 240)
            var threwCancelled = false
            try {
                Mp4StreamEncoder(
                    cancelledFile,
                    Mp4EncodingConfig(width = 320, height = 240, includeAudio = false),
                    signal
                ).use { encoder ->
                    for (i in 0 until 20) {
                        if (i == 8) {
                            signal.cancel()
                        }
                        fillSyntheticArgbFrame(argb, 320, 240, i)
                        encoder.writeVideoFrameArgb(argb, 320, 240, i * 33_333L)
                    }
                    encoder.finish(700_000L)
                }
            } catch (_: EncodingCancelledException) {
                threwCancelled = true
            }
            assertTrue(threwCancelled, "Expected EncodingCancelledException on MP4 cancel")
            assertTrue(!cancelledFile.exists(), "Exclusively created MP4 output must be deleted on cancellation")

            "sentinelPreserved=true cancelledCleanup=true"
        }

    private fun testMp3EightKhzAllBitrates(): String = withTempWorkDir("mp3_rates") { dir ->
        val inputRate = 8_000
        val totalSamples = 20_000 // 2.5 seconds @ 8 kHz
        val pcm = generatePcmPulsesToneAndSilence(inputRate, totalSamples)
        val rates = listOf(32, 64, 128)
        val details = mutableListOf<String>()

        for (bitrate in rates) {
            val outFile = File(dir, "mono_8k_${bitrate}kbps.mp3")
            val config = Mp3EncodingConfig(
                inputSampleRateHz = inputRate,
                bitrateKbps = bitrate
            )

            val result = Mp3StreamEncoder(outFile, config).use { encoder ->
                var offset = 0
                val chunk = 1_000
                while (offset < pcm.size) {
                    val len = minOf(chunk, pcm.size - offset)
                    encoder.writeMonoPcm16(pcm, offset, len)
                    offset += len
                }
                encoder.finish()
            }

            assertTrue(outFile.exists() && outFile.length() > 128L, "MP3 output missing/empty for $bitrate kbps")
            assertEquals(bitrate, result.bitrateKbps, "MP3 bitrate mismatch for $bitrate kbps")
            val expectedOutRate = if (bitrate == 32) 8_000 else 24_000
            assertEquals(expectedOutRate, result.outputSampleRateHz, "MP3 default output sample rate mismatch for $bitrate kbps")
            assertTrue(result.encoderDelaySamples > 0, "Expected non-zero LAME encoder delay")
            assertTrue(result.encoderPaddingSamples >= 0, "Expected non-negative LAME encoder padding")
            assertTrue(result.xingInfoTagWritten, "Expected seekable Xing/Info header tag for $bitrate kbps")

            val fileBytes = outFile.readBytes()
            val headerInfo = parseFirstMp3FrameAndInfoTag(fileBytes)
            assertEquals(bitrate, headerInfo.bitrateKbps, "Parsed MP3 header bitrate mismatch")
            assertEquals(expectedOutRate, headerInfo.sampleRateHz, "Parsed MP3 header sample rate mismatch")
            assertTrue(headerInfo.isMono, "Parsed MP3 header channel mode is not mono")
            assertTrue(headerInfo.hasInfoOrXingTag, "Missing Info/Xing tag in first MP3 frame")

            val extracted = inspectMp3WithExtractor(outFile)
            assertEquals(expectedOutRate, extracted.sampleRate, "Extractor MP3 sample rate mismatch")
            assertEquals(1, extracted.channelCount, "Extractor MP3 channel count mismatch")
            assertTrue(extracted.durationUs >= 2_200_000L, "Extractor MP3 duration too short: ${extracted.durationUs}")
            assertTrue(extracted.sampleCount > 10, "Extractor read too few MP3 frames: ${extracted.sampleCount}")
            assertTrue(extracted.seekSucceeded, "MP3 MediaExtractor seekTo mid-stream failed")

            details.add(
                "${bitrate}kbps(out=${result.outputSampleRateHz}Hz,bytes=${result.bytesWritten}," +
                    "delay=${result.encoderDelaySamples},pad=${result.encoderPaddingSamples}," +
                    "durUs=${extracted.durationUs},tag=${headerInfo.tagLabel})"
            )
        }

        // Also exercise explicitly requested 8000 Hz outputSampleRateHz at 32 kbps.
        val explicit8kFile = File(dir, "mono_8k_explicit_32kbps.mp3")
        val explicit8kResult = Mp3StreamEncoder(
            explicit8kFile,
            Mp3EncodingConfig(
                inputSampleRateHz = inputRate,
                bitrateKbps = 32,
                outputSampleRateHz = 8_000
            )
        ).use { encoder ->
            encoder.writeMonoPcm16(pcm, 0, pcm.size)
            encoder.finish()
        }
        assertEquals(8_000, explicit8kResult.outputSampleRateHz, "Explicit 8 kHz output rate mismatch")
        val explicitHeader = parseFirstMp3FrameAndInfoTag(explicit8kFile.readBytes())
        assertEquals(8_000, explicitHeader.sampleRateHz, "Explicit 8 kHz MP3 header rate mismatch")
        details.add("explicit32kbps(out=${explicit8kResult.outputSampleRateHz}Hz)")

        details.joinToString("; ")
    }

    private fun testMp3DecodedPcmProofAndResamplingTiming(): String = withTempWorkDir("mp3_proof") { dir ->
        val inputRate = 8_000
        val totalSamples = 20_000 // 2.5s @ 8 kHz
        val windowsMs = listOf(
            0L to 350L,
            1_050L to 1_400L,
            2_050L to 2_400L
        )
        val pcm = generateMarkerBurstPcm(inputRate, totalSamples, windowsMs)
        val configs = listOf(
            Mp3EncodingConfig(inputSampleRateHz = inputRate, bitrateKbps = 64, outputSampleRateHz = null),
            Mp3EncodingConfig(inputSampleRateHz = inputRate, bitrateKbps = 32, outputSampleRateHz = 8_000)
        )
        val summaries = mutableListOf<String>()

        for (cfg in configs) {
            val outRateExpected = cfg.outputSampleRateHz ?: 24_000
            val outFile = File(dir, "proof_${cfg.bitrateKbps}_${outRateExpected}.mp3")
            val result = Mp3StreamEncoder(outFile, cfg).use { encoder ->
                encoder.writeMonoPcm16(pcm, 0, pcm.size)
                encoder.finish()
            }

            val fileBytes = outFile.readBytes()
            val header = parseFirstMp3FrameAndInfoTag(fileBytes)
            assertTrue(header.hasLameTag, "Expected LAME extension tag in MP3 header")
            assertEquals(result.encoderDelaySamples, header.lameDelaySamples,
                "LAME file delay (${header.lameDelaySamples}) != result (${result.encoderDelaySamples})")
            assertEquals(result.encoderPaddingSamples, header.lamePaddingSamples,
                "LAME file padding (${header.lamePaddingSamples}) != result (${result.encoderPaddingSamples})")

            val contentDurationUs = result.inputDurationUs // 2_500_000L
            val extracted = inspectMp3WithExtractor(outFile)
            val mpegFrameSamples = header.audioFrameCount.toLong() * result.frameSizeSamples.toLong()
            val resampledInputSamples = (totalSamples.toLong() * result.outputSampleRateHz) / inputRate
            val expectedWithDelayPad = resampledInputSamples + header.lameDelaySamples + header.lamePaddingSamples
            assertTrue(
                abs(mpegFrameSamples - expectedWithDelayPad) <= result.frameSizeSamples,
                "MPEG audio frame samples ($mpegFrameSamples) diverged from resampled+delay+pad ($expectedWithDelayPad)"
            )

            // Decode actual MP3 frames via MediaCodec (audio/mpeg).
            val decoded = decodeAudioTrackToPcmBuckets(outFile, bucketMs = 25L)
            assertEquals(outRateExpected, decoded.sampleRateHz, "Decoded MP3 sample rate mismatch")
            val decodedDurationUs = (decoded.totalDecodedSamples * 1_000_000L) / decoded.sampleRateHz
            // Distinguish extractor duration (container/frame total including delay+padding) from content duration.
            val delayPadUs = ((header.lameDelaySamples + header.lamePaddingSamples).toLong() * 1_000_000L) /
                result.outputSampleRateHz
            assertTrue(
                extracted.durationUs >= contentDurationUs - 50_000L,
                "Extractor duration (${extracted.durationUs}) unexpectedly shorter than content ($contentDurationUs)"
            )
            assertTrue(
                decodedDurationUs >= contentDurationUs - delayPadUs - 50_000L,
                "Decoded MP3 PCM duration ($decodedDurationUs) too short vs content ($contentDurationUs)"
            )

            val clusters = findActiveAudioClusters(decoded.bucketRms, decoded.bucketMs, rmsThreshold = 1_500.0)
            assertEquals(3, clusters.size, "Expected 3 decoded MP3 tone bursts, found ${clusters.size}")
            var maxDeltaMs = 0L
            val burstInfo = mutableListOf<String>()
            for (i in 0 until 3) {
                val expectedCenterMs = (windowsMs[i].first + windowsMs[i].second) / 2L
                val observedCenterMs = clusters[i].centerMs
                val deltaMs = abs(observedCenterMs - expectedCenterMs)
                maxDeltaMs = maxOf(maxDeltaMs, deltaMs)
                assertTrue(
                    deltaMs <= 250L,
                    "Decoded MP3 burst $i drifted: expected=${expectedCenterMs}ms observed=${observedCenterMs}ms"
                )
                burstInfo.add("b$i=${observedCenterMs}ms(d=${deltaMs}ms)")
            }

            summaries.add(
                "${cfg.bitrateKbps}k@${outRateExpected}Hz(contentUs=$contentDurationUs,extUs=${extracted.durationUs}," +
                    "decUs=$decodedDurationUs,delay=${header.lameDelaySamples},pad=${header.lamePaddingSamples}," +
                    "maxDeltaMs=$maxDeltaMs,${burstInfo.joinToString(",")})"
            )
        }

        summaries.joinToString("; ")
    }

    private fun testMp3CancellationAndExistingFileSafety(): String =
        withTempWorkDir("mp3_safety") { dir ->
            val sentinelFile = File(dir, "existing_sentinel.mp3")
            val sentinelBytes = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02)
            sentinelFile.writeBytes(sentinelBytes)

            var threwExisting = false
            try {
                Mp3StreamEncoder(
                    sentinelFile,
                    Mp3EncodingConfig(inputSampleRateHz = 8_000, bitrateKbps = 128)
                ).use { }
            } catch (_: OutputFileExistsException) {
                threwExisting = true
            }
            assertTrue(threwExisting, "Expected OutputFileExistsException for existing MP3 target")
            assertTrue(sentinelFile.exists(), "Existing sentinel MP3 file was deleted")
            assertTrue(sentinelFile.readBytes().contentEquals(sentinelBytes), "Existing MP3 sentinel bytes changed")

            val cancelTarget = File(dir, "cancelled.mp3")
            val signal = EncodingCancellationSignal()
            val pcm = generatePcmPulsesToneAndSilence(8_000, 4_000)
            var threwCancelled = false
            try {
                Mp3StreamEncoder(
                    cancelTarget,
                    Mp3EncodingConfig(inputSampleRateHz = 8_000, bitrateKbps = 64),
                    signal
                ).use { encoder ->
                    encoder.writeMonoPcm16(pcm, 0, 2_000)
                    signal.cancel()
                    encoder.writeMonoPcm16(pcm, 2_000, 2_000)
                    encoder.finish()
                }
            } catch (_: EncodingCancelledException) {
                threwCancelled = true
            }
            assertTrue(threwCancelled, "Expected EncodingCancelledException on MP3 cancel")
            assertTrue(!cancelTarget.exists(), "Cancelled MP3 target must not exist")
            val leftoverTempFiles = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue(leftoverTempFiles.isEmpty(), "Temporary MP3 files left behind: $leftoverTempFiles")

            // Destination created AFTER encoder init must not be clobbered on finish().
            val racedTarget = File(dir, "raced_after_init.mp3")
            val racedBytes = "CREATED_AFTER_INIT_DO_NOT_CLOBBER".toByteArray(Charsets.UTF_8)
            var threwRaced = false
            try {
                Mp3StreamEncoder(
                    racedTarget,
                    Mp3EncodingConfig(inputSampleRateHz = 8_000, bitrateKbps = 64)
                ).use { encoder ->
                    encoder.writeMonoPcm16(pcm, 0, pcm.size)
                    racedTarget.writeBytes(racedBytes)
                    encoder.finish()
                }
            } catch (_: OutputFileExistsException) {
                threwRaced = true
            }
            assertTrue(threwRaced, "Expected OutputFileExistsException when destination created after init")
            assertTrue(racedTarget.exists(), "Post-init destination file disappeared")
            assertTrue(racedTarget.readBytes().contentEquals(racedBytes), "Post-init destination file was clobbered")
            val leftoverAfterRace = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue(leftoverAfterRace.isEmpty(), "Temporary MP3 files left behind after race: $leftoverAfterRace")

            "sentinelPreserved=true postInitNoClobber=true tempCleaned=true"
        }

    private fun streamInterleavedVideoAndAudio(
        encoder: Mp4StreamEncoder,
        width: Int,
        height: Int,
        totalFrames: Int,
        fps: Int,
        pcm: ShortArray,
        sampleRate: Int,
        useRgb24: Boolean
    ) {
        val argb = if (!useRgb24) IntArray(width * height) else IntArray(0)
        val rgb24 = if (useRgb24) ByteArray(width * height * 3) else ByteArray(0)

        var nextAudioSample = 0
        val audioChunkSize = 1024

        for (frameIdx in 0 until totalFrames) {
            val videoPtsUs = (frameIdx * 1_000_000L) / fps
            if (useRgb24) {
                fillSyntheticRgb24Frame(rgb24, width, height, frameIdx)
                encoder.writeVideoFrameRgb24(rgb24, width, height, videoPtsUs)
            } else {
                fillSyntheticArgbFrame(argb, width, height, frameIdx)
                encoder.writeVideoFrameArgb(argb, width, height, videoPtsUs)
            }

            // Stream audio chunks whose start PTS <= next video frame PTS to keep tracks interleaved.
            val targetAudioSample = minOf(
                pcm.size,
                (((frameIdx + 1).toLong() * sampleRate) / fps).toInt()
            )
            while (nextAudioSample < targetAudioSample) {
                val len = minOf(audioChunkSize, pcm.size - nextAudioSample)
                val audioPtsUs = (nextAudioSample.toLong() * 1_000_000L) / sampleRate
                encoder.writeAudioPcm16(pcm, nextAudioSample, len, audioPtsUs)
                nextAudioSample += len
            }
        }
        while (nextAudioSample < pcm.size) {
            val len = minOf(audioChunkSize, pcm.size - nextAudioSample)
            val audioPtsUs = (nextAudioSample.toLong() * 1_000_000L) / sampleRate
            encoder.writeAudioPcm16(pcm, nextAudioSample, len, audioPtsUs)
            nextAudioSample += len
        }
    }

    private fun generatePcmPulsesToneAndSilence(sampleRateHz: Int, totalSamples: Int): ShortArray {
        val out = ShortArray(totalSamples)
        for (i in 0 until totalSamples) {
            val tSec = i.toDouble() / sampleRateHz.toDouble()
            val frac = i.toDouble() / totalSamples.toDouble()
            val sampleVal = when {
                frac < 0.24 -> sin(2.0 * PI * 440.0 * tSec) * 12000.0
                frac < 0.40 -> 0.0 // silence segment 1
                frac < 0.64 -> {
                    // 50 ms tone pulses / 50 ms silence
                    val ms = (i * 1000L) / sampleRateHz
                    if ((ms / 50L) % 2L == 0L) sin(2.0 * PI * 880.0 * tSec) * 16000.0 else 0.0
                }
                frac < 0.80 -> 0.0 // silence segment 2
                else -> sin(2.0 * PI * 523.25 * tSec) * 14000.0
            }
            out[i] = sampleVal.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun fillSyntheticArgbFrame(argb: IntArray, width: Int, height: Int, frameIdx: Int) {
        val barX = (frameIdx * 7) % width
        for (y in 0 until height) {
            val g = (y * 255) / maxOf(1, height - 1)
            for (x in 0 until width) {
                val r = (x * 255) / maxOf(1, width - 1)
                val b = ((frameIdx * 9) % 256)
                val inBar = abs(x - barX) < 12
                val pixel = if (inBar) {
                    (0xFF shl 24) or (255 shl 16) or (255 shl 8) or 32
                } else {
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                argb[y * width + x] = pixel
            }
        }
    }

    private fun fillSyntheticRgb24Frame(rgb: ByteArray, width: Int, height: Int, frameIdx: Int) {
        val barX = (frameIdx * 7) % width
        for (y in 0 until height) {
            val g = (y * 255) / maxOf(1, height - 1)
            for (x in 0 until width) {
                val r = (x * 255) / maxOf(1, width - 1)
                val b = ((frameIdx * 9) % 256)
                val inBar = abs(x - barX) < 12
                val idx = (y * width + x) * 3
                if (inBar) {
                    rgb[idx] = 255.toByte()
                    rgb[idx + 1] = 240.toByte()
                    rgb[idx + 2] = 32.toByte()
                } else {
                    rgb[idx] = r.toByte()
                    rgb[idx + 1] = g.toByte()
                    rgb[idx + 2] = b.toByte()
                }
            }
        }
    }

    private data class TrackInspection(
        val mime: String,
        val width: Int,
        val height: Int,
        val sampleRate: Int,
        val channelCount: Int,
        val durationUs: Long,
        val sampleCount: Int,
        val monotonicPts: Boolean,
        val lastPtsUs: Long
    )

    private data class Mp4Inspection(
        val trackCount: Int,
        val videoTrack: TrackInspection?,
        val audioTrack: TrackInspection?,
        val seekToMidSuccess: Boolean
    )

    private fun inspectMp4WithExtractor(file: File): Mp4Inspection {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackCount = extractor.trackCount
            var videoTrackIndex = -1
            var audioTrackIndex = -1
            var videoTrack: TrackInspection? = null
            var audioTrack: TrackInspection? = null

            for (i in 0 until trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/") && videoTrackIndex < 0) {
                    videoTrackIndex = i
                } else if (mime.startsWith("audio/") && audioTrackIndex < 0) {
                    audioTrackIndex = i
                }
            }

            if (videoTrackIndex >= 0) {
                videoTrack = readTrackSamples(extractor, videoTrackIndex)
            }
            if (audioTrackIndex >= 0) {
                audioTrack = readTrackSamples(extractor, audioTrackIndex)
            }

            var seekSuccess = false
            if (videoTrackIndex >= 0) {
                for (i in 0 until trackCount) extractor.unselectTrack(i)
                extractor.selectTrack(videoTrackIndex)
                extractor.seekTo(1_250_000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val seekPts = extractor.sampleTime
                seekSuccess = seekPts >= 0L && extractor.advance()
            }

            return Mp4Inspection(
                trackCount = trackCount,
                videoTrack = videoTrack,
                audioTrack = audioTrack,
                seekToMidSuccess = seekSuccess
            )
        } finally {
            extractor.release()
        }
    }

    private fun readTrackSamples(extractor: MediaExtractor, trackIndex: Int): TrackInspection {
        for (i in 0 until extractor.trackCount) {
            extractor.unselectTrack(i)
        }
        extractor.selectTrack(trackIndex)
        extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

        val fmt = extractor.getTrackFormat(trackIndex)
        val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
        val width = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 0
        val height = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
        val sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
        val channelCount = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
        val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L

        val scratch = ByteBuffer.allocate(512 * 1024)
        var count = 0
        var prevPts = -1L
        var monotonic = true

        while (true) {
            scratch.clear()
            val read = extractor.readSampleData(scratch, 0)
            if (read < 0) break
            val pts = extractor.sampleTime
            if (pts < 0L || pts < prevPts) {
                monotonic = false
            }
            prevPts = pts
            count++
            if (!extractor.advance()) break
        }

        return TrackInspection(
            mime = mime,
            width = width,
            height = height,
            sampleRate = sampleRate,
            channelCount = channelCount,
            durationUs = durationUs,
            sampleCount = count,
            monotonicPts = monotonic,
            lastPtsUs = prevPts
        )
    }

    private data class Mp3FrameHeaderInfo(
        val bitrateKbps: Int,
        val sampleRateHz: Int,
        val isMono: Boolean,
        val hasInfoOrXingTag: Boolean,
        val tagLabel: String,
        val hasLameTag: Boolean,
        val lameDelaySamples: Int,
        val lamePaddingSamples: Int,
        val audioFrameCount: Int
    )

    private fun parseFirstMp3FrameAndInfoTag(bytes: ByteArray): Mp3FrameHeaderInfo {
        var offset = 0
        // Skip optional ID3v2 header if present.
        if (bytes.size >= 10 &&
            bytes[0] == 'I'.code.toByte() &&
            bytes[1] == 'D'.code.toByte() &&
            bytes[2] == '3'.code.toByte()
        ) {
            val tagSize = ((bytes[6].toInt() and 0x7F) shl 21) or
                ((bytes[7].toInt() and 0x7F) shl 14) or
                ((bytes[8].toInt() and 0x7F) shl 7) or
                (bytes[9].toInt() and 0x7F)
            offset = 10 + tagSize
        }

        var syncPos = -1
        while (offset + 4 <= bytes.size) {
            val b0 = bytes[offset].toInt() and 0xFF
            val b1 = bytes[offset + 1].toInt() and 0xFF
            if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) {
                syncPos = offset
                break
            }
            offset++
        }
        assertTrue(syncPos >= 0, "No MPEG audio sync word found in MP3 output")

        val b1 = bytes[syncPos + 1].toInt() and 0xFF
        val b2 = bytes[syncPos + 2].toInt() and 0xFF
        val b3 = bytes[syncPos + 3].toInt() and 0xFF

        val versionBits = (b1 ushr 3) and 0x03
        val layerBits = (b1 ushr 1) and 0x03
        assertEquals(1, layerBits, "Expected Layer III MP3 frame")

        val brIdx = (b2 ushr 4) and 0x0F
        val srIdx = (b2 ushr 2) and 0x03
        val chMode = (b3 ushr 6) and 0x03

        val bitrateTableMpeg2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
        val bitrateTableMpeg1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        val bitrateKbps = if (versionBits == 3) bitrateTableMpeg1[brIdx] else bitrateTableMpeg2[brIdx]

        val sampleRateHz = when (versionBits) {
            0 -> intArrayOf(11_025, 12_000, 8_000, 0)[srIdx]
            2 -> intArrayOf(22_050, 24_000, 16_000, 0)[srIdx]
            3 -> intArrayOf(44_100, 48_000, 32_000, 0)[srIdx]
            else -> 0
        }

        val sideInfoSize = if (versionBits == 3) {
            if (chMode == 3) 17 else 32
        } else {
            if (chMode == 3) 9 else 17
        }
        val tagOffset = syncPos + 4 + sideInfoSize
        var tagLabel = ""
        if (tagOffset + 4 <= bytes.size) {
            tagLabel = String(bytes, tagOffset, 4, Charsets.US_ASCII)
        }
        val hasTag = tagLabel == "Info" || tagLabel == "Xing"

        var hasLameTag = false
        var lameDelay = 0
        var lamePadding = 0
        if (hasTag && tagOffset + 8 <= bytes.size) {
            val flags = readIntBigEndian(bytes, tagOffset + 4)
            var p = tagOffset + 8
            if ((flags and 0x01) != 0) p += 4
            if ((flags and 0x02) != 0) p += 4
            if ((flags and 0x04) != 0) p += 100
            if ((flags and 0x08) != 0) p += 4
            if (p + 24 <= bytes.size && String(bytes, p, 4, Charsets.US_ASCII) == "LAME") {
                hasLameTag = true
                val d0 = bytes[p + 21].toInt() and 0xFF
                val d1 = bytes[p + 22].toInt() and 0xFF
                val d2 = bytes[p + 23].toInt() and 0xFF
                lameDelay = (d0 shl 4) or (d1 ushr 4)
                lamePadding = ((d1 and 0x0F) shl 8) or d2
            }
        }

        val totalFrames = countMpegFrames(bytes, syncPos)
        val audioFrames = if (hasTag && totalFrames > 0) totalFrames - 1 else totalFrames

        return Mp3FrameHeaderInfo(
            bitrateKbps = bitrateKbps,
            sampleRateHz = sampleRateHz,
            isMono = (chMode == 3),
            hasInfoOrXingTag = hasTag,
            tagLabel = tagLabel,
            hasLameTag = hasLameTag,
            lameDelaySamples = lameDelay,
            lamePaddingSamples = lamePadding,
            audioFrameCount = audioFrames
        )
    }

    private fun countMpegFrames(bytes: ByteArray, startOffset: Int): Int {
        val bitrateTableMpeg2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
        val bitrateTableMpeg1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        var pos = startOffset
        var count = 0
        while (pos + 4 <= bytes.size) {
            val b0 = bytes[pos].toInt() and 0xFF
            val b1 = bytes[pos + 1].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) break
            val versionBits = (b1 ushr 3) and 0x03
            val layerBits = (b1 ushr 1) and 0x03
            if (layerBits != 1) break
            val b2 = bytes[pos + 2].toInt() and 0xFF
            val brIdx = (b2 ushr 4) and 0x0F
            val srIdx = (b2 ushr 2) and 0x03
            val pad = (b2 ushr 1) and 0x01
            val brKbps = if (versionBits == 3) bitrateTableMpeg1[brIdx] else bitrateTableMpeg2[brIdx]
            val sr = when (versionBits) {
                0 -> intArrayOf(11_025, 12_000, 8_000, 0)[srIdx]
                2 -> intArrayOf(22_050, 24_000, 16_000, 0)[srIdx]
                3 -> intArrayOf(44_100, 48_000, 32_000, 0)[srIdx]
                else -> 0
            }
            if (brKbps <= 0 || sr <= 0) break
            val coeff = if (versionBits == 3) 144 else 72
            val frameBytes = (coeff * brKbps * 1000) / sr + pad
            if (frameBytes <= 4 || pos + frameBytes > bytes.size) break
            count++
            pos += frameBytes
        }
        return count
    }

    private fun readIntBigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun packRgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun generateMarkerBurstPcm(
        sampleRateHz: Int,
        totalSamples: Int,
        windowsMs: List<Pair<Long, Long>>
    ): ShortArray {
        val freqs = doubleArrayOf(440.0, 880.0, 523.25)
        val out = ShortArray(totalSamples)
        for (i in 0 until totalSamples) {
            val ms = (i.toLong() * 1_000L) / sampleRateHz
            val idx = windowsMs.indexOfFirst { (s, e) -> ms in s until e }
            if (idx >= 0) {
                val tSec = i.toDouble() / sampleRateHz.toDouble()
                val v = sin(2.0 * PI * freqs[idx % freqs.size] * tSec) * 16_000.0
                out[i] = v.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return out
    }

    private fun sampleCenterAverageRgb(bmp: Bitmap): IntArray {
        val x0 = bmp.width / 4
        val x1 = maxOf(x0 + 1, (bmp.width * 3) / 4)
        val y0 = bmp.height / 4
        val y1 = maxOf(y0 + 1, (bmp.height * 3) / 4)
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0L
        for (iy in 0 until 5) {
            val y = y0 + ((y1 - y0) * iy) / 4
            for (ix in 0 until 5) {
                val x = x0 + ((x1 - x0) * ix) / 4
                val p = bmp.getPixel(x, y)
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
                count++
            }
        }
        return intArrayOf((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt())
    }

    private fun classifyMarkerColor(r: Int, g: Int, b: Int): Int = when {
        r >= 150 && r > g + 70 && r > b + 70 -> 0
        g >= 150 && g > r + 70 && g > b + 70 -> 1
        b >= 150 && b > r + 70 && b > g + 70 -> 2
        else -> -1
    }

    private data class DecodedAudioBuckets(
        val sampleRateHz: Int,
        val totalDecodedSamples: Long,
        val bucketMs: Long,
        val bucketRms: DoubleArray
    )

    private data class AudioCluster(
        val startMs: Long,
        val endMs: Long,
        val centerMs: Long
    )

    private fun findActiveAudioClusters(
        bucketRms: DoubleArray,
        bucketMs: Long,
        rmsThreshold: Double
    ): List<AudioCluster> {
        val out = mutableListOf<AudioCluster>()
        var startIdx = -1
        for (i in bucketRms.indices) {
            val active = bucketRms[i] >= rmsThreshold
            if (active && startIdx < 0) {
                startIdx = i
            } else if (!active && startIdx >= 0) {
                val sMs = startIdx * bucketMs
                val eMs = i * bucketMs
                out.add(AudioCluster(sMs, eMs, (sMs + eMs) / 2L))
                startIdx = -1
            }
        }
        if (startIdx >= 0) {
            val sMs = startIdx * bucketMs
            val eMs = bucketRms.size * bucketMs
            out.add(AudioCluster(sMs, eMs, (sMs + eMs) / 2L))
        }
        return out
    }

    private fun decodeAudioTrackToPcmBuckets(file: File, bucketMs: Long): DecodedAudioBuckets {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            val fmt = trackFormat ?: throw AssertionError("No audio track found in ${file.name}")
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: throw AssertionError("Missing audio MIME")
            extractor.selectTrack(audioTrackIndex)
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            var actualSampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                16_000
            }
            var actualChannels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            val sqSums = HashMap<Int, Double>()
            val counts = HashMap<Int, Int>()
            var maxBucket = -1
            var totalDecodedSamples = 0L
            var inputEos = false
            var outputEos = false
            var stallCount = 0

            while (!outputEos) {
                var progressed = false
                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        progressed = true
                        val inBuf = codec.getInputBuffer(inIdx)
                            ?: throw AssertionError("Audio decoder returned null input buffer")
                        inBuf.clear()
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            val pts = maxOf(0L, extractor.sampleTime)
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            actualSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            actualChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        progressed = true
                        try {
                            if (info.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)
                                    ?: throw AssertionError("Audio decoder returned null output buffer")
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                val shortBuf = outBuf.asShortBuffer()
                                val sampleFrames = shortBuf.remaining() / maxOf(1, actualChannels)
                                val basePtsUs = if (info.presentationTimeUs >= 0L) {
                                    info.presentationTimeUs
                                } else {
                                    (totalDecodedSamples * 1_000_000L) / actualSampleRate
                                }
                                for (f in 0 until sampleFrames) {
                                    var chSum = 0.0
                                    for (ch in 0 until actualChannels) {
                                        chSum += shortBuf.get().toDouble()
                                    }
                                    val s = chSum / actualChannels
                                    val framePtsUs = basePtsUs + (f.toLong() * 1_000_000L) / actualSampleRate
                                    val bucketIdx = ((framePtsUs / 1_000L) / bucketMs).toInt()
                                    if (bucketIdx >= 0) {
                                        sqSums[bucketIdx] = (sqSums[bucketIdx] ?: 0.0) + s * s
                                        counts[bucketIdx] = (counts[bucketIdx] ?: 0) + 1
                                        if (bucketIdx > maxBucket) maxBucket = bucketIdx
                                    }
                                }
                                totalDecodedSamples += sampleFrames
                            }
                        } finally {
                            codec.releaseOutputBuffer(outIdx, false)
                        }
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                    }
                }

                if (progressed) {
                    stallCount = 0
                } else {
                    stallCount++
                    assertTrue(stallCount < 500, "Audio decoder stalled decoding ${file.name}")
                }
            }

            val rms = DoubleArray(maxOf(0, maxBucket + 1)) { idx ->
                val c = counts[idx] ?: 0
                if (c > 0) sqrt((sqSums[idx] ?: 0.0) / c) else 0.0
            }
            return DecodedAudioBuckets(
                sampleRateHz = actualSampleRate,
                totalDecodedSamples = totalDecodedSamples,
                bucketMs = bucketMs,
                bucketRms = rms
            )
        } finally {
            if (codec != null) {
                try { codec.stop() } catch (_: Throwable) {}
                try { codec.release() } catch (_: Throwable) {}
            }
            extractor.release()
        }
    }

    private data class Mp3ExtractorInspection(
        val sampleRate: Int,
        val channelCount: Int,
        val durationUs: Long,
        val sampleCount: Int,
        val seekSucceeded: Boolean
    )

    private fun inspectMp3WithExtractor(file: File): Mp3ExtractorInspection {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            assertEquals(1, extractor.trackCount, "Expected 1 audio/mpeg track in MP3")
            val fmt = extractor.getTrackFormat(0)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
            assertEquals(MediaFormat.MIMETYPE_AUDIO_MPEG, mime, "Expected audio/mpeg MIME")

            val track = readTrackSamples(extractor, 0)
            extractor.selectTrack(0)
            extractor.seekTo(1_250_000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val seekPts = extractor.sampleTime
            val seekOk = seekPts >= 0L && extractor.advance()

            return Mp3ExtractorInspection(
                sampleRate = track.sampleRate,
                channelCount = track.channelCount,
                durationUs = track.durationUs,
                sampleCount = track.sampleCount,
                seekSucceeded = seekOk
            )
        } finally {
            extractor.release()
        }
    }

    private fun assertTrue(condition: Boolean, message: String) {
        if (!condition) throw AssertionError(message)
    }

    private fun assertEquals(expected: Any?, actual: Any?, message: String) {
        if (expected != actual) {
            throw AssertionError("$message (expected=$expected, actual=$actual)")
        }
    }
}
