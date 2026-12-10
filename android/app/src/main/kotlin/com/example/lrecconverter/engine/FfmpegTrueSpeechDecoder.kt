package com.example.lrecconverter.engine

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thrown when native TrueSpeech block decoding fails or receives invalid input.
 * Error codes and messages never contain URIs or filenames.
 */
class TrueSpeechDecodeException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Seam for loading FFmpeg LGPL shared libraries + thin JNI wrapper once per process.
 */
internal object FfmpegTrueSpeechNative {
    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            System.loadLibrary("avutil")
            System.loadLibrary("avcodec")
            System.loadLibrary("lrec_truespeech_jni")
            loaded = true
        }
    }

    external fun nativeCreate(): Long

    external fun nativeDecodeBlock(handle: Long, block: ByteArray): ShortArray

    external fun nativeDestroy(handle: Long)
}

/**
 * Abstraction over JNI calls so unit tests can verify validation, state lifecycle,
 * and close-on-all-paths behavior deterministically on JVM without native `.so` binaries.
 */
interface TrueSpeechNativeBridge {
    fun create(): Long
    fun decodeBlock(handle: Long, block: ByteArray): ShortArray
    fun destroy(handle: Long)
}

object FfmpegTrueSpeechNativeBridge : TrueSpeechNativeBridge {
    override fun create(): Long {
        FfmpegTrueSpeechNative.ensureLoaded()
        return FfmpegTrueSpeechNative.nativeCreate()
    }

    override fun decodeBlock(handle: Long, block: ByteArray): ShortArray {
        return FfmpegTrueSpeechNative.nativeDecodeBlock(handle, block)
    }

    override fun destroy(handle: Long) {
        FfmpegTrueSpeechNative.nativeDestroy(handle)
    }
}

/**
 * Stateful in-process TrueSpeech decoder backed by official FFmpeg LGPL libavcodec
 * (`AV_CODEC_ID_TRUESPEECH`) via thin JNI.
 *
 * Contract:
 * - Strictly 32-byte input block -> 240 mono 8 kHz signed 16-bit PCM samples.
 * - Preserves FFmpeg codec filter/prediction state across blocks for the job lifetime.
 * - Thread-safe and idempotently closable on all paths (no runtime process invocation).
 */
class FfmpegTrueSpeechDecoder(
    private val bridge: TrueSpeechNativeBridge = FfmpegTrueSpeechNativeBridge,
) : CandidateBlockDecoder {

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private var nativeHandle: Long = 0L

    init {
        val created = try {
            bridge.create()
        } catch (t: Throwable) {
            throw TrueSpeechDecodeException(
                code = "TRUESPEECH_INIT_FAILED",
                message = "Failed to initialize native TrueSpeech decoder",
                cause = t,
            )
        }
        if (created == 0L) {
            throw TrueSpeechDecodeException(
                code = "TRUESPEECH_INIT_FAILED",
                message = "Native TrueSpeech decoder returned null handle",
            )
        }
        nativeHandle = created
    }

    override fun decodeBlock(block: ByteArray, metadata: CandidateBlockMetadata): ShortArray {
        if (block.size != BLOCK_BYTES) {
            throw IllegalArgumentException(
                "TrueSpeech block must be exactly $BLOCK_BYTES bytes (got ${block.size}) " +
                    "at blockIndex=${metadata.blockIndex}",
            )
        }

        synchronized(lock) {
            if (closed.get() || nativeHandle == 0L) {
                throw TrueSpeechDecodeException(
                    code = "TRUESPEECH_DECODER_CLOSED",
                    message = "Cannot decode block after decoder close",
                )
            }

            val samples = try {
                bridge.decodeBlock(nativeHandle, block)
            } catch (e: TrueSpeechDecodeException) {
                throw e
            } catch (t: Throwable) {
                throw TrueSpeechDecodeException(
                    code = "TRUESPEECH_DECODE_FAILED",
                    message = "Native TrueSpeech block decode failed at blockIndex=${metadata.blockIndex}",
                    cause = t,
                )
            }

            if (samples.size != SAMPLES_PER_BLOCK) {
                throw TrueSpeechDecodeException(
                    code = "TRUESPEECH_INVALID_OUTPUT",
                    message = "Expected $SAMPLES_PER_BLOCK mono 8kHz samples, got ${samples.size}",
                )
            }
            return samples
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        synchronized(lock) {
            val handle = nativeHandle
            nativeHandle = 0L
            if (handle != 0L) {
                bridge.destroy(handle)
            }
        }
    }

    companion object {
        const val BLOCK_BYTES = 32
        const val SAMPLES_PER_BLOCK = 240
        const val SAMPLE_RATE_HZ = 8000
    }
}
