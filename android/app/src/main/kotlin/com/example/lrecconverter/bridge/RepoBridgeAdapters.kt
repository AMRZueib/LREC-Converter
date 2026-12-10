package com.example.lrecconverter.bridge

import com.example.lrecconverter.engine.AudioTimestampAnchor
import com.example.lrecconverter.engine.AudioOverlapPolicy
import com.example.lrecconverter.engine.CandidateBlockDecoder
import com.example.lrecconverter.engine.FfmpegTrueSpeechDecoder
import com.example.lrecconverter.engine.LrecAudioTimeline
import com.example.lrecconverter.engine.LrecAudioTimelineConfig
import com.example.lrecconverter.engine.LrecDecoderLimits
import com.example.lrecconverter.engine.LrecInspector
import com.example.lrecconverter.engine.LrecPacketReader
import com.example.lrecconverter.engine.LrecScreenCanvasView
import com.example.lrecconverter.engine.LrecScreenDecoder
import com.example.lrecconverter.engine.LrecTimelineClock
import com.example.lrecconverter.engine.encoding.EncodingCancellationSignal
import com.example.lrecconverter.engine.encoding.Mp3EncodingConfig
import com.example.lrecconverter.engine.encoding.Mp3StreamEncoder
import com.example.lrecconverter.engine.encoding.Mp4EncodingConfig
import com.example.lrecconverter.engine.encoding.Mp4StreamEncoder
import com.example.lrecconverter.importing.LrecContentInspector
import com.example.lrecconverter.importing.LrecInspectionSnapshot
import java.io.File
import java.io.InputStream

class RepoLrecContentInspector : LrecContentInspector {
    override fun inspect(
        input: InputStream,
        cancellationCheck: () -> Boolean,
    ): LrecInspectionSnapshot {
        val result = LrecInspector().inspect(input, cancellationCheck)
        return LrecInspectionSnapshot(
            productName = result.productName,
            productVersion = result.productVersion,
            estimatedDurationMs = result.estimatedDurationMs,
            minTimestampMs = result.minTimestampMs,
            maxTimestampMs = result.maxTimestampMs,
            screenWidth = result.screenWidth,
            screenHeight = result.screenHeight,
            hasScreenTrack = result.hasScreenTrack,
            hasAudioCandidateTrack = result.hasAudioCandidateTrack,
            totalPackets = result.totalPackets,
            totalBytesRead = result.totalBytesRead,
            latestPacketIsMedia = result.latestPacketIsMedia,
        )
    }
}

class RepoCodecPortFactory(
    private val limits: LrecDecoderLimits = LrecDecoderLimits(),
) : CodecPortFactory {

    override fun createScreenDecoder(): ScreenStreamDecoderPort =
        ScreenStreamDecoderPort { input, cancellationCheck, sink ->
            LrecScreenDecoder().decodeScreen(input, cancellationCheck) {
                    frameIndex: Int,
                    timestampMs: Long,
                    isInitialFrame: Boolean,
                    canvas: LrecScreenCanvasView ->
                sink.onFrame(frameIndex, timestampMs, isInitialFrame) { targetArgb ->
                    canvas.copyArgbInto(targetArgb)
                }
            }
        }

    override fun createAudioTimelineStreamer(): AudioTimelineStreamPort =
        AudioTimelineStreamPort { input, anchor, decoder, cancellationCheck, onChunk ->
            val reader = LrecPacketReader(input, limits, cancellationCheck)
            val packets = generateSequence {
                if (cancellationCheck()) null else reader.nextPacket()
            }
            val config = LrecAudioTimelineConfig(
                clock = LrecTimelineClock(anchor.originMs),
                timestampAnchor = AudioTimestampAnchor.START_OF_CANDIDATE,
                recordingEndMs = null, // Do not pass raw container end; avoids throwing if audio extends past it.
                overlapPolicy = AudioOverlapPolicy.TRIM_LATER,
            )
            LrecAudioTimeline.stream(
                packets = packets,
                config = config,
                decoder = decoder,
                isCancelled = cancellationCheck,
            ) { chunk ->
                onChunk(
                    AudioPcmChunk(
                        startSample = chunk.startSample,
                        samples = chunk.samples,
                        isSilence = chunk.isSilence,
                    ),
                )
            }
        }

    override fun createTrueSpeechDecoder(): CandidateBlockDecoder =
        FfmpegTrueSpeechDecoder()

    override fun createMp4Encoder(
        outputFile: File,
        width: Int,
        height: Int,
        includeAudio: Boolean,
        audioSampleRateHz: Int,
        cancellationSignal: EncodingCancellationSignal,
    ): Mp4MuxerEncoderPort {
        val upsampler = if (includeAudio && audioSampleRateHz == LrecMp4PcmUpsampler.INPUT_SAMPLE_RATE_HZ) {
            LrecMp4PcmUpsampler()
        } else {
            null
        }
        val encoder = Mp4StreamEncoder(
            outputFile = outputFile,
            config = Mp4EncodingConfig(
                width = width,
                height = height,
                includeAudio = includeAudio,
                audioSampleRateHz = if (upsampler == null) {
                    audioSampleRateHz
                } else {
                    LrecMp4PcmUpsampler.OUTPUT_SAMPLE_RATE_HZ
                },
            ),
            cancellationSignal = cancellationSignal,
        )
        return object : Mp4MuxerEncoderPort {
            override fun writeVideoFrameArgb(argb: IntArray, width: Int, height: Int, ptsUs: Long) {
                encoder.writeVideoFrameArgb(argb, width, height, ptsUs)
            }

            override fun writeAudioPcm16(pcmMono: ShortArray, offset: Int, length: Int, ptsUs: Long) {
                if (upsampler == null) {
                    encoder.writeAudioPcm16(pcmMono, offset, length, ptsUs)
                } else {
                    val resampled = upsampler.upsample(pcmMono, offset, length, ptsUs)
                    encoder.writeAudioPcm16(resampled, 0, resampled.size, ptsUs)
                }
            }

            override fun finish(endPtsUs: Long) {
                encoder.finish(endPtsUs)
            }

            override fun close() {
                encoder.close()
            }
        }
    }

    override fun createMp3Encoder(
        outputFile: File,
        inputSampleRateHz: Int,
        bitrateKbps: Int,
        cancellationSignal: EncodingCancellationSignal,
    ): Mp3AudioEncoderPort {
        val encoder = Mp3StreamEncoder(
            outputFile = outputFile,
            config = Mp3EncodingConfig(
                inputSampleRateHz = inputSampleRateHz,
                bitrateKbps = bitrateKbps,
            ),
            cancellationSignal = cancellationSignal,
        )
        return object : Mp3AudioEncoderPort {
            override fun writeMonoPcm16(samples: ShortArray) {
                encoder.writeMonoPcm16(samples)
            }

            override fun finish() {
                encoder.finish()
            }

            override fun close() {
                encoder.close()
            }
        }
    }
}
