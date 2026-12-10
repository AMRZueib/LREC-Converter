package com.example.lrecconverter.engine.encoding

import android.content.Context
import androidx.room.Room
import com.example.lrecconverter.bridge.AdmitOutcome
import com.example.lrecconverter.bridge.AttemptSnapshot
import com.example.lrecconverter.bridge.AttemptState
import com.example.lrecconverter.bridge.CommitEvidence
import com.example.lrecconverter.bridge.FileCommitJournal
import com.example.lrecconverter.bridge.OutputStorage
import com.example.lrecconverter.persistence.room.LrecDatabase
import com.example.lrecconverter.persistence.room.RoomAttemptJournal
import java.io.File
import java.util.UUID

internal fun verifyRoomReopen(context: Context): String {
    val testId = UUID.randomUUID().toString()
    val databaseName = "instrumentation-$testId.db"
    val testRoot = File(context.cacheDir, "instrumentation-$testId")
    try {
        val outputStorage = OutputStorage(testRoot)
        val commitJournal = FileCommitJournal(testRoot)
        fun withDatabase(block: (LrecDatabase) -> Unit) {
            val database = Room.databaseBuilder(context, LrecDatabase::class.java, databaseName).build()
            try {
                block(database)
            } finally {
                database.close()
            }
        }
        fun queued(id: String, revision: Long) = AttemptSnapshot(
            jobId = "job-$id",
            attemptId = id,
            sourceRef = "src_test_$id",
            destinationRef = "synthetic:private",
            format = "mp3",
            state = AttemptState.QUEUED,
            stage = "queued",
            revision = revision,
            progress = null,
            result = null,
            error = null,
        )

        withDatabase { database ->
            val journal = RoomAttemptJournal(database)
            val first = queued("committed", 1)
            val second = queued("interrupted", 2)
            val third = queued("held", 3)
            check(journal.admit(first) is AdmitOutcome.Admitted)
            check(journal.admit(first) is AdmitOutcome.Duplicate)
            check(journal.admit(second) is AdmitOutcome.Admitted)
            check(journal.admit(third) is AdmitOutcome.Admitted)
            check(journal.claimNextQueued(4, "starting")?.attemptId == first.attemptId)
            check(journal.claimNextQueued(5, "starting")?.attemptId == second.attemptId)

            val outputRef = "out_0123456789abcdef0123456789abcdef"
            val media = outputStorage.resolveOutputFile(outputRef, "mp3")
            media.writeBytes(ByteArray(512) { it.toByte() })
            commitJournal.recordCommit(CommitEvidence(
                first.attemptId, outputRef, "mp3", media.length(), 240L,
                commitJournal.currentProcessRunId(),
            ))
        }

        withDatabase { database ->
            val restored = RoomAttemptJournal(database).loadBoundedReopen(
                commitJournal = FileCommitJournal(testRoot),
                outputStorage = outputStorage,
            )
            check(restored.snapshots.map { it.state } == listOf(
                AttemptState.SUCCEEDED, AttemptState.FAILED, AttemptState.QUEUED,
            ))
            check(restored.heldQueuedAttemptIds == setOf("held"))
        }
        return "Room reopened an owned commit, interrupted attempt, and held queue in order"
    } finally {
        context.deleteDatabase(databaseName)
        testRoot.deleteRecursively()
    }
}
