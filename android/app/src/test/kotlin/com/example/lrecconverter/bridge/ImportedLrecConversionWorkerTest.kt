package com.example.lrecconverter.bridge

import com.example.lrecconverter.engine.CandidateBlockDecoder
import com.example.lrecconverter.engine.CandidateBlockMetadata
import com.example.lrecconverter.engine.TrueSpeechDecodeException
import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal
import com.example.lrecconverter.importing.LrecContentInspector
import com.example.lrecconverter.importing.LrecInspectionSnapshot
import com.example.lrecconverter.importing.SourceOpener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

class ImportedLrecConversionWorkerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeSourceOpener(
        private val payloads: Map<String, ByteArray>,
    ) : SourceOpener {
        override fun openInputStream(sourceRef: String): InputStream =
            ByteArrayInputStream(payloads.getValue(sourceRef))

        override fun contains(sourceRef: String): Boolean = payloads.containsKey(sourceRef)
        override fun release(sourceRef: String): Boolean = false
    }

    private class RecordingMp4Encoder(
        val file: File,
        val includeAudio: Boolean,
    ) : Mp4MuxerEncoderPort {
        val events = mutableListOf<String>()
        val videoPtsUs = mutableListOf<Long>()
        val audioPtsUs = mutableListOf<Long>()
        var totalAudioSamples = 0L
        var finishedEndPtsUs: Long? = null
        var closed = false

        override fun writeVideoFrameArgb(argb: IntArray, width: Int, height: Int, ptsUs: Long) {
            events.add("V:$ptsUs")
            videoPtsUs.add(ptsUs)
        }

        override fun writeAudioPcm16(pcmMono: ShortArray, offset: Int, length: Int, ptsUs: Long) {
            events.add("A:$ptsUs")
            audioPtsUs.add(ptsUs)
            totalAudioSamples += length
        }

        override fun finish(endPtsUs: Long) {
            finishedEndPtsUs = endPtsUs
            file.writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18))
        }

        override fun close() {
            closed = true
        }
    }

    private class RecordingMp3Encoder(
        val file: File,
    ) : Mp3AudioEncoderPort {
        val chunks = mutableListOf<ShortArray>()
        var finished = false
        var closed = false

        override fun writeMonoPcm16(samples: ShortArray) {
            chunks.add(samples.copyOf())
        }

        override fun finish() {
            finished = true
            file.writeBytes(byteArrayOf(0x49, 0x44, 0x33))
        }

        override fun close() {
            closed = true
        }
    }

    private class RecordingCallbacks : WorkerCallbacks {
        var runningCount = 0
        var commitAcquireCount = 0
        var allowCommit = true
        var succeeded: AttemptResult? = null
        var failed: AttemptError? = null
        var cancelledCount = 0
        val progressStages = mutableListOf<String>()

        override fun onRunning(stage: String, progress: Int?) {
            runningCount++
            progressStages.add(stage)
        }

        override fun onProgress(stage: String, progress: Int?) {
            progressStages.add(stage)
        }

        override fun tryAcquireCommit(): Boolean {
            commitAcquireCount++
            return allowCommit
        }

        override fun onSucceeded(result: AttemptResult) {
            succeeded = result
        }

        override fun onFailed(error: AttemptError) {
            failed = error
        }

        override fun onCancelled() {
            cancelledCount++
        }
    }

    private fun testAttempt(sourceRef: String, format: String): AttemptSnapshot =
        AttemptSnapshot(
            jobId = "job_1",
            attemptId = "att_1",
            sourceRef = sourceRef,
            destinationRef = "dest_1",
            format = format,
            state = AttemptState.QUEUED,
            stage = "queued",
            revision = 1L,
            progress = 0,
            result = null,
            error = null,
        )

    @Test
    fun mp4InterleavesDualPassesPropagatesAudioPtsAndPublishesOutHex() {
        val hostRoot = tempFolder.newFolder("hostRoot")
        var createdMp4: RecordingMp4Encoder? = null

        val sourceRef = "src_synthetic_av"
        val opener = FakeSourceOpener(mapOf(sourceRef to byteArrayOf(1, 2, 3, 4)))
        val inspector = LrecContentInspector { _, _ ->
            LrecInspectionSnapshot(
                productName = "Synthetic",
                productVersion = "1.0",
                estimatedDurationMs = 300L,
                minTimestampMs = 1000L,
                maxTimestampMs = 1300L,
                screenWidth = 4,
                screenHeight = 4,
                hasScreenTrack = true,
                hasAudioCandidateTrack = true,
                totalPackets = 10,
                totalBytesRead = 4L,
            )
        }

        // Duplicate frame timestamp (1050, 1050) handled deterministically (+1 us).
        val videoTimestamps = listOf(950L, 1050L, 1050L, 1200L)
        val audioBlocks = 10 // 10 * 30ms = 300ms

        val ports = object : CodecPortFactory {
            override fun createScreenDecoder() = ScreenStreamDecoderPort { _, cancelCheck, sink ->
                videoTimestamps.forEachIndexed { idx, ts ->
                    if (cancelCheck()) return@ScreenStreamDecoderPort
                    sink.onFrame(idx, ts, idx == 0) { target -> target.fill(idx + 1) }
                }
            }

            override fun createAudioTimelineStreamer() = AudioTimelineStreamPort { _, anchor, decoder, cancelCheck, onChunk ->
                assertEquals(1000L, anchor.originMs)
                for (b in 0 until audioBlocks) {
                    if (cancelCheck()) return@AudioTimelineStreamPort
                    val pcm = decoder.decodeBlock(
                        ByteArray(32),
                        CandidateBlockMetadata(0L, anchor.originMs + b * 30L, b, 0L),
                    )
                    onChunk(AudioPcmChunk(startSample = b * 240L, samples = pcm, isSilence = false))
                }
            }

            override fun createTrueSpeechDecoder() = object : CandidateBlockDecoder {
                override fun decodeBlock(block: ByteArray, metadata: CandidateBlockMetadata) = ShortArray(240) { 10 }
                override fun close() {}
            }

            override fun createMp4Encoder(
                outputFile: File,
                width: Int,
                height: Int,
                includeAudio: Boolean,
                audioSampleRateHz: Int,
                cancellationSignal: EncodingCancellationSignal,
            ) = RecordingMp4Encoder(outputFile, includeAudio).also { createdMp4 = it }

            override fun createMp3Encoder(
                outputFile: File,
                inputSampleRateHz: Int,
                bitrateKbps: Int,
                cancellationSignal: EncodingCancellationSignal,
            ) = RecordingMp3Encoder(outputFile)
        }

        val worker = ImportedLrecConversionWorker(
            sourceOpener = opener,
            inspector = inspector,
            codecPorts = ports,
            outputPublisher = PrivateOutputPublisher(hostRoot),
        )

        val callbacks = RecordingCallbacks()
        worker.execute(
            attempt = testAttempt(sourceRef, "mp4"),
            cancellationSignal = EncodingCancellationSignal(),
            callbacks = callbacks,
        )

        val result = callbacks.succeeded
        assertNotNull(result)
        assertEquals("mp4", result!!.format)
        assertEquals(300L, result.durationMs)
        assertTrue(result.outputRef.matches(Regex("^out_[0-9a-f]{32}$")))
        assertTrue(File(hostRoot, "out/${result.outputRef}.mp4").exists())
        assertEquals(0, File(hostRoot, "tmp").listFiles()?.size ?: 0)

        val mp4 = createdMp4!!
        assertTrue(mp4.closed)
        assertEquals(listOf(0L, 50_000L, 50_001L, 200_000L), mp4.videoPtsUs)
        assertEquals(0L, mp4.audioPtsUs.first())
        assertEquals(2400L, mp4.totalAudioSamples)
        assertEquals(300_000L, mp4.finishedEndPtsUs)
    }

    @Test
    fun rejectsRegressingVideoTimestampInsteadOfClamping() {
        val hostRoot = tempFolder.newFolder("hostRootRegress")
        val sourceRef = "src_regress"
        val opener = FakeSourceOpener(mapOf(sourceRef to byteArrayOf(1, 2)))
        val inspector = LrecContentInspector { _, _ ->
            LrecInspectionSnapshot("S", "1", 200L, 0L, 200L, 4, 4, true, false, 4, 2L)
        }

        val ports = object : CodecPortFactory {
            override fun createScreenDecoder() = ScreenStreamDecoderPort { _, _, sink ->
                sink.onFrame(0, 100L, true) { it.fill(1) }
                sink.onFrame(1, 50L, false) { it.fill(2) } // Regression!
            }
            override fun createAudioTimelineStreamer() = AudioTimelineStreamPort { _, _, _, _, _ -> }
            override fun createTrueSpeechDecoder() = object : CandidateBlockDecoder {
                override fun decodeBlock(block: ByteArray, metadata: CandidateBlockMetadata) = ShortArray(240)
                override fun close() {}
            }
            override fun createMp4Encoder(
                outputFile: File,
                width: Int,
                height: Int,
                includeAudio: Boolean,
                audioSampleRateHz: Int,
                cancellationSignal: EncodingCancellationSignal,
            ) = RecordingMp4Encoder(outputFile, includeAudio)
            override fun createMp3Encoder(
                outputFile: File,
                inputSampleRateHz: Int,
                bitrateKbps: Int,
                cancellationSignal: EncodingCancellationSignal,
            ) = RecordingMp3Encoder(outputFile)
        }

        val worker = ImportedLrecConversionWorker(opener, inspector, ports, PrivateOutputPublisher(hostRoot))
        val callbacks = RecordingCallbacks()
        worker.execute(testAttempt(sourceRef, "mp4"), EncodingCancellationSignal(), callbacks)

        assertNotNull(callbacks.failed)
        assertEquals("NON_MONOTONIC_TIMESTAMP", callbacks.failed!!.code)
        assertEquals(0, File(hostRoot, "tmp").listFiles()?.size ?: 0)
        assertEquals(0, File(hostRoot, "out").listFiles()?.size ?: 0)
    }

    @Test
    fun distinguishesMissingAudioTrackFromTrueSpeechDecodeFailure() {
        val hostRoot = tempFolder.newFolder("hostRootTrack")
        val sourceRef = "src_no_audio"
        val opener = FakeSourceOpener(mapOf(sourceRef to byteArrayOf(1, 2)))
        val noAudioInspector = LrecContentInspector { _, _ ->
            LrecInspectionSnapshot("S", "1", 100L, 0L, 100L, 8, 8, true, false, 2, 2L)
        }

        val dummyPorts = object : CodecPortFactory {
            override fun createScreenDecoder() = ScreenStreamDecoderPort { _, _, _ -> }
            override fun createAudioTimelineStreamer() = AudioTimelineStreamPort { _, _, _, _, _ -> }
            override fun createTrueSpeechDecoder() = object : CandidateBlockDecoder {
                override fun decodeBlock(block: ByteArray, metadata: CandidateBlockMetadata): ShortArray =
                    throw TrueSpeechDecodeException("CORRUPT_BLOCK", "Bad TrueSpeech block")
                override fun close() {}
            }
            override fun createMp4Encoder(
                outputFile: File,
                width: Int,
                height: Int,
                includeAudio: Boolean,
                audioSampleRateHz: Int,
                cancellationSignal: EncodingCancellationSignal,
            ) = RecordingMp4Encoder(outputFile, includeAudio)
            override fun createMp3Encoder(
                outputFile: File,
                inputSampleRateHz: Int,
                bitrateKbps: Int,
                cancellationSignal: EncodingCancellationSignal,
            ) = RecordingMp3Encoder(outputFile)
        }

        val mp3Worker = ImportedLrecConversionWorker(opener, noAudioInspector, dummyPorts, PrivateOutputPublisher(hostRoot))
        val cb1 = RecordingCallbacks()
        mp3Worker.execute(testAttempt(sourceRef, "mp3"), EncodingCancellationSignal(), cb1)
        assertEquals("MISSING_AUDIO_TRACK", cb1.failed?.code)
        assertEquals(0, cb1.commitAcquireCount)

        val withAudioInspector = LrecContentInspector { _, _ ->
            LrecInspectionSnapshot("S", "1", 100L, 0L, 100L, 8, 8, true, true, 3, 2L)
        }
        val throwingAudioPorts = object : CodecPortFactory by dummyPorts {
            override fun createAudioTimelineStreamer() = AudioTimelineStreamPort { _, _, decoder, _, onChunk ->
                val pcm = decoder.decodeBlock(ByteArray(32), CandidateBlockMetadata(0L, 0L, 0, 0L))
                onChunk(AudioPcmChunk(0L, pcm, false))
            }
        }
        val mp3FailWorker = ImportedLrecConversionWorker(opener, withAudioInspector, throwingAudioPorts, PrivateOutputPublisher(hostRoot))
        val cb2 = RecordingCallbacks()
        mp3FailWorker.execute(testAttempt(sourceRef, "mp3"), EncodingCancellationSignal(), cb2)
        assertEquals("AUDIO_DECODE_FAILED", cb2.failed?.code)
        assertEquals(0, File(hostRoot, "tmp").listFiles()?.size ?: 0)
    }

    @Test
    fun cancellationStopsProducersDeletesTempFileAndNeverCommits() {
        val hostRoot = tempFolder.newFolder("hostRootCancel")
        val sourceRef = "src_cancel"
        val opener = FakeSourceOpener(mapOf(sourceRef to byteArrayOf(1, 2)))
        val inspector = LrecContentInspector { _, _ ->
            LrecInspectionSnapshot("S", "1", 5000L, 0L, 5000L, 4, 4, true, true, 100, 2L)
        }

        val cancelSignal = EncodingCancellationSignal()
        val decoderClosed = AtomicBoolean(false)

        val ports = object : CodecPortFactory {
            override fun createScreenDecoder() = ScreenStreamDecoderPort { _, cancelCheck, sink ->
                for (i in 0 until 500) {
                    if (cancelCheck()) return@ScreenStreamDecoderPort
                    sink.onFrame(i, i * 20L, i == 0) { it.fill(i) }
                    if (i == 3) cancelSignal.cancel()
                }
            }
            override fun createAudioTimelineStreamer() = AudioTimelineStreamPort { _, _, decoder, cancelCheck, onChunk ->
                for (i in 0 until 500) {
                    if (cancelCheck()) return@AudioTimelineStreamPort
                    val pcm = decoder.decodeBlock(ByteArray(32), CandidateBlockMetadata(0L, i * 30L, i, 0L))
                    onChunk(AudioPcmChunk(i * 240L, pcm, false))
                }
            }
            override fun createTrueSpeechDecoder() = object : CandidateBlockDecoder {
                override fun decodeBlock(block: ByteArray, metadata: CandidateBlockMetadata) = ShortArray(240)
                override fun close() {
                    decoderClosed.set(true)
                }
            }
            override fun createMp4Encoder(
                outputFile: File,
                width: Int,
                height: Int,
                includeAudio: Boolean,
                audioSampleRateHz: Int,
                cancellationSignal: EncodingCancellationSignal,
            ) = RecordingMp4Encoder(outputFile, includeAudio)
            override fun createMp3Encoder(
                outputFile: File,
                inputSampleRateHz: Int,
                bitrateKbps: Int,
                cancellationSignal: EncodingCancellationSignal,
            ) = RecordingMp3Encoder(outputFile)
        }

        val worker = ImportedLrecConversionWorker(opener, inspector, ports, PrivateOutputPublisher(hostRoot))
        val callbacks = RecordingCallbacks()
        worker.execute(testAttempt(sourceRef, "mp4"), cancelSignal, callbacks)

        assertEquals(1, callbacks.cancelledCount)
        assertEquals(0, callbacks.commitAcquireCount)
        assertTrue(decoderClosed.get())
        assertEquals(0, File(hostRoot, "tmp").listFiles()?.size ?: 0)
        assertEquals(0, File(hostRoot, "out").listFiles()?.size ?: 0)
    }
}
