package com.example.lrecconverter

import com.example.lrecconverter.bridge.CommitEvidence
import com.example.lrecconverter.bridge.FileCommitJournal
import com.example.lrecconverter.bridge.OutputStorage
import com.example.lrecconverter.bridge.OutputVerification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RoomAndOutputRecoveryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun commitJournalRejectsTraversalAndDotIds() {
        val journal = FileCommitJournal(tempFolder.root, processRunId = "proc-1")
        val badIds = listOf(".", "..", "../escape", "a/b", "id with spaces")
        for (bad in badIds) {
            var threw = false
            try {
                journal.findCommit(bad)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected rejection for id=$bad", threw)
        }
    }

    @Test
    fun emptyReservationPlaceholderNeverCountsAsSuccess() {
        val storage = OutputStorage(tempFolder.root)
        val outputRef = "out_0123456789abcdef0123456789abcdef"
        val placeholder = storage.resolveOutputFile(outputRef, "mp4")
        assertTrue(placeholder.createNewFile())
        assertEquals(0L, placeholder.length())

        val verification = storage.verifyCommittedOutput(
            attemptId = "att-1",
            expectedOutputRef = outputRef,
            expectedFormat = "mp4",
            expectedSizeBytes = 128L,
        )
        assertTrue(verification is OutputVerification.Invalid)

        storage.cleanupOwnedStagingAndPlaceholders()
        assertFalse(placeholder.exists())
    }

    @Test
    fun commitEvidenceAndOwnedDeleteVerifyExactRefAndFormat() {
        val storage = OutputStorage(tempFolder.root)
        val journal = FileCommitJournal(tempFolder.root, processRunId = "proc-2")
        val outputRef = "out_fedcba9876543210fedcba9876543210"
        val outFile = storage.resolveOutputFile(outputRef, "mp3")
        outFile.writeBytes(byteArrayOf(1, 2, 3, 4))

        journal.recordCommit(
            CommitEvidence(
                attemptId = "att-mp3-1",
                outputRef = outputRef,
                format = "mp3",
                sizeBytes = 4L,
                durationMs = 50L,
                processRunId = "proc-2",
            ),
        )

        val loaded = journal.findCommit("att-mp3-1")
        assertEquals(outputRef, loaded?.outputRef)
        assertEquals("mp3", loaded?.format)

        val valid = storage.verifyCommittedOutput("att-mp3-1", outputRef, "mp3", 4L)
        assertTrue(valid is OutputVerification.Valid)

        val deleted = storage.deleteOwnedOutput(outputRef, "mp3")
        assertTrue(deleted.isSuccess)
        assertFalse(File(storage.outDir, "$outputRef.mp3").exists())
    }
}
