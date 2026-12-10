package com.example.lrecconverter.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportStateCoordinatorTest {

    private data class RecordedReply(
        val id: String,
        val isSuccess: Boolean,
        val code: String? = null,
    )

    @Test
    fun `rejects concurrent second start with OPERATION_IN_PROGRESS`() {
        val replies = mutableListOf<RecordedReply>()
        val coordinator = ExportStateCoordinator<String, String>(
            deliverSuccess = { id, _ -> replies.add(RecordedReply(id, true)) },
            deliverError = { id, code, _, _ -> replies.add(RecordedReply(id, false, code)) },
        )

        assertTrue(coordinator.tryStart("req-1"))
        assertFalse(coordinator.tryStart("req-2"))

        assertEquals(1, replies.size)
        assertEquals(RecordedReply("req-2", false, "OPERATION_IN_PROGRESS"), replies[0])
    }

    @Test
    fun `delivers only a single reply even if called twice`() {
        val replies = mutableListOf<RecordedReply>()
        val coordinator = ExportStateCoordinator<String, String>(
            deliverSuccess = { id, _ -> replies.add(RecordedReply(id, true)) },
            deliverError = { id, code, _, _ -> replies.add(RecordedReply(id, false, code)) },
        )

        assertTrue(coordinator.tryStart("req-1"))
        assertTrue(coordinator.replySuccessOnce())
        assertFalse(coordinator.replyErrorOnce("COPY_FAILED", "Late error"))

        assertEquals(1, replies.size)
        assertTrue(replies[0].isSuccess)
    }

    @Test
    fun `permanent detach cancels in-flight operation and replies ACTIVITY_DETACHED once`() {
        val replies = mutableListOf<RecordedReply>()
        val coordinator = ExportStateCoordinator<String, String>(
            deliverSuccess = { id, _ -> replies.add(RecordedReply(id, true)) },
            deliverError = { id, code, _, _ -> replies.add(RecordedReply(id, false, code)) },
        )

        assertTrue(coordinator.tryStart("req-1"))
        coordinator.markAwaitingChooser("source-file")
        coordinator.onPermanentDetach()
        coordinator.onPermanentDetach()

        assertTrue(coordinator.cancelled.get())
        assertEquals(1, replies.size)
        assertEquals(RecordedReply("req-1", false, "ACTIVITY_DETACHED"), replies[0])
    }
}
