package com.example.lrecconverter.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegTrueSpeechDecoderTest {

    private class FakeStatefulTrueSpeechBridge(
        private val outputSizeOverride: Int? = null,
        private val handleToReturn: Long = 1001L,
    ) : TrueSpeechNativeBridge {
        var createCount = 0
        var destroyCount = 0
        var lastDestroyedHandle = 0L
        private var stateAccumulator = 1

        override fun create(): Long {
            createCount++
            return handleToReturn
        }

        override fun decodeBlock(handle: Long, block: ByteArray): ShortArray {
            assertEquals(handleToReturn, handle)
            assertEquals(32, block.size)
            val size = outputSizeOverride ?: FfmpegTrueSpeechDecoder.SAMPLES_PER_BLOCK
            stateAccumulator = (stateAccumulator + (block[0].toInt() and 0xFF) + 7) and 0x7FFF
            return ShortArray(size) { idx ->
                ((stateAccumulator + idx) % 1000).toShort()
            }
        }

        override fun destroy(handle: Long) {
            destroyCount++
            lastDestroyedHandle = handle
        }
    }

    @Test
    fun decodesSequential32ByteBlocksPreservingStateAndClosesIdempotently() {
        val bridge = FakeStatefulTrueSpeechBridge()
        val decoder = FfmpegTrueSpeechDecoder(bridge)

        val block0 = ByteArray(32) { i -> (i + 1).toByte() }
        val block1 = ByteArray(32) { i -> (i + 1).toByte() }
        val meta0 = CandidateBlockMetadata(
            packetByteOffset = 64L,
            packetTimestampMs = 0L,
            blockIndex = 0,
            candidateIndex = 0L,
        )
        val meta1 = CandidateBlockMetadata(
            packetByteOffset = 96L,
            packetTimestampMs = 30L,
            blockIndex = 1,
            candidateIndex = 0L,
        )

        val pcm0 = decoder.decodeBlock(block0, meta0)
        val pcm1 = decoder.decodeBlock(block1, meta1)

        assertEquals(240, pcm0.size)
        assertEquals(240, pcm1.size)
        // Stateful decoder output evolves across consecutive identical input blocks.
        assertTrue(!pcm0.contentEquals(pcm1))

        decoder.close()
        decoder.close()
        assertEquals(1, bridge.destroyCount)
        assertEquals(1001L, bridge.lastDestroyedHandle)

        val closedEx = assertThrows(TrueSpeechDecodeException::class.java) {
            decoder.decodeBlock(block0, meta0)
        }
        assertEquals("TRUESPEECH_DECODER_CLOSED", closedEx.code)
    }

    @Test
    fun rejectsInvalidBlockSizesAndBadNativeSampleCounts() {
        val bridge = FakeStatefulTrueSpeechBridge()
        val decoder = FfmpegTrueSpeechDecoder(bridge)
        val meta = CandidateBlockMetadata(0L, 0L, 0, 0L)

        decoder.use {
            assertThrows(IllegalArgumentException::class.java) {
                it.decodeBlock(ByteArray(31), meta)
            }
            assertThrows(IllegalArgumentException::class.java) {
                it.decodeBlock(ByteArray(33), meta)
            }
            assertThrows(IllegalArgumentException::class.java) {
                it.decodeBlock(ByteArray(0), meta)
            }
        }
        assertEquals(1, bridge.destroyCount)

        val badOutDecoder = FfmpegTrueSpeechDecoder(FakeStatefulTrueSpeechBridge(outputSizeOverride = 239))
        badOutDecoder.use {
            val ex = assertThrows(TrueSpeechDecodeException::class.java) {
                it.decodeBlock(ByteArray(32), meta)
            }
            assertEquals("TRUESPEECH_INVALID_OUTPUT", ex.code)
        }
    }

    @Test
    fun rejectsNullNativeHandleAtInit() {
        val ex = assertThrows(TrueSpeechDecodeException::class.java) {
            FfmpegTrueSpeechDecoder(FakeStatefulTrueSpeechBridge(handleToReturn = 0L))
        }
        assertEquals("TRUESPEECH_INIT_FAILED", ex.code)
    }
}
