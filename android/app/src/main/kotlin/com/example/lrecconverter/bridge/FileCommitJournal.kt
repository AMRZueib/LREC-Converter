package com.example.lrecconverter.bridge

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID

/**
 * Minimal file-backed [CommitJournal] storing durable commit intent/evidence under
 * [filesDir]/lrec_outputs/journal.
 * - Restricts IDs to `^[A-Za-z0-9._:-]{1,64}$` and rejects `.` and `..`.
 * - Fsyncs the temp journal file and atomically moves it into place without fallback.
 */
class FileCommitJournal(
    filesDir: File,
    private val processRunId: String = UUID.randomUUID().toString(),
) : CommitJournal {

    private val journalDir = File(filesDir, "lrec_outputs/journal").apply { mkdirs() }

    init {
        validateSafeId(processRunId, "processRunId")
    }

    override fun recordCommit(evidence: CommitEvidence) {
        validateSafeId(evidence.attemptId, "attemptId")
        validateSafeId(evidence.processRunId, "processRunId")
        require(evidence.processRunId == processRunId) {
            "Commit evidence must originate from current processRunId"
        }
        require(OutputStorage.isValidOwnedOutputRef(evidence.outputRef)) {
            "Invalid outputRef: ${evidence.outputRef}"
        }
        require(evidence.sizeBytes > 0L) {
            "Commit evidence sizeBytes must be positive"
        }

        val props = Properties().apply {
            setProperty("attemptId", evidence.attemptId)
            setProperty("outputRef", evidence.outputRef)
            setProperty("format", evidence.format.lowercase())
            setProperty("sizeBytes", evidence.sizeBytes.toString())
            setProperty("durationMs", evidence.durationMs.toString())
            setProperty("processRunId", evidence.processRunId)
        }
        val tmp = File(journalDir, "${evidence.attemptId}.commit.tmp")
        val target = File(journalDir, "${evidence.attemptId}.commit")
        FileOutputStream(tmp).use { fos ->
            props.store(fos, null)
            fos.flush()
            fos.fd.sync()
        }
        Files.move(
            tmp.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    override fun findCommit(attemptId: String): CommitEvidence? {
        validateSafeId(attemptId, "attemptId")
        val file = File(journalDir, "$attemptId.commit")
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            val storedAttemptId = props.getProperty("attemptId") ?: return null
            if (storedAttemptId != attemptId) return null
            val outputRef = props.getProperty("outputRef") ?: return null
            if (!OutputStorage.isValidOwnedOutputRef(outputRef)) return null
            val sizeBytes = props.getProperty("sizeBytes")?.toLongOrNull() ?: return null
            if (sizeBytes <= 0L) return null
            CommitEvidence(
                attemptId = storedAttemptId,
                outputRef = outputRef,
                format = props.getProperty("format") ?: return null,
                sizeBytes = sizeBytes,
                durationMs = props.getProperty("durationMs")?.toLongOrNull() ?: return null,
                processRunId = props.getProperty("processRunId") ?: return null,
            )
        }.getOrNull()
    }

    override fun removeCommit(attemptId: String) {
        validateSafeId(attemptId, "attemptId")
        File(journalDir, "$attemptId.commit").delete()
    }

    override fun clearAll() {
        journalDir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".commit") || file.name.endsWith(".commit.tmp"))) {
                file.delete()
            }
        }
    }

    fun currentProcessRunId(): String = processRunId

    companion object {
        private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9._:-]{1,64}$")

        fun validateSafeId(id: String, label: String) {
            require(id != "." && id != ".." && SAFE_ID_REGEX.matches(id)) {
                "Invalid $label: $id"
            }
        }
    }
}
