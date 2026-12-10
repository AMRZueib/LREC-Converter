package com.example.lrecconverter.importing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

class AndroidSourceRegistryTest {

    private class FakeContentGateway : ContentSourceGateway {
        val streams = mutableMapOf<String, ByteArray>()
        val displayNames = mutableMapOf<String, String?>()
        val persistableDenyUris = mutableSetOf<String>()
        val readDenyUris = mutableSetOf<String>()
        val releasedGrants = mutableListOf<String>()
        val openCallCount = AtomicInteger(0)
        val openStreamClosedCount = AtomicInteger(0)

        override fun isSupportedUri(uriString: String): Boolean =
            uriString.startsWith("content://com.example.docs/")

        override fun takePersistableReadPermission(uriString: String): Boolean =
            !persistableDenyUris.contains(uriString)

        override fun releasePersistableReadPermission(uriString: String) {
            releasedGrants.add(uriString)
        }

        override fun openInputStream(uriString: String): InputStream {
            openCallCount.incrementAndGet()
            if (readDenyUris.contains(uriString)) {
                throw SecurityException("Permission denied")
            }
            val bytes = streams[uriString] ?: throw IOException("Missing stream")
            return object : ByteArrayInputStream(bytes) {
                override fun close() {
                    openStreamClosedCount.incrementAndGet()
                    super.close()
                }
            }
        }

        override fun queryDisplayName(uriString: String): String? =
            AndroidContentSourceGateway.sanitizeDisplayName(displayNames[uriString])
    }

    private fun syntheticLrecPayload(headerTag: Byte): ByteArray =
        byteArrayOf(0x4C, 0x52, 0x45, 0x43, headerTag, 0x01, 0x02, 0x03)

    private val syntheticInspector = LrecContentInspector { input, _ ->
        val bytes = input.readBytes()
        if (bytes.isEmpty()) {
            LrecInspectionSnapshot(
                productName = null,
                productVersion = null,
                estimatedDurationMs = null,
                minTimestampMs = null,
                maxTimestampMs = null,
                screenWidth = null,
                screenHeight = null,
                hasScreenTrack = false,
                hasAudioCandidateTrack = false,
                totalPackets = 0,
                totalBytesRead = 0L,
            )
        } else if (bytes.size >= 5 && bytes[0] == 0x4C.toByte() && bytes[4] == 0x01.toByte()) {
            LrecInspectionSnapshot(
                productName = "SyntheticLrec",
                productVersion = "1.0",
                estimatedDurationMs = 1500L,
                minTimestampMs = 100L,
                maxTimestampMs = 1600L,
                screenWidth = 800,
                screenHeight = 600,
                hasScreenTrack = true,
                hasAudioCandidateTrack = true,
                totalPackets = 12,
                totalBytesRead = bytes.size.toLong(),
            )
        } else if (bytes.size >= 5 && bytes[0] == 0x4C.toByte() && bytes[4] == 0x02.toByte()) {
            // Valid header/packet count, but neither screen nor audio track.
            LrecInspectionSnapshot(
                productName = "SyntheticLrec",
                productVersion = "1.0",
                estimatedDurationMs = 0L,
                minTimestampMs = 0L,
                maxTimestampMs = 0L,
                screenWidth = null,
                screenHeight = null,
                hasScreenTrack = false,
                hasAudioCandidateTrack = false,
                totalPackets = 1,
                totalBytesRead = bytes.size.toLong(),
            )
        } else {
            LrecInspectionSnapshot(
                productName = null,
                productVersion = null,
                estimatedDurationMs = null,
                minTimestampMs = null,
                maxTimestampMs = null,
                screenWidth = null,
                screenHeight = null,
                hasScreenTrack = false,
                hasAudioCandidateTrack = false,
                totalPackets = 0,
                totalBytesRead = bytes.size.toLong(),
            )
        }
    }

