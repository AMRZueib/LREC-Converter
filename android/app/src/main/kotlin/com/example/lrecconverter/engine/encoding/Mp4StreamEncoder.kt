package com.example.lrecconverter.engine.encoding

import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Configuration for synchronous streaming MP4 (H.264 + optional AAC-LC) encoding.
 *
 * @property includeAudio Whether to encode and mux an AAC-LC audio track. Callers MUST set
 * `includeAudio = false` whenever audio absence is already known up front (such as video-only
 * streams, especially long recordings) so [MediaMuxer] can start immediately without buffering
 * video frames waiting for audio format negotiation. When `includeAudio = true` and no PCM is
 * submitted, only short clips fitting within [maxPreStartBufferedSamples] and
 * [maxPreStartBufferedBytes] can fall back to omitting the audio track at [Mp4StreamEncoder.finish].
 */
data class Mp4EncodingConfig(
    val width: Int,
    val height: Int,
    val videoBitrate: Int = 1_500_000,
    val frameRate: Int = 30,
    val iFrameIntervalSeconds: Int = 1,
    val includeAudio: Boolean = true,
    val audioSampleRateHz: Int = 44_100,
    val audioBitrate: Int = 64_000,
    val dequeueTimeoutUs: Long = 10_000L,
    val maxStallIterations: Int = 500,
    val maxPreStartBufferedSamples: Int = 64,
    val maxPreStartBufferedBytes: Int = 4 * 1024 * 1024
)

/**
 * Result metadata emitted when an MP4 stream finishes cleanly.
 *
 * Note on AAC codec padding: MediaCodec AAC-LC encodes fixed 1024-sample frames and typically
 * inserts encoder priming delay plus trailing zero-padding to complete the final frame.
 * Therefore `audioSamplesMuxed * 1024` (and decoded AAC PCM sample count / track duration) can
 * exceed [audioSamplesSubmitted] by the encoder priming delay and final-frame padding, which is
 * measured directly by decoding the muxed AAC track and comparing decoded sample count against
 * [audioSamplesSubmitted].
 */
data class Mp4EncodingResult(
    val outputFile: File,
    val requestedWidth: Int,
    val requestedHeight: Int,
    val encodedWidth: Int,
    val encodedHeight: Int,
    val videoFrameCount: Int,
    val videoSamplesMuxed: Int,
    val hasAudioTrack: Boolean,
    val audioSamplesSubmitted: Long,
    val audioSamplesMuxed: Int,
    val lastVideoPtsUs: Long,
    val lastAudioPtsUs: Long,
    val recordingEndPtsUs: Long
)

/**
 * Lean synchronous streaming MP4 encoder using Android [MediaCodec] (H.264 AVC + optional AAC-LC)
 * and [MediaMuxer].
 *
 * Key guarantees:
 * - Preserves odd or unaligned input dimensions (within bounded max dimensions) by padding
 *   right/bottom edges with black without stretching.
 * - Uses [MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible] with [MediaCodec.getInputImage]
 *   and honors Y/U/V plane row strides and pixel strides.
 * - Negotiates [MediaMuxer] tracks with a strictly bounded pre-start buffer (no unbounded queue).
 *   Callers must pass `includeAudio = false` when audio absence is known up front; the zero-PCM
 *   omission fallback when `includeAudio = true` is strictly for short clips within the pre-start buffer.
 * - Rejects overlapping audio PCM chunks using sample duration and validates [finish] against
 *   both last video PTS and submitted audio PCM extent, writing an explicit [MediaMuxer] empty EOS
 *   marker so held last video frames preserve [Mp4EncodingResult.recordingEndPtsUs].
 * - Skips [MediaCodec.BUFFER_FLAG_CODEC_CONFIG] buffers, drains through EOS with finite stall checks,
 *   verifies zero-based monotonic PTS, checks cooperative cancellation in long loops, and guarantees
 *   codec/muxer cleanup and exclusive output deletion on error/cancellation or un-finished [close].
 */
