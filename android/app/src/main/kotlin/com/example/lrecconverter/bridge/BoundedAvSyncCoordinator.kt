package com.example.lrecconverter.bridge

import com.example.lrecconverter.engine.CandidateBlockDecoder
import java.io.InputStream
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Coordinates two independent incremental reader passes (video screen pass + TrueSpeech audio pass)
 * into [Mp4MuxerEncoderPort] with bounded O(1) memory and interleaved PTS order.
 *
 * - Pool size equals [VIDEO_QUEUE_CAPACITY] (no over-allocation).
 * - Rejects unverified decreasing video timestamps (`NON_MONOTONIC_TIMESTAMP`) instead of
 *   destructively clamping; handles duplicate frame timestamps deterministically (+1 us).
 * - Propagates chunk `ptsUs` directly to `writeAudioPcm16(..., ptsUs = chunkPtsUs)`.
 * - Holds the final frame through the bounded container end when it follows both media tracks.
 */
class BoundedAvSyncCoordinator(
    private val width: Int,
    private val height: Int,
    private val includeAudio: Boolean,
    private val anchor: TimelineAnchorSelection,
    private val openVideoStream: () -> InputStream,
    private val openAudioStream: (() -> InputStream)?,
    private val screenDecoder: ScreenStreamDecoderPort,
    private val audioStreamer: AudioTimelineStreamPort,
    private val audioDecoderFactory: (() -> CandidateBlockDecoder)?,
    private val mp4Encoder: Mp4MuxerEncoderPort,
    private val externalCancelCheck: () -> Boolean,
    private val onProgressUpdate: (framesWritten: Int, audioChunksWritten: Int, currentPtsUs: Long) -> Unit = { _, _, _ -> },
    private val lastAbsolutePacketTimestampMs: Long? = null,
    private val latestPacketIsMedia: Boolean = false,
) {
    private data class QueuedVideoFrame(
        val pixels: IntArray,
        val ptsUs: Long,
    )

    private sealed interface VideoQueueEntry {
        data class Frame(val frame: QueuedVideoFrame) : VideoQueueEntry
        data object EndOfStream : VideoQueueEntry
    }

    private sealed interface AudioQueueEntry {
        data class Chunk(val chunk: AudioPcmChunk, val ptsUs: Long) : AudioQueueEntry
        data object EndOfStream : AudioQueueEntry
    }

    private val lock = ReentrantLock()
    private val stateChanged = lock.newCondition()

    private val videoQueue = ArrayDeque<VideoQueueEntry>(VIDEO_QUEUE_CAPACITY)
    private val audioQueue = ArrayDeque<AudioQueueEntry>(AUDIO_QUEUE_CAPACITY)

    private val freeVideoBuffers = ArrayDeque<IntArray>(VIDEO_QUEUE_CAPACITY).apply {
        val pixelCount = Math.multiplyExact(width, height)
        repeat(VIDEO_QUEUE_CAPACITY) {
            addLast(IntArray(pixelCount))
        }
    }

    private val internalCancel = AtomicBoolean(false)
    private val failure = AtomicReference<Throwable?>(null)

    private fun isAborted(): Boolean =
        internalCancel.get() || failure.get() != null || externalCancelCheck()

    private fun signalAbort(cause: Throwable? = null) {
        if (cause != null && cause !is CancellationException) {
            failure.compareAndSet(null, cause)
        }
        internalCancel.set(true)
        lock.withLock {
            stateChanged.signalAll()
        }
    }

    /**
     * Runs both incremental passes and returns the exact output duration in milliseconds
     * computed from `max(audioEndPtsUs, lastVideoPtsUs)`.
     */
    fun transcode(): Long {
        require(width > 0 && height > 0) { "Screen dimensions must be positive" }

        val videoThread = Thread({ runVideoProducer() }, "lrec-mp4-video-pass").apply {
            isDaemon = true
        }
        val audioThread = if (includeAudio) {
            Thread({ runAudioProducer() }, "lrec-mp4-audio-pass").apply {
                isDaemon = true
            }
        } else {
            lock.withLock {
                audioQueue.addLast(AudioQueueEntry.EndOfStream)
            }
            null
        }

        videoThread.start()
        audioThread?.start()

        try {
            val endPtsUs = drainMuxerLoop()
            val err = failure.get()
            if (err != null) throw err
            if (externalCancelCheck() || internalCancel.get()) {
                throw CancellationException("MP4 transcode cancelled")
            }
            return endPtsUs / TimestampMath.MICROS_PER_MILLI
        } catch (t: Throwable) {
            signalAbort(t)
            throw t
        } finally {
            videoThread.interrupt()
            audioThread?.interrupt()
            joinQuietly(videoThread)
            if (audioThread != null) {
                joinQuietly(audioThread)
            }
        }
    }

    private fun runVideoProducer() {
        try {
            openVideoStream().use { input ->
                screenDecoder.decodeScreen(
                    input = input,
                    cancellationCheck = { isAborted() },
                    sink = ScreenFrameSink { _, timestampMs, _, copyPixelsInto ->
                        if (isAborted()) {
                            throw CancellationException("Video pass cancelled")
                        }
                        val buf = acquireVideoBuffer() ?: throw CancellationException("Video buffer wait aborted")
                        try {
                            copyPixelsInto(buf)
                        } catch (t: Throwable) {
                            releaseVideoBuffer(buf)
                            throw t
                        }
                        val ptsUs = TimestampMath.toBoundedPtsUs(timestampMs, anchor.originMs)
                        enqueueVideo(VideoQueueEntry.Frame(QueuedVideoFrame(buf, ptsUs)))
                    },
                )
            }
            enqueueVideo(VideoQueueEntry.EndOfStream)
        } catch (ce: CancellationException) {
            signalAbort(ce)
        } catch (t: Throwable) {
            signalAbort(t)
        }
    }

    private fun runAudioProducer() {
        val opener = openAudioStream
        val decoderFactory = audioDecoderFactory
        if (opener == null || decoderFactory == null) {
            enqueueAudio(AudioQueueEntry.EndOfStream)
            return
        }

        try {
            decoderFactory().use { decoder ->
                opener().use { input ->
                    audioStreamer.streamAudio(
                        input = input,
                        anchor = anchor,
                        decoder = decoder,
                        cancellationCheck = { isAborted() },
                        onChunk = { chunk ->
                            if (isAborted()) {
                                throw CancellationException("Audio pass cancelled")
                            }
                            val ptsUs = TimestampMath.sampleIndexToPtsUs(chunk.startSample)
                            enqueueAudio(AudioQueueEntry.Chunk(chunk, ptsUs))
                        },
                    )
                }
            }
            enqueueAudio(AudioQueueEntry.EndOfStream)
        } catch (ce: CancellationException) {
            signalAbort(ce)
        } catch (t: Throwable) {
            signalAbort(t)
        }
    }

    private fun drainMuxerLoop(): Long {
        var videoEof = false
        var audioEof = !includeAudio
        var lastRawVideoPtsUs = -1L
        var lastVideoPtsUs = -1L
        var audioEndSample = 0L
        var maxPtsUs = 0L
        var framesWritten = 0
        var audioChunksWritten = 0

        while (!(videoEof && audioEof)) {
            if (isAborted()) {
                val err = failure.get()
                if (err != null) throw err
                throw CancellationException("MP4 muxing cancelled")
            }

            var nextVideo: VideoQueueEntry? = null
            var nextAudio: AudioQueueEntry? = null

            lock.withLock {
                while (!isAborted()) {
                    val vHead = if (videoEof) null else videoQueue.peekFirst()
                    val aHead = if (audioEof) null else audioQueue.peekFirst()

                    val vReady = videoEof || vHead != null
                    val aReady = audioEof || aHead != null

                    if (vReady && aReady) {
                        when {
                            vHead is VideoQueueEntry.EndOfStream -> {
                                nextVideo = videoQueue.removeFirst()
                                stateChanged.signalAll()
                                break
                            }
                            aHead is AudioQueueEntry.EndOfStream -> {
                                nextAudio = audioQueue.removeFirst()
                                stateChanged.signalAll()
                                break
                            }
                            vHead is VideoQueueEntry.Frame && aHead is AudioQueueEntry.Chunk -> {
                                if (vHead.frame.ptsUs <= aHead.ptsUs) {
                                    nextVideo = videoQueue.removeFirst()
                                } else {
                                    nextAudio = audioQueue.removeFirst()
                                }
                                stateChanged.signalAll()
                                break
                            }
                            vHead is VideoQueueEntry.Frame && audioEof -> {
                                nextVideo = videoQueue.removeFirst()
                                stateChanged.signalAll()
                                break
                            }
                            aHead is AudioQueueEntry.Chunk && videoEof -> {
                                nextAudio = audioQueue.removeFirst()
                                stateChanged.signalAll()
                                break
                            }
                        }
                    }

                    stateChanged.await(CANCELLATION_POLL_MS, TimeUnit.MILLISECONDS)
                }
            }

            if (isAborted()) {
                val err = failure.get()
                if (err != null) throw err
                throw CancellationException("MP4 muxing cancelled")
            }

            when (val v = nextVideo) {
                is VideoQueueEntry.EndOfStream -> videoEof = true
                is VideoQueueEntry.Frame -> {
                    val frame = v.frame
                    try {
                        if (frame.ptsUs < lastRawVideoPtsUs) {
                            throw NonMonotonicTimestampException("Video timestamp regressed.")
                        }
                        val safePtsUs = maxOf(frame.ptsUs, lastVideoPtsUs + 1L)
                        lastRawVideoPtsUs = frame.ptsUs
                        lastVideoPtsUs = safePtsUs
                        if (safePtsUs > maxPtsUs) maxPtsUs = safePtsUs

                        mp4Encoder.writeVideoFrameArgb(frame.pixels, width, height, safePtsUs)
                        framesWritten++
                        onProgressUpdate(framesWritten, audioChunksWritten, maxPtsUs)
                    } finally {
                        releaseVideoBuffer(frame.pixels)
                    }
                }
                null -> Unit
            }

            when (val a = nextAudio) {
                is AudioQueueEntry.EndOfStream -> audioEof = true
                is AudioQueueEntry.Chunk -> {
                    val chunk = a.chunk
                    if (chunk.samples.isNotEmpty()) {
                        mp4Encoder.writeAudioPcm16(
                            pcmMono = chunk.samples,
                            offset = 0,
                            length = chunk.samples.size,
                            ptsUs = a.ptsUs,
                        )
                        audioEndSample = maxOf(audioEndSample, chunk.startSample + chunk.samples.size)
                        val audioEndPtsUs = TimestampMath.sampleIndexToPtsUs(audioEndSample)
                        if (audioEndPtsUs > maxPtsUs) maxPtsUs = audioEndPtsUs
                    }
                    audioChunksWritten++
                    onProgressUpdate(framesWritten, audioChunksWritten, maxPtsUs)
                }
                null -> Unit
            }
        }

        val endPtsUs = LrecMp4EndTime.computeEndPtsUs(
            measuredMediaEndUs = maxPtsUs,
            lastAbsolutePacketTimestampMs = lastAbsolutePacketTimestampMs,
            originMs = anchor.originMs,
            includeAudio = includeAudio,
            latestPacketIsMedia = latestPacketIsMedia,
        )
        mp4Encoder.finish(endPtsUs)
        return endPtsUs
    }

    private fun acquireVideoBuffer(): IntArray? {
        lock.withLock {
            while (freeVideoBuffers.isEmpty()) {
                if (isAborted()) return null
                stateChanged.await(CANCELLATION_POLL_MS, TimeUnit.MILLISECONDS)
            }
            return freeVideoBuffers.removeFirst()
        }
    }

    private fun releaseVideoBuffer(buffer: IntArray) {
        lock.withLock {
            freeVideoBuffers.addLast(buffer)
            stateChanged.signalAll()
        }
    }

    private fun enqueueVideo(entry: VideoQueueEntry) {
        lock.withLock {
            while (videoQueue.size >= VIDEO_QUEUE_CAPACITY && entry !is VideoQueueEntry.EndOfStream) {
                if (isAborted()) {
                    if (entry is VideoQueueEntry.Frame) {
                        freeVideoBuffers.addLast(entry.frame.pixels)
                    }
                    throw CancellationException("Video enqueue cancelled")
                }
                stateChanged.await(CANCELLATION_POLL_MS, TimeUnit.MILLISECONDS)
            }
            videoQueue.addLast(entry)
            stateChanged.signalAll()
        }
    }

    private fun enqueueAudio(entry: AudioQueueEntry) {
        lock.withLock {
            while (audioQueue.size >= AUDIO_QUEUE_CAPACITY && entry !is AudioQueueEntry.EndOfStream) {
                if (isAborted()) {
                    throw CancellationException("Audio enqueue cancelled")
                }
                stateChanged.await(CANCELLATION_POLL_MS, TimeUnit.MILLISECONDS)
            }
            audioQueue.addLast(entry)
            stateChanged.signalAll()
        }
    }

    private fun joinQuietly(thread: Thread) {
        try {
            thread.join(THREAD_JOIN_TIMEOUT_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        const val VIDEO_QUEUE_CAPACITY = 2
        const val AUDIO_QUEUE_CAPACITY = 16
        private const val THREAD_JOIN_TIMEOUT_MS = 3_000L
        private const val CANCELLATION_POLL_MS = 100L
    }
}

class NonMonotonicTimestampException(message: String) : IllegalStateException(message)
