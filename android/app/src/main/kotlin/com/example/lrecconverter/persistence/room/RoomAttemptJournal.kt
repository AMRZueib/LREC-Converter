package com.example.lrecconverter.persistence.room

import com.example.lrecconverter.bridge.AdmitOutcome
import com.example.lrecconverter.bridge.AttemptError
import com.example.lrecconverter.bridge.AttemptJournal
import com.example.lrecconverter.bridge.AttemptResult
import com.example.lrecconverter.bridge.AttemptSnapshot
import com.example.lrecconverter.bridge.AttemptState
import com.example.lrecconverter.bridge.CommitJournal
import com.example.lrecconverter.bridge.OutputStorage
import com.example.lrecconverter.bridge.OutputVerification
import com.example.lrecconverter.bridge.ReopenResult
import java.util.concurrent.Callable

class RoomAttemptJournal(
    private val database: LrecDatabase,
) : AttemptJournal {

    private val dao: AttemptDao
        get() = database.attemptDao()

    override fun loadBoundedReopen(
        limit: Int,
        commitJournal: CommitJournal,
        outputStorage: OutputStorage,
    ): ReopenResult = database.runInTransaction(
        Callable {
            dao.pruneOldTerminalRecords(limit)
            val entitiesAsc = dao.loadRecentDesc(limit).asReversed()
            var maxRevision = dao.maxRevision()
            val heldQueuedIds = mutableSetOf<String>()
            val reconciled = mutableListOf<AttemptSnapshot>()

            for (entity in entitiesAsc) {
                val snap = entity.toSnapshot()
                val updated = when (snap.state) {
                    AttemptState.RUNNING, AttemptState.CANCELLING -> {
                        maxRevision += 1L
                        reconcileInFlight(snap, maxRevision, commitJournal, outputStorage, entity.sequenceOrder)
                    }
                    AttemptState.SUCCEEDED -> {
                        reconcileSucceeded(snap, maxRevision + 1L, outputStorage, entity.sequenceOrder)?.also {
                            maxRevision += 1L
                        } ?: snap
                    }
                    AttemptState.QUEUED -> {
                        heldQueuedIds.add(snap.attemptId)
                        if (snap.stage != AttemptJournal.STAGE_HELD_ON_REOPEN) {
                            maxRevision += 1L
                            val held = snap.copy(
                                stage = AttemptJournal.STAGE_HELD_ON_REOPEN,
                                revision = maxRevision,
                            )
                            dao.update(AttemptEntity.fromSnapshot(held, entity.sequenceOrder))
                            held
                        } else {
                            snap
                        }
                    }
                    AttemptState.FAILED, AttemptState.CANCELLED -> snap
                }
                reconciled.add(updated)
            }

            ReopenResult(
                snapshots = reconciled,
                maxRevision = maxRevision,
                heldQueuedAttemptIds = heldQueuedIds,
            )
        },
    )

    private fun reconcileInFlight(
        snap: AttemptSnapshot,
        nextRevision: Long,
        commitJournal: CommitJournal,
        outputStorage: OutputStorage,
        sequenceOrder: Long,
    ): AttemptSnapshot {
        val evidence = commitJournal.findCommit(snap.attemptId)
        if (evidence != null && evidence.format == snap.format && snap.state == AttemptState.RUNNING) {
            val verification = outputStorage.verifyCommittedOutput(
                attemptId = snap.attemptId,
                expectedOutputRef = evidence.outputRef,
                expectedFormat = evidence.format,
                expectedSizeBytes = evidence.sizeBytes,
            )
            if (verification is OutputVerification.Valid) {
                val recovered = snap.copy(
                    state = AttemptState.SUCCEEDED,
                    stage = "completed",
                    revision = nextRevision,
                    progress = 100,
                    result = AttemptResult(
                        format = evidence.format,
                        durationMs = evidence.durationMs,
                        sizeBytes = evidence.sizeBytes,
                        outputRef = evidence.outputRef,
                    ),
                    error = null,
                )
                dao.update(AttemptEntity.fromSnapshot(recovered, sequenceOrder))
                return recovered
            }
        }

        val failed = snap.copy(
            state = AttemptState.FAILED,
            stage = "interrupted",
            revision = nextRevision,
            error = AttemptError(
                code = AttemptJournal.ERROR_CODE_INTERRUPTED,
                message = "Conversion interrupted before durable completion",
                stage = snap.stage,
            ),
        )
        dao.update(AttemptEntity.fromSnapshot(failed, sequenceOrder))
        return failed
    }

    private fun reconcileSucceeded(
        snap: AttemptSnapshot,
        nextRevision: Long,
        outputStorage: OutputStorage,
        sequenceOrder: Long,
    ): AttemptSnapshot? {
        val res = snap.result ?: return null
        val verification = outputStorage.verifyCommittedOutput(
            attemptId = snap.attemptId,
            expectedOutputRef = res.outputRef,
            expectedFormat = res.format,
            expectedSizeBytes = res.sizeBytes,
        )
        if (verification is OutputVerification.Valid) {
            return null
        }
        val (code, msg) = when (verification) {
            is OutputVerification.Missing ->
                AttemptJournal.ERROR_CODE_OUTPUT_MISSING to "Output file is missing"
            is OutputVerification.Invalid ->
                AttemptJournal.ERROR_CODE_OUTPUT_CORRUPT to verification.reason
            is OutputVerification.Valid -> return null
        }
        val failed = snap.copy(
            state = AttemptState.FAILED,
            stage = "output_unavailable",
            revision = nextRevision,
            result = null,
            error = AttemptError(code = code, message = msg, stage = "reopen_verify"),
        )
        dao.update(AttemptEntity.fromSnapshot(failed, sequenceOrder))
        return failed
    }

    override fun admit(snapshot: AttemptSnapshot): AdmitOutcome =
        database.runInTransaction(
            Callable {
                val nextSeq = dao.maxSequenceOrder() + 1L
                val candidate = AttemptEntity.fromSnapshot(snapshot, nextSeq)
                val rowId = dao.insertIgnore(candidate)
                if (rowId == -1L) {
                    val existing = requireNotNull(dao.getByAttemptId(snapshot.attemptId))
                    AdmitOutcome.Duplicate(existing.toSnapshot())
                } else {
                    AdmitOutcome.Admitted(candidate.toSnapshot())
                }
            },
        )

    override fun claimNextQueued(nextRevision: Long, stage: String): AttemptSnapshot? =
        database.runInTransaction(
            Callable {
                val queued = dao.findFirstByStateAsc(AttemptState.QUEUED.wireName) ?: return@Callable null
                val claimed = queued.toSnapshot().copy(
                    state = AttemptState.RUNNING,
                    stage = stage,
                    revision = nextRevision,
                    progress = queued.progress ?: 0,
                )
                dao.update(AttemptEntity.fromSnapshot(claimed, queued.sequenceOrder))
                claimed
            },
        )

    override fun updateCheckpoint(snapshot: AttemptSnapshot) {
        database.runInTransaction {
            val existing = dao.getByAttemptId(snapshot.attemptId) ?: return@runInTransaction
            if (snapshot.revision <= existing.revision) return@runInTransaction
            dao.update(AttemptEntity.fromSnapshot(snapshot, existing.sequenceOrder))
        }
    }

    override fun persistTerminal(snapshot: AttemptSnapshot) {
        require(snapshot.state.isTerminal) { "Expected terminal state, got ${snapshot.state}" }
        database.runInTransaction {
            val existing = dao.getByAttemptId(snapshot.attemptId) ?: return@runInTransaction
            if (snapshot.revision < existing.revision) return@runInTransaction
            dao.update(AttemptEntity.fromSnapshot(snapshot, existing.sequenceOrder))
        }
    }

    override fun removeRecord(attemptId: String): Boolean =
        dao.deleteByAttemptId(attemptId) > 0

    override fun getByAttemptId(attemptId: String): AttemptSnapshot? =
        dao.getByAttemptId(attemptId)?.toSnapshot()
}