class Mp4StreamEncoder(
    private val outputFile: File,
    private val config: Mp4EncodingConfig,
    private val cancellationSignal: EncodingCancellationSignal = EncodingCancellationSignal()
) : AutoCloseable {

    private data class PendingMuxSample(
        val isVideo: Boolean,
        val data: ByteArray,
        val flags: Int,
        val presentationTimeUs: Long
    )

    private enum class State {
        OPEN,
        FINISHED,
        CLOSED
    }

    private var state: State = State.OPEN
    private var createdOutputExclusively: Boolean = false

    private val alignedWidth: Int
    private val alignedHeight: Int

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null

    private var videoOutputFormat: MediaFormat? = null
    private var audioOutputFormat: MediaFormat? = null
    private var videoTrackIndex: Int = -1
    private var audioTrackIndex: Int = -1
    private var muxerStarted: Boolean = false
    private var muxerStopped: Boolean = false
    private var audioMarkedUnavailable: Boolean = false

    private val pendingSamples = ArrayDeque<PendingMuxSample>()
    private var pendingBytes: Int = 0

    private var videoFramesSubmitted: Int = 0
    private var lastVideoInputPtsUs: Long = -1L
    private var audioSamplesSubmitted: Long = 0L
    private var lastAudioInputPtsUs: Long = -1L
    private var lastAudioSubmittedEndPtsUs: Long = -1L

    private var videoSamplesMuxed: Int = 0
    private var audioSamplesMuxed: Int = 0
    private var lastVideoMuxedPtsUs: Long = -1L
    private var lastAudioMuxedPtsUs: Long = -1L

    private var videoEosReached: Boolean = false
    private var audioEosReached: Boolean = false

    private val videoBufferInfo = MediaCodec.BufferInfo()
    private val audioBufferInfo = MediaCodec.BufferInfo()

    private val yRowScratch: ByteArray
    private val uRowScratch: ByteArray
    private val vRowScratch: ByteArray

    init {
        validateConfig(config)
        cancellationSignal.throwIfCancelled()

        var initSucceeded = false
        try {
            val videoSelection = selectVideoEncoder(config.width, config.height)
            alignedWidth = videoSelection.alignedWidth
            alignedHeight = videoSelection.alignedHeight

            yRowScratch = ByteArray(alignedWidth)
            uRowScratch = ByteArray(alignedWidth / 2)
            vRowScratch = ByteArray(alignedWidth / 2)

            val audioCodecName = if (config.includeAudio) {
                selectAudioEncoder(config.audioSampleRateHz, config.audioBitrate)
            } else {
                null
            }

            // Exclusively claim the target output path before creating muxer/codecs.
            if (outputFile.exists()) {
                throw OutputFileExistsException(outputFile.absolutePath)
            }
            val parent = outputFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
                throw EncodingException("Failed to create parent directory: ${parent.absolutePath}")
            }
            if (!outputFile.createNewFile()) {
                throw OutputFileExistsException(outputFile.absolutePath)
            }
            createdOutputExclusively = true

            val vFormat = MediaFormat.createVideoFormat(MIME_AVC, alignedWidth, alignedHeight).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                )
                setInteger(MediaFormat.KEY_BIT_RATE, config.videoBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, config.frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, config.iFrameIntervalSeconds)
            }

            val vCodec = MediaCodec.createByCodecName(videoSelection.codecName)
            videoEncoder = vCodec
            vCodec.configure(vFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            vCodec.start()

            if (audioCodecName != null) {
                val aFormat = MediaFormat.createAudioFormat(
                    MIME_AAC,
                    config.audioSampleRateHz,
                    AUDIO_CHANNEL_COUNT_MONO
                ).apply {
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, config.audioBitrate)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_MAX_INPUT_BYTES)
                }
                val aCodec = MediaCodec.createByCodecName(audioCodecName)
                audioEncoder = aCodec
                aCodec.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                aCodec.start()
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            initSucceeded = true
        } finally {
            if (!initSucceeded) {
                state = State.CLOSED
                cleanupAfterError()
            }
        }
    }

    /**
     * Submits one packed RGB24 frame ([width] * [height] * 3 bytes, R, G, B order) at [ptsUs].
     */
    fun writeVideoFrameRgb24(rgb: ByteArray, width: Int, height: Int, ptsUs: Long) {
        ensureOpen()
        validateVideoFrameArgs(width, height, ptsUs)
        val expectedBytes = width.toLong() * height.toLong() * 3L
        if (rgb.size.toLong() < expectedBytes) {
            throw EncodingException(
                "RGB24 buffer too small: expected at least $expectedBytes bytes, got ${rgb.size}"
            )
        }

        try {
            cancellationSignal.throwIfCancelled()
            submitVideoFrame(ptsUs) { image ->
                writeRgb24ToYuv420Image(rgb, width, height, image)
            }
        } catch (t: Throwable) {
            failAndCleanup(t)
        }
    }

    /**
     * Submits one ARGB_8888 int frame ([width] * [height] pixels, 0xAARRGGBB) at [ptsUs].
     */
    fun writeVideoFrameArgb(argb: IntArray, width: Int, height: Int, ptsUs: Long) {
        ensureOpen()
        validateVideoFrameArgs(width, height, ptsUs)
        val expectedPixels = width.toLong() * height.toLong()
        if (argb.size.toLong() < expectedPixels) {
            throw EncodingException(
                "ARGB buffer too small: expected at least $expectedPixels ints, got ${argb.size}"
            )
        }

        try {
            cancellationSignal.throwIfCancelled()
            submitVideoFrame(ptsUs) { image ->
                writeArgbToYuv420Image(argb, width, height, image)
            }
        } catch (t: Throwable) {
            failAndCleanup(t)
        }
    }

    /**
     * Submits a bounded mono 16-bit PCM chunk starting at [ptsUs].
     *
     * Overlapping or backwards chunks (where [ptsUs] precedes the end timestamp of previously
     * submitted PCM samples) are rejected.
     */
    fun writeAudioPcm16(
        pcmMono: ShortArray,
        offset: Int = 0,
        length: Int = pcmMono.size,
        ptsUs: Long
    ) {
        ensureOpen()

        val aCodec = audioEncoder
            ?: throw EncodingException("Audio track was not enabled in Mp4EncodingConfig")

        if (offset < 0 || length < 0 || offset > pcmMono.size - length) {
            throw EncodingException(
                "Invalid PCM slice: offset=$offset length=$length arraySize=${pcmMono.size}"
            )
        }
        if (ptsUs < 0L || ptsUs == Long.MAX_VALUE) {
            throw EncodingException("Audio PTS must be finite and non-negative (zero-based), got $ptsUs")
        }
        if (length == 0) {
            try {
                cancellationSignal.throwIfCancelled()
            } catch (t: Throwable) {
                failAndCleanup(t)
            }
            return
        }

        val chunkDurationUs = (length.toLong() * 1_000_000L) / config.audioSampleRateHz
        if (ptsUs > Long.MAX_VALUE - chunkDurationUs) {
            throw EncodingException("Audio PCM timestamp range overflows 64-bit microseconds")
        }
        if (audioSamplesSubmitted > 0L && ptsUs < lastAudioSubmittedEndPtsUs) {
            throw EncodingException(
                "Overlapping or non-monotonic audio PCM chunk: ptsUs=$ptsUs precedes previous extent end=$lastAudioSubmittedEndPtsUs"
            )
        }

        try {
            var consumed = 0
            while (consumed < length) {
                cancellationSignal.throwIfCancelled()
                val inputIndex = dequeueInputBufferWithDrain(aCodec, isVideo = false)
                val inputBuffer = aCodec.getInputBuffer(inputIndex)
                    ?: throw EncodingException("Audio encoder returned null input buffer")
                inputBuffer.clear()
                inputBuffer.order(ByteOrder.LITTLE_ENDIAN)

                val maxSamples = inputBuffer.remaining() / 2
                if (maxSamples <= 0) {
                    throw EncodingException("Audio encoder input buffer has zero sample capacity")
                }

                val chunkSamples = minOf(length - consumed, maxSamples)
                for (i in 0 until chunkSamples) {
                    inputBuffer.putShort(pcmMono[offset + consumed + i])
                }

                val chunkPtsUs = ptsUs + (consumed.toLong() * 1_000_000L) / config.audioSampleRateHz
                if (audioSamplesSubmitted > 0L && chunkPtsUs < lastAudioInputPtsUs) {
                    throw EncodingException(
                        "Computed audio chunk PTS went backwards: previous=$lastAudioInputPtsUs current=$chunkPtsUs"
                    )
                }

                aCodec.queueInputBuffer(inputIndex, 0, chunkSamples * 2, chunkPtsUs, 0)
                lastAudioInputPtsUs = chunkPtsUs
                consumed += chunkSamples
                audioSamplesSubmitted += chunkSamples
                lastAudioSubmittedEndPtsUs =
                    ptsUs + (consumed.toLong() * 1_000_000L) / config.audioSampleRateHz

                tryStartMuxer()
                drainBothEncoders()
            }
        } catch (t: Throwable) {
            failAndCleanup(t)
        }
    }

    /**
     * Signals EOS on active encoders with explicit [recordingEndPtsUs], drains all remaining output,
     * writes an explicit empty video EOS duration marker to [MediaMuxer] when [recordingEndPtsUs]
     * extends past the last muxed video frame, stops and releases the muxer/codecs, and returns
     * [Mp4EncodingResult].
     */
    fun finish(recordingEndPtsUs: Long): Mp4EncodingResult {
        ensureOpen()

        try {
            cancellationSignal.throwIfCancelled()

            if (recordingEndPtsUs < 0L || recordingEndPtsUs == Long.MAX_VALUE) {
                throw EncodingException(
                    "recordingEndPtsUs must be finite and non-negative, got $recordingEndPtsUs"
                )
            }
            if (videoFramesSubmitted <= 0) {
                throw EncodingException("Cannot finish MP4 without at least one video frame")
            }
            if (recordingEndPtsUs < lastVideoInputPtsUs) {
                throw EncodingException(
                    "recordingEndPtsUs ($recordingEndPtsUs) precedes last video PTS ($lastVideoInputPtsUs)"
                )
            }
            if (audioSamplesSubmitted > 0L && recordingEndPtsUs < lastAudioSubmittedEndPtsUs) {
                throw EncodingException(
                    "recordingEndPtsUs ($recordingEndPtsUs) precedes submitted audio PCM extent ($lastAudioSubmittedEndPtsUs)"
                )
            }

            val vCodec = videoEncoder
                ?: throw EncodingException("Video encoder is not initialized")

            val vEosIndex = dequeueInputBufferWithDrain(vCodec, isVideo = true)
            vCodec.queueInputBuffer(
                vEosIndex,
                0,
                0,
                recordingEndPtsUs,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM
            )

            val activeAudio = audioEncoder
            val expectAudioTrack = activeAudio != null && audioSamplesSubmitted > 0L
            if (activeAudio != null && expectAudioTrack) {
                val aEosIndex = dequeueInputBufferWithDrain(activeAudio, isVideo = false)
                activeAudio.queueInputBuffer(
                    aEosIndex,
                    0,
                    0,
                    recordingEndPtsUs,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                )
            } else if (activeAudio != null) {
                // Audio was requested in config, but no PCM was provided: omit AAC track cleanly.
                audioMarkedUnavailable = true
                audioOutputFormat = null
                audioEosReached = true
                releaseCodecQuietly(activeAudio)
                audioEncoder = null
                tryStartMuxer()
            } else {
                audioEosReached = true
            }

            var stallCount = 0
            var waitOnNextDrain = false
            while (!videoEosReached || !audioEosReached) {
                cancellationSignal.throwIfCancelled()
                val timeoutUs = if (waitOnNextDrain) config.dequeueTimeoutUs else 0L
                val progressed = drainBothEncoders(timeoutUs)
                if (progressed) {
                    stallCount = 0
                    waitOnNextDrain = false
                } else {
                    stallCount++
                    waitOnNextDrain = true
                    if (stallCount >= config.maxStallIterations) {
                        throw EncodingException(
                            "Encoder stalled draining EOS (videoEos=$videoEosReached, audioEos=$audioEosReached)"
                        )
                    }
                }
            }

            if (!muxerStarted) {
                throw EncodingException("MediaMuxer never started before EOS completed")
            }
            if (videoSamplesMuxed <= 0) {
                throw EncodingException("No video samples were muxed into MP4 output")
            }

            val m = muxer ?: throw EncodingException("MediaMuxer missing at finish")
            if (recordingEndPtsUs > lastVideoMuxedPtsUs && videoTrackIndex >= 0) {
                val eosBuffer = ByteBuffer.allocateDirect(1)
                val eosInfo = MediaCodec.BufferInfo().apply {
                    set(0, 0, recordingEndPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                m.writeSampleData(videoTrackIndex, eosBuffer, eosInfo)
            }
            m.stop()
            muxerStopped = true

            val result = Mp4EncodingResult(
                outputFile = outputFile,
                requestedWidth = config.width,
                requestedHeight = config.height,
                encodedWidth = alignedWidth,
                encodedHeight = alignedHeight,
                videoFrameCount = videoFramesSubmitted,
                videoSamplesMuxed = videoSamplesMuxed,
                hasAudioTrack = audioTrackIndex >= 0,
                audioSamplesSubmitted = audioSamplesSubmitted,
                audioSamplesMuxed = audioSamplesMuxed,
                lastVideoPtsUs = maxOf(0L, lastVideoMuxedPtsUs),
                lastAudioPtsUs = maxOf(0L, lastAudioMuxedPtsUs),
                recordingEndPtsUs = recordingEndPtsUs
            )

            releaseAllResources()
            state = State.FINISHED
            return result
        } catch (t: Throwable) {
            failAndCleanup(t)
        }
    }

    /**
     * Releases resources. If called before [finish] completes, treats the stream as aborted and
     * deletes the output file only if this encoder exclusively created it.
     */
    override fun close() {
        when (state) {
            State.OPEN -> {
                state = State.CLOSED
                cleanupAfterError()
            }
            State.FINISHED, State.CLOSED -> {
                releaseAllResources()
                state = State.CLOSED
            }
        }
    }

    private fun ensureOpen() {
        if (state != State.OPEN) {
            throw EncodingException("Mp4StreamEncoder is not open (state=$state)")
        }
    }

    private fun validateVideoFrameArgs(width: Int, height: Int, ptsUs: Long) {
        if (width != config.width || height != config.height) {
            throw EncodingException(
                "Frame dimensions ${width}x${height} do not match configured ${config.width}x${config.height}"
            )
        }
        if (ptsUs < 0L) {
            throw EncodingException("Video PTS must be non-negative (zero-based), got $ptsUs")
        }
        if (videoFramesSubmitted > 0 && ptsUs <= lastVideoInputPtsUs) {
            throw EncodingException(
                "Video PTS must be strictly increasing: previous=$lastVideoInputPtsUs current=$ptsUs"
            )
        }
    }

    private inline fun submitVideoFrame(ptsUs: Long, fillImage: (Image) -> Unit) {
        val vCodec = videoEncoder ?: throw EncodingException("Video encoder is not initialized")
        val inputIndex = dequeueInputBufferWithDrain(vCodec, isVideo = true)

        // Query backing buffer capacity before acquiring Image so queueInputBuffer gets a valid byte size.
        val backingCapacity = vCodec.getInputBuffer(inputIndex)?.capacity()
            ?: (alignedWidth * alignedHeight * 3 / 2)
        val image = vCodec.getInputImage(inputIndex)
            ?: throw EncodingException(
                "Video encoder did not provide a flexible YUV input Image for buffer $inputIndex"
            )

        validateInputImageLayout(image)
        fillImage(image)

        vCodec.queueInputBuffer(inputIndex, 0, backingCapacity, ptsUs, 0)
        videoFramesSubmitted++
        lastVideoInputPtsUs = ptsUs

        drainBothEncoders()
    }

    private fun validateInputImageLayout(image: Image) {
        if (image.format != ImageFormat.YUV_420_888) {
            throw EncodingException("Unexpected encoder input Image format: ${image.format}")
        }
        if (image.width < alignedWidth || image.height < alignedHeight) {
            throw EncodingException(
                "Encoder input Image ${image.width}x${image.height} smaller than ${alignedWidth}x${alignedHeight}"
            )
        }
        val planes = image.planes
        if (planes.size != 3) {
            throw EncodingException("Expected 3 YUV planes, got ${planes.size}")
        }

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        if (yPlane.rowStride < 0 || yPlane.pixelStride <= 0 ||
            uPlane.rowStride < 0 || uPlane.pixelStride <= 0 ||
            vPlane.rowStride < 0 || vPlane.pixelStride <= 0
        ) {
            throw EncodingException("Invalid YUV input plane strides")
        }
        val halfW = alignedWidth / 2
        val halfH = alignedHeight / 2

        val yRequired = (alignedHeight - 1L) * yPlane.rowStride.toLong() +
            (alignedWidth - 1L) * yPlane.pixelStride.toLong() + 1L
        val uRequired = (halfH - 1L) * uPlane.rowStride.toLong() +
            (halfW - 1L) * uPlane.pixelStride.toLong() + 1L
        val vRequired = (halfH - 1L) * vPlane.rowStride.toLong() +
            (halfW - 1L) * vPlane.pixelStride.toLong() + 1L

        if (yPlane.buffer.capacity().toLong() < yRequired ||
            uPlane.buffer.capacity().toLong() < uRequired ||
            vPlane.buffer.capacity().toLong() < vRequired
        ) {
            throw EncodingException(
                "YUV input plane capacities insufficient for ${alignedWidth}x${alignedHeight}"
            )
        }
    }

    private fun writeRgb24ToYuv420Image(
        rgb: ByteArray,
        srcWidth: Int,
        srcHeight: Int,
        image: Image
    ) {
        writePixelsToYuv420Image(image, srcWidth, srcHeight) { x, y ->
            val idx = (y * srcWidth + x) * 3
            val r = rgb[idx].toInt() and 0xFF
            val g = rgb[idx + 1].toInt() and 0xFF
            val b = rgb[idx + 2].toInt() and 0xFF
            packRgb(r, g, b)
        }
    }

    private fun writeArgbToYuv420Image(
        argb: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        image: Image
    ) {
        writePixelsToYuv420Image(image, srcWidth, srcHeight) { x, y ->
            argb[y * srcWidth + x]
        }
    }

    private inline fun writePixelsToYuv420Image(
        image: Image,
        srcWidth: Int,
        srcHeight: Int,
        pixelAt: (Int, Int) -> Int
    ) {
        val planes = image.planes
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val yRowStride = planes[0].rowStride
        val yPixelStride = planes[0].pixelStride
        val uRowStride = planes[1].rowStride
        val uPixelStride = planes[1].pixelStride
        val vRowStride = planes[2].rowStride
        val vPixelStride = planes[2].pixelStride

        val halfW = alignedWidth / 2
        val chromaContiguous = (uPixelStride == 1 && vPixelStride == 1)

        var row = 0
        while (row < alignedHeight) {
            if ((row and 63) == 0) {
                cancellationSignal.throwIfCancelled()
            }
            val inYBounds = row < srcHeight
            var col = 0
            while (col < alignedWidth) {
                val yVal = if (inYBounds && col < srcWidth) {
                    rgbToY(pixelAt(col, row))
                } else {
                    BLACK_Y
                }
                if (yPixelStride == 1) {
                    yRowScratch[col] = yVal.toByte()
                } else {
                    yBuf.put(row * yRowStride + col * yPixelStride, yVal.toByte())
                }
                col++
            }
            if (yPixelStride == 1) {
                yBuf.position(row * yRowStride)
                yBuf.put(yRowScratch, 0, alignedWidth)
            }

            if ((row and 1) == 0) {
                val chromaRow = row ushr 1
                var chromaCol = 0
                while (chromaCol < halfW) {
                    val px = chromaCol shl 1
                    val uvPacked = if (px < srcWidth && row < srcHeight) {
                        averageBlockChroma(srcWidth, srcHeight, px, row, pixelAt)
                    } else {
                        BLACK_UV_PACKED
                    }
                    val uVal = (uvPacked ushr 8) and 0xFF
                    val vVal = uvPacked and 0xFF
                    if (chromaContiguous) {
                        uRowScratch[chromaCol] = uVal.toByte()
                        vRowScratch[chromaCol] = vVal.toByte()
                    } else {
                        uBuf.put(chromaRow * uRowStride + chromaCol * uPixelStride, uVal.toByte())
                        vBuf.put(chromaRow * vRowStride + chromaCol * vPixelStride, vVal.toByte())
                    }
                    chromaCol++
                }
                if (chromaContiguous) {
                    uBuf.position(chromaRow * uRowStride)
                    uBuf.put(uRowScratch, 0, halfW)
                    vBuf.position(chromaRow * vRowStride)
                    vBuf.put(vRowScratch, 0, halfW)
                }
            }
            row++
        }
    }

    private inline fun averageBlockChroma(
        srcWidth: Int,
        srcHeight: Int,
        x0: Int,
        y0: Int,
        pixelAt: (Int, Int) -> Int
    ): Int {
        var rSum = 0
        var gSum = 0
        var bSum = 0
        var count = 0
        val x1 = minOf(x0 + 1, srcWidth - 1)
        val y1 = minOf(y0 + 1, srcHeight - 1)
        for (yy in y0..y1) {
            for (xx in x0..x1) {
                val p = pixelAt(xx, yy)
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
                count++
            }
        }
        val r = rSum / count
        val g = gSum / count
        val b = bSum / count
        val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(16, 240)
        val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(16, 240)
        return (u shl 8) or v
    }

    private fun dequeueInputBufferWithDrain(codec: MediaCodec, isVideo: Boolean): Int {
        var stallCount = 0
        while (true) {
            cancellationSignal.throwIfCancelled()
            val index = codec.dequeueInputBuffer(config.dequeueTimeoutUs)
            if (index >= 0) {
                return index
            }
            val drained = drainBothEncoders()
            if (drained) {
                stallCount = 0
            } else {
                stallCount++
                if (stallCount >= config.maxStallIterations) {
                    val label = if (isVideo) "video" else "audio"
                    throw EncodingException("Timed out waiting for $label encoder input buffer")
                }
            }
        }
    }

    private fun drainBothEncoders(firstWaitTimeoutUs: Long = 0L): Boolean {
        var anyProgress = false
        videoEncoder?.let {
            if (!videoEosReached && drainCodec(it, videoBufferInfo, isVideo = true, firstWaitTimeoutUs)) {
                anyProgress = true
            }
        }
        audioEncoder?.let {
            val audioWaitUs = if (anyProgress) 0L else firstWaitTimeoutUs
            if (!audioEosReached && drainCodec(it, audioBufferInfo, isVideo = false, audioWaitUs)) {
                anyProgress = true
            }
        }
        return anyProgress
    }

    private fun drainCodec(
        codec: MediaCodec,
        info: MediaCodec.BufferInfo,
        isVideo: Boolean,
        firstWaitTimeoutUs: Long = 0L
    ): Boolean {
        var progressed = false
        var timeoutUs = firstWaitTimeoutUs
        var unknownStatusCount = 0
        while (true) {
            cancellationSignal.throwIfCancelled()
            val outIndex = codec.dequeueOutputBuffer(info, timeoutUs)
            timeoutUs = 0L
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> return progressed
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    progressed = true
                    unknownStatusCount = 0
                    val newFormat = codec.outputFormat
                    if (isVideo) {
                        if (videoOutputFormat != null) {
                            throw EncodingException("Video encoder emitted duplicate output format change")
                        }
                        videoOutputFormat = newFormat
                    } else {
                        if (audioOutputFormat != null) {
                            throw EncodingException("Audio encoder emitted duplicate output format change")
                        }
                        audioOutputFormat = newFormat
                    }
                    tryStartMuxer()
                }
                outIndex >= 0 -> {
                    progressed = true
                    unknownStatusCount = 0
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                    var thrown: Throwable? = null
                    try {
                        if (!isConfig && info.size > 0) {
                            val outBuffer = codec.getOutputBuffer(outIndex)
                                ?: throw EncodingException("Encoder returned null output buffer $outIndex")
                            handleEncodedSample(isVideo, outBuffer, info)
                        }
                    } catch (t: Throwable) {
                        thrown = t
                        throw t
                    } finally {
                        try {
                            codec.releaseOutputBuffer(outIndex, false)
                        } catch (releaseErr: Throwable) {
                            if (thrown == null) throw releaseErr
                        }
                    }

                    if (isEos) {
                        if (isVideo) {
                            videoEosReached = true
                        } else {
                            audioEosReached = true
                        }
                        return true
                    }
                }
                else -> {
                    // Deprecated status or negative code other than TRY_AGAIN_LATER/FORMAT_CHANGED.
                    unknownStatusCount++
                    if (unknownStatusCount >= MAX_UNKNOWN_DEQUEUE_STATUS) {
                        return progressed
                    }
                }
            }
        }
    }

    private fun tryStartMuxer() {
        if (muxerStarted) return
        val vFmt = videoOutputFormat ?: return
        val expectAudio = audioEncoder != null && !audioMarkedUnavailable
        if (expectAudio && (audioSamplesSubmitted <= 0L || audioOutputFormat == null)) return

        val m = muxer ?: throw EncodingException("MediaMuxer is null during format negotiation")
        videoTrackIndex = m.addTrack(vFmt)
        if (expectAudio) {
            audioTrackIndex = m.addTrack(audioOutputFormat!!)
        }
        m.start()
        muxerStarted = true

        while (pendingSamples.isNotEmpty()) {
            cancellationSignal.throwIfCancelled()
            val sample = pendingSamples.removeFirst()
            pendingBytes -= sample.data.size
            val buf = ByteBuffer.wrap(sample.data)
            val info = MediaCodec.BufferInfo().apply {
                set(0, sample.data.size, sample.presentationTimeUs, sample.flags)
            }
            writeMuxerSample(sample.isVideo, buf, info)
        }
    }

    private fun handleEncodedSample(
        isVideo: Boolean,
        outBuffer: ByteBuffer,
        info: MediaCodec.BufferInfo
    ) {
        if (muxerStarted) {
            outBuffer.position(info.offset)
            outBuffer.limit(info.offset + info.size)
            writeMuxerSample(isVideo, outBuffer, info)
        } else {
            if (pendingSamples.size >= config.maxPreStartBufferedSamples ||
                pendingBytes + info.size > config.maxPreStartBufferedBytes
            ) {
                throw EncodingException(
                    "Muxer format negotiation buffered limit exceeded " +
                        "(samples=${pendingSamples.size}, bytes=$pendingBytes); " +
                        "stream video and audio in interleaved timestamp order"
                )
            }
            val copy = ByteArray(info.size)
            outBuffer.position(info.offset)
            outBuffer.limit(info.offset + info.size)
            outBuffer.get(copy)
            pendingSamples.addLast(
                PendingMuxSample(
                    isVideo = isVideo,
                    data = copy,
                    flags = info.flags,
                    presentationTimeUs = info.presentationTimeUs
                )
            )
            pendingBytes += copy.size
        }
    }

    private fun writeMuxerSample(
        isVideo: Boolean,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo
    ) {
        val pts = info.presentationTimeUs
        if (pts < 0L) {
            throw EncodingException("Negative muxed PTS ($pts) on ${if (isVideo) "video" else "audio"} track")
        }
        val trackIndex = if (isVideo) {
            if (pts < lastVideoMuxedPtsUs) {
                throw EncodingException(
                    "Non-monotonic video muxed PTS: previous=$lastVideoMuxedPtsUs current=$pts"
                )
            }
            lastVideoMuxedPtsUs = pts
            videoSamplesMuxed++
            videoTrackIndex
        } else {
            if (pts < lastAudioMuxedPtsUs) {
                throw EncodingException(
                    "Non-monotonic audio muxed PTS: previous=$lastAudioMuxedPtsUs current=$pts"
                )
            }
            lastAudioMuxedPtsUs = pts
            audioSamplesMuxed++
            audioTrackIndex
        }
        val m = muxer ?: throw EncodingException("MediaMuxer is null when writing sample")
        m.writeSampleData(trackIndex, buffer, info)
    }

    private fun failAndCleanup(error: Throwable): Nothing {
        state = State.CLOSED
        cleanupAfterError()
        throw error
    }

    private fun cleanupAfterError() {
        releaseAllResources()
        pendingSamples.clear()
        pendingBytes = 0
        if (createdOutputExclusively && outputFile.exists()) {
            outputFile.delete()
        }
    }

    private fun releaseAllResources() {
        releaseCodecQuietly(videoEncoder)
        videoEncoder = null
        releaseCodecQuietly(audioEncoder)
        audioEncoder = null

        val m = muxer
        muxer = null
        if (m != null) {
            if (muxerStarted && !muxerStopped) {
                try {
                    m.stop()
                } catch (_: Throwable) {
                }
                muxerStopped = true
            }
            try {
                m.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun releaseCodecQuietly(codec: MediaCodec?) {
        if (codec == null) return
        try {
            codec.stop()
        } catch (_: Throwable) {
        }
        try {
            codec.release()
        } catch (_: Throwable) {
        }
    }

    private data class VideoEncoderSelection(
        val codecName: String,
        val alignedWidth: Int,
        val alignedHeight: Int
    )

    private companion object {
        private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val MIME_AAC = MediaFormat.MIMETYPE_AUDIO_AAC
        private const val AUDIO_CHANNEL_COUNT_MONO = 1
        private const val AUDIO_MAX_INPUT_BYTES = 32_768
        private const val MAX_VIDEO_WIDTH = 8_192
        private const val MAX_VIDEO_HEIGHT = 8_192
        private const val MAX_AUDIO_SAMPLE_RATE_HZ = 192_000
        private const val MAX_UNKNOWN_DEQUEUE_STATUS = 8
        private const val BLACK_Y = 16
        private const val BLACK_UV_PACKED = (128 shl 8) or 128

        private fun packRgb(r: Int, g: Int, b: Int): Int =
            (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

        private fun rgbToY(argb: Int): Int {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            return (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(16, 235)
        }

        private fun alignUp(value: Int, alignment: Int): Int {
            if (alignment <= 0) {
                throw EncodingException("Invalid alignment $alignment")
            }
            val rem = value % alignment
            val aligned = if (rem == 0) value.toLong() else value.toLong() + (alignment - rem)
            if (aligned > Int.MAX_VALUE) {
                throw EncodingException("Aligned dimension overflows Int: $aligned")
            }
            return aligned.toInt()
        }

        private fun validateConfig(config: Mp4EncodingConfig) {
            if (config.width !in 1..MAX_VIDEO_WIDTH || config.height !in 1..MAX_VIDEO_HEIGHT) {
                throw EncodingException(
                    "Invalid video dimensions ${config.width}x${config.height}; must be within 1..$MAX_VIDEO_WIDTH x 1..$MAX_VIDEO_HEIGHT"
                )
            }
            if (config.videoBitrate <= 0) {
                throw EncodingException("Video bitrate must be positive: ${config.videoBitrate}")
            }
            if (config.frameRate <= 0) {
                throw EncodingException("Frame rate must be positive: ${config.frameRate}")
            }
            if (config.iFrameIntervalSeconds < 0) {
                throw EncodingException(
                    "I-frame interval must be non-negative: ${config.iFrameIntervalSeconds}"
                )
            }
            if (config.dequeueTimeoutUs < 0L) {
                throw EncodingException("dequeueTimeoutUs must be non-negative: ${config.dequeueTimeoutUs}")
            }
            if (config.includeAudio) {
                if (config.audioSampleRateHz !in 1..MAX_AUDIO_SAMPLE_RATE_HZ) {
                    throw EncodingException(
                        "Audio sample rate must be within 1..$MAX_AUDIO_SAMPLE_RATE_HZ Hz: ${config.audioSampleRateHz}"
                    )
                }
                if (config.audioBitrate <= 0) {
                    throw EncodingException(
                        "Audio bitrate must be positive: ${config.audioBitrate}"
                    )
                }
            }
            if (config.maxStallIterations <= 0) {
                throw EncodingException("maxStallIterations must be positive")
            }
            if (config.maxPreStartBufferedSamples <= 0 || config.maxPreStartBufferedBytes <= 0) {
                throw EncodingException("Pre-start buffer limits must be positive")
            }
        }

        private fun selectVideoEncoder(width: Int, height: Int): VideoEncoderSelection {
            val codecInfos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in codecInfos) {
                if (!info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(MIME_AVC, ignoreCase = true) }) continue

                val caps = info.getCapabilitiesForType(MIME_AVC)
                val supportsFlexible = caps.colorFormats.any {
                    it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                }
                if (!supportsFlexible) continue

                val vCaps = caps.videoCapabilities ?: continue
                val wAlign = maxOf(2, vCaps.widthAlignment)
                val hAlign = maxOf(2, vCaps.heightAlignment)
                val alignedW = alignUp(width, wAlign)
                val alignedH = alignUp(height, hAlign)
                if (alignedW.toLong() * alignedH.toLong() > Int.MAX_VALUE / 4L) {
                    continue
                }

                if (vCaps.isSizeSupported(alignedW, alignedH)) {
                    return VideoEncoderSelection(info.name, alignedW, alignedH)
                }
            }
            throw EncodingException(
                "No H.264 encoder supports COLOR_FormatYUV420Flexible and dimensions matching ${width}x${height}"
            )
        }

        private fun selectAudioEncoder(sampleRateHz: Int, bitrate: Int): String {
            val codecInfos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in codecInfos) {
                if (!info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(MIME_AAC, ignoreCase = true) }) continue

                val caps = info.getCapabilitiesForType(MIME_AAC)
                val aCaps = caps.audioCapabilities ?: continue
                if (!aCaps.isSampleRateSupported(sampleRateHz)) continue
                if (!aCaps.bitrateRange.contains(bitrate)) continue
                return info.name
            }
            throw EncodingException(
                "No AAC encoder supports sampleRate=${sampleRateHz}Hz and bitrate=${bitrate}bps"
            )
        }
    }
}
