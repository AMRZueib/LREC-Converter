package com.example.lrecconverter.bridge

import java.io.File
import java.io.IOException

sealed interface OutputVerification {
    data class Valid(val file: File, val sizeBytes: Long) : OutputVerification
    data object Missing : OutputVerification
    data class Invalid(val reason: String) : OutputVerification
}

/**
 * Verifies, deletes, and cleans up app-owned conversion outputs under [filesDir]/lrec_outputs.
 * - `outputRef` is `^out_[0-9a-f]{32}$` (without extension).
 * - `format` (`mp4` / `mp3`) is separate; the filesystem file is `<outputRef>.<format>`.
 * - Publication is handled by the existing `PrivateOutputPublisher` adapted to `filesDir/lrec_outputs`.
 */
class OutputStorage(
    filesDir: File,
) {
    private val rootDir = File(filesDir.canonicalFile, "lrec_outputs")
    val outDir = File(rootDir, "out")
    val tmpDir = File(rootDir, "tmp")

    init {
        outDir.mkdirs()
        tmpDir.mkdirs()
    }

    fun resolveOutputFile(outputRef: String, format: String): File {
        require(isValidOwnedOutputRef(outputRef)) { "Invalid outputRef: $outputRef" }
        val cleanFormat = sanitizeFormat(format)
        val output = File(outDir, "$outputRef.$cleanFormat").absoluteFile
        require(output.canonicalFile == output) { "Output location is outside private storage." }
        return output
    }

    /**
     * Verifies an app-owned output file against expected [outputRef], [format], and positive [expectedSizeBytes].
     * Empty reservation placeholders (0 bytes) never count as valid.
     */
    fun verifyCommittedOutput(
        attemptId: String,
        expectedOutputRef: String,
        expectedFormat: String,
        expectedSizeBytes: Long,
    ): OutputVerification {
        if (!isValidOwnedOutputRef(expectedOutputRef)) {
            return OutputVerification.Invalid("Invalid outputRef format for $attemptId")
        }
        if (expectedSizeBytes <= 0L) {
            return OutputVerification.Invalid("Expected size must be positive for $attemptId")
        }
        val file = try {
            resolveOutputFile(expectedOutputRef, expectedFormat)
        } catch (_: IllegalArgumentException) {
            return OutputVerification.Invalid("Invalid owned output location")
        } catch (_: IOException) {
            return OutputVerification.Invalid("Cannot verify output location")
        }
        if (!file.exists() || !file.isFile) {
            return OutputVerification.Missing
        }
        val actualSize = file.length()
        if (actualSize <= 0L || actualSize != expectedSizeBytes) {
            return OutputVerification.Invalid(
                "Output size mismatch for $attemptId: expected=$expectedSizeBytes actual=$actualSize",
            )
        }
        return OutputVerification.Valid(file, actualSize)
    }

    /**
     * FR-10 explicit confirmed delete: validates app-owned file in [outDir] and deletes it.
     * Returns failure if the file is not owned or cannot be deleted so caller retains the record.
     */
    fun deleteOwnedOutput(outputRef: String, format: String): Result<Unit> = runCatching {
        val target = resolveOutputFile(outputRef, format)
        if (!target.exists()) {
            throw IOException("Output file does not exist: ${target.name}")
        }
        if (!target.delete()) {
            throw IOException("Failed to delete output file: ${target.name}")
        }
    }

    /**
     * Removes only owned staging `.part` files in [tmpDir] and 0-byte reservation placeholders
     * matching `out_<32hex>.<format>` in [outDir]. Never performs broad directory cleanup.
     */
    fun cleanupOwnedStagingAndPlaceholders() {
        tmpDir.listFiles()?.forEach { file ->
            if (file.isFile && file.canonicalFile == file.absoluteFile && OWNED_STAGING_REGEX.matches(file.name)) {
                file.delete()
            }
        }
        outDir.listFiles()?.forEach { file ->
            if (file.isFile && file.canonicalFile == file.absoluteFile && file.length() == 0L &&
                OWNED_FILE_REGEX.matches(file.name)
            ) {
                file.delete()
            }
        }
    }

    private fun sanitizeFormat(format: String): String {
        val clean = format.lowercase().trim()
        require(clean == "mp4" || clean == "mp3") { "Unsupported format: $format" }
        return clean
    }

    companion object {
        private val OUTPUT_REF_REGEX = Regex("^out_[0-9a-f]{32}$")
        private val OWNED_FILE_REGEX = Regex("^out_[0-9a-f]{32}\\.(mp4|mp3)$")
        private val OWNED_STAGING_REGEX =
            Regex("^(?:tmp_[0-9a-f]{32}\\.(mp4|mp3)|\\.lrec_mp3_[0-9]+\\.tmp)$")

        fun isValidOwnedOutputRef(outputRef: String): Boolean =
            OUTPUT_REF_REGEX.matches(outputRef)
    }
}