    @Test
    fun batchRegistrationIsolatesFailuresAndNeverLeaksUrisInLogs() {
        val gateway = FakeContentGateway().apply {
            streams["content://com.example.docs/good1"] = syntheticLrecPayload(0x01)
            displayNames["content://com.example.docs/good1"] = "capture_one.lrec"
            streams["content://com.example.docs/empty"] = ByteArray(0)
            streams["content://com.example.docs/nomedia"] = syntheticLrecPayload(0x02)
            streams["content://com.example.docs/denied"] = syntheticLrecPayload(0x01)
            readDenyUris.add("content://com.example.docs/denied")
        }

        val loggedMessages = mutableListOf<String>()
        val logger = object : SafeDiagnosticLogger {
            override fun warn(message: String) {
                loggedMessages.add(message)
            }
        }

        val registry = AndroidSourceRegistry(
            gateway = gateway,
            inspector = syntheticInspector,
            maxImportItems = 10,
            logger = logger,
        )

        val result = registry.registerBatch(
            uriStrings = listOf(
                "file:///sdcard/secret_file_name.lrec",
                "content://com.example.docs/empty",
                "content://com.example.docs/good1",
                "content://com.example.docs/nomedia",
                "content://com.example.docs/denied",
            ),
            cancellationCheck = { false },
        )

        assertEquals(LrecImportBatchStatus.COMPLETED, result.status)
        assertEquals(5, result.items.size)
        assertEquals(LrecImportFailureCode.UNSUPPORTED_SCHEME, result.items[0].failureCode)
        assertEquals(LrecImportFailureCode.EMPTY_INPUT, result.items[1].failureCode)
        assertNull(result.items[2].failureCode)
        assertEquals(LrecImportFailureCode.NO_MEDIA_TRACKS, result.items[3].failureCode)
        assertEquals(LrecImportFailureCode.PERMISSION_DENIED, result.items[4].failureCode)

        val good = result.items[2]
        assertNotNull(good.sourceRef)
        assertTrue(good.sourceRef!!.startsWith("src_"))
        assertEquals("capture_one.lrec", good.displayName)
        assertEquals(1500L, good.durationMs)
        assertEquals(LrecDimensions(800, 600), good.dimensions)
        assertTrue(good.isAudioCandidate)
        assertTrue(good.hasScreen)

        // Transactional registration: only the single valid item is registered.
        assertEquals(1, registry.registeredCount())

        // No raw URIs or filenames in logs.
        for (msg in loggedMessages) {
            assertFalse(msg.contains("file://"))
            assertFalse(msg.contains("content://"))
            assertFalse(msg.contains("secret_file_name"))
            assertFalse(msg.contains("capture_one"))
        }
    }

    @Test
    fun reimportingSameUriReturnsStableSourceRefAndLazyReopensStreams() {
        val gateway = FakeContentGateway().apply {
            val uri = "content://com.example.docs/docA"
            streams[uri] = syntheticLrecPayload(0x01)
            displayNames[uri] = "dir/sub\\sample.lrec"
            persistableDenyUris.add(uri) // Provider denies persistable grant, session read still works.
        }
        val registry = AndroidSourceRegistry(gateway, syntheticInspector)

        val first = registry.registerBatch(listOf("content://com.example.docs/docA")) { false }
        val second = registry.registerBatch(listOf("content://com.example.docs/docA")) { false }

        val ref1 = first.items[0].sourceRef
        val ref2 = second.items[0].sourceRef
        assertNotNull(ref1)
        assertEquals(ref1, ref2)
        assertEquals("dir_sub_sample.lrec", first.items[0].displayName)
        assertEquals(1, registry.registeredCount())

        // Lazy re-open creates a fresh stream each time and closes cleanly.
        val callsBefore = gateway.openCallCount.get()
        registry.openInputStream(ref1!!).use { it.readBytes() }
        registry.openInputStream(ref1).use { it.readBytes() }
        assertEquals(callsBefore + 2, gateway.openCallCount.get())
    }

    @Test
    fun enforcesItemCapAndReleaseCleansRegistry() {
        val gateway = FakeContentGateway()
        val uris = (1..5).map { idx ->
            val u = "content://com.example.docs/item$idx"
            gateway.streams[u] = syntheticLrecPayload(0x01)
            u
        }
        val registry = AndroidSourceRegistry(gateway, syntheticInspector, maxImportItems = 3)

        val batch = registry.registerBatch(uris) { false }
        assertEquals(3, batch.items.size)
        assertEquals(5, batch.requestedCount)
        assertEquals(2, batch.truncatedCount)
        assertEquals(3, registry.registeredCount())

        val refToRelease = batch.items[0].sourceRef!!
        assertTrue(registry.release(refToRelease))
        assertFalse(registry.contains(refToRelease))
        assertEquals(2, registry.registeredCount())

        val ex = assertThrows(SourceAccessException::class.java) {
            registry.openInputStream(refToRelease)
        }
        assertEquals(LrecImportFailureCode.OPEN_FAILED, ex.failureCode)
        assertFalse(ex.message!!.contains("content://"))
    }
}
