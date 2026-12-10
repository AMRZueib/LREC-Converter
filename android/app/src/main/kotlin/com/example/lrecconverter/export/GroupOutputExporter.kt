package com.example.lrecconverter.export

import android.annotation.TargetApi
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Exports grouped private playback output files (.mp4 / .mp3) to app-owned public storage.
 *
 * API >= 29 writes pending rows into MediaStore.Downloads (`Download/LREC/`) and clears pending
 * only after a bounded copy succeeds. API 26-28 writes via a host-provided SAF tree URI using
 * `DocumentsContract.createDocument`. Tracks per-output saved URI and chosen stem in private
 * `SharedPreferences` keyed by opaque `out_[0-9a-f]{32}` identifiers so retries skip already-saved
 * items and reuse the group stem.
 */
class GroupOutputExporter(
    private val contentResolver: ContentResolver,
    private val prefs: SharedPreferences
) {
    constructor(context: Context) : this(
        context.applicationContext.contentResolver,
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    data class OutputInput(
        val ref: String,
        val file: File
    )

    sealed interface SaveOutcome {
        data class Completed(
            val savedCount: Int,
            val failedCount: Int,
            val folderLabel: String
        ) : SaveOutcome {
            fun toMap(): Map<String, Any> = mapOf(
                "savedCount" to savedCount,
                "failedCount" to failedCount,
                "folderLabel" to folderLabel
            )
        }

        data object NeedsFolderPermission : SaveOutcome
    }

    private data class ValidatedOutput(
        val ref: String,
        val file: File,
        val extension: String,
        val mimeType: String
    )

    private data class SavedRecord(
        val uri: Uri,
        val stem: String?
    )

    fun saveOutputs(
        outputs: List<OutputInput>,
        baseName: String?,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        safTreeUri: Uri? = null
    ): SaveOutcome {
        val sanitizedBase = sanitizeBaseName(baseName)
        val seenRefs = HashSet<String>(outputs.size)
        val validOutputs = ArrayList<ValidatedOutput>(outputs.size)
        var invalidCount = 0

        for (entry in outputs) {
            if (!seenRefs.add(entry.ref)) continue
            val validated = validateInput(entry)
            if (validated == null) {
                invalidCount++
            } else {
                validOutputs.add(validated)
            }
        }

        val useMediaStore = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val activeTreeUri = if (useMediaStore) {
            null
        } else {
            resolveSafTreeUri(safTreeUri)
        }

        if (validOutputs.isEmpty()) {
            val label = if (useMediaStore) {
                FOLDER_LABEL_DOWNLOADS
            } else {
                activeTreeUri?.let(::resolveSafFolderLabel).orEmpty()
            }
            return SaveOutcome.Completed(0, invalidCount, label)
        }

        val alreadySaved = ArrayList<Pair<ValidatedOutput, SavedRecord>>()
        val pending = ArrayList<ValidatedOutput>()
        for (item in validOutputs) {
            val record = readSavedRecord(item.ref)
            if (record != null && isSavedUriStillPresent(record.uri)) {
                alreadySaved.add(item to record)
            } else {
                if (record != null) {
                    clearSavedRecord(item.ref)
                }
                pending.add(item)
            }
        }

        if (pending.isEmpty()) {
            val label = if (useMediaStore) {
                FOLDER_LABEL_DOWNLOADS
            } else {
                activeTreeUri?.let(::resolveSafFolderLabel) ?: FOLDER_LABEL_SAF_FALLBACK
            }
            return SaveOutcome.Completed(alreadySaved.size, invalidCount, label)
        }

        if (!useMediaStore && activeTreeUri == null) {
            return SaveOutcome.NeedsFolderPermission
        }

        val folderLabel = if (useMediaStore) {
            FOLDER_LABEL_DOWNLOADS
        } else {
            resolveSafFolderLabel(activeTreeUri!!)
        }

        val existingNames = if (useMediaStore) {
            queryMediaStoreDisplayNames()
        } else {
            querySafDisplayNames(activeTreeUri!!)
        }

        val chosenStem = chooseCommonStem(
            sanitizedBase = sanitizedBase,
            alreadySaved = alreadySaved,
            pending = pending,
            existingDisplayNames = existingNames
        )

        var savedCount = alreadySaved.size
        var failedCount = invalidCount

        for ((index, item) in pending.withIndex()) {
            if (cancelled.get()) {
                failedCount += pending.size - index
                break
            }

            val displayName = "$chosenStem.${item.extension}"
            val savedUri = if (useMediaStore) {
                saveToMediaStore(item, displayName, cancelled)
            } else {
                saveToSafTree(activeTreeUri!!, item, displayName, cancelled)
            }

            if (savedUri != null) {
                recordSuccess(item.ref, savedUri, chosenStem)
                savedCount++
            } else {
                failedCount++
            }
        }

        return SaveOutcome.Completed(
            savedCount = savedCount,
            failedCount = failedCount,
            folderLabel = folderLabel
        )
    }

    fun hasSafTreeUri(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true
        return resolveSafTreeUri(null) != null
    }

    fun rememberSafTreeUri(treeUri: Uri) {
        prefs.edit().putString(KEY_SAF_TREE_URI, treeUri.toString()).apply()
    }

    fun openFolder(activity: Activity): Boolean {
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val folderDocUri = if (modern) {
            DocumentsContract.buildDocumentUri(
                EXTERNAL_STORAGE_AUTHORITY,
                PRIMARY_DOWNLOAD_LREC_DOC_ID
            )
        } else {
            resolveSafTreeUri(null)?.let { treeUri ->
                browsingDocumentUri(treeUri)
            }
        }

        if (folderDocUri != null) {
            val exactIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(folderDocUri, DocumentsContract.Document.MIME_TYPE_DIR)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (modern && tryStartActivity(activity, exactIntent)) {
                return true
            }
            val browseIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/mp4", "audio/mpeg"))
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, folderDocUri)
            }
            return tryStartActivity(activity, browseIntent) ||
                (!modern && tryStartActivity(activity, exactIntent))
        }

        return false
    }

    @Suppress("DEPRECATION")
    private fun browsingDocumentUri(treeUri: Uri): Uri {
        val documentId = DocumentsContract.getTreeDocumentId(treeUri)
        val authority = checkNotNull(treeUri.authority)
        if (authority == "com.android.providers.downloads.documents") {
            val primaryRoot = Environment.getExternalStorageDirectory().path + "/"
            val rawPath = documentId.removePrefix("raw:")
            if (rawPath.startsWith(primaryRoot)) {
                return DocumentsContract.buildDocumentUri(
                    EXTERNAL_STORAGE_AUTHORITY,
                    "primary:${rawPath.removePrefix(primaryRoot)}"
                )
            }
        }
        return DocumentsContract.buildDocumentUri(authority, documentId)
    }

    fun openSavedOutput(activity: Activity, refs: List<String>): Boolean {
        val uri = refs.asSequence()
            .filter(OPAQUE_REF_REGEX::matches)
            .mapNotNull { readSavedRecord(it)?.uri }
            .firstOrNull(::isSavedUriStillPresent) ?: return false

        val mimeType = try {
            contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        } ?: "*/*"

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return tryStartActivity(activity, intent)
    }

    private fun validateInput(input: OutputInput): ValidatedOutput? {
        if (!OPAQUE_REF_REGEX.matches(input.ref)) return null
        if (!input.file.isFile || !input.file.canRead()) return null
        val ext = input.file.extension.lowercase(Locale.ROOT)
        val mimeType = EXTENSION_TO_MIME[ext] ?: return null
        return ValidatedOutput(
            ref = input.ref,
            file = input.file,
            extension = ext,
            mimeType = mimeType
        )
    }

    private fun resolveSafTreeUri(explicitUri: Uri?): Uri? {
        if (explicitUri != null) {
            rememberSafTreeUri(explicitUri)
            return explicitUri
        }
        val stored = prefs.getString(KEY_SAF_TREE_URI, null)?.trim().orEmpty()
        if (stored.isEmpty()) return null
        val parsed = try {
            Uri.parse(stored)
        } catch (_: Exception) {
            return null
        }
        val hasPersistedGrant = contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == parsed && perm.isReadPermission && perm.isWritePermission
        }
        if (!hasPersistedGrant) {
            prefs.edit().remove(KEY_SAF_TREE_URI).apply()
            return null
        }
        return parsed
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun queryMediaStoreDisplayNames(): Set<String> = queryDisplayNames(
        uri = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        columnName = MediaStore.MediaColumns.DISPLAY_NAME,
        selection = "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?)",
        selectionArgs = arrayOf(MEDIASTORE_RELATIVE_PATH, MEDIASTORE_RELATIVE_PATH_NO_SLASH)
    )

    private fun querySafDisplayNames(treeUri: Uri): Set<String> = queryDisplayNames(
        uri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        ),
        columnName = DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        selection = null,
        selectionArgs = null
    )

    private fun queryDisplayNames(
        uri: Uri,
        columnName: String,
        selection: String?,
        selectionArgs: Array<String>?
    ): Set<String> {
        val names = HashSet<String>()
        try {
            contentResolver.query(uri, arrayOf(columnName), selection, selectionArgs, null)?.use { cursor ->
                val nameCol = cursor.getColumnIndex(columnName)
                if (nameCol >= 0) {
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameCol)
                        if (!name.isNullOrBlank()) {
                            names.add(name.lowercase(Locale.ROOT))
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Best-effort listing; creation handles collisions safely.
        }
        return names
    }

    private fun resolveSafFolderLabel(treeUri: Uri): String {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        try {
            contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val name = if (idx >= 0) cursor.getString(idx) else null
                    if (!name.isNullOrBlank()) {
                        return name
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to safe non-URI label.
        }
        return FOLDER_LABEL_SAF_FALLBACK
    }

    private fun chooseCommonStem(
        sanitizedBase: String,
        alreadySaved: List<Pair<ValidatedOutput, SavedRecord>>,
        pending: List<ValidatedOutput>,
        existingDisplayNames: Set<String>
    ): String {
        for ((_, record) in alreadySaved) {
            val stem = record.stem?.takeIf { it.isNotBlank() } ?: continue
            val matchesRequestedBase = stem == sanitizedBase ||
                isNumberedVariant(stem, sanitizedBase)
            if (matchesRequestedBase && isStemFreeFor(stem, pending, existingDisplayNames)) {
                return stem
            }
        }

        if (isStemFreeFor(sanitizedBase, pending, existingDisplayNames)) {
            return sanitizedBase
        }

        var suffix = 1
        while (true) {
            val candidate = "$sanitizedBase ($suffix)"
            if (isStemFreeFor(candidate, pending, existingDisplayNames)) {
                return candidate
            }
            suffix++
        }
    }

    private fun isStemFreeFor(
        stem: String,
        outputs: List<ValidatedOutput>,
        existingDisplayNames: Set<String>
    ): Boolean {
        for (item in outputs) {
            val candidate = "$stem.${item.extension}".lowercase(Locale.ROOT)
            if (candidate in existingDisplayNames) {
                return false
            }
        }
        return true
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun saveToMediaStore(
        item: ValidatedOutput,
        displayName: String,
        cancelled: AtomicBoolean
    ): Uri? {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val insertValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, MEDIASTORE_RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val createdUri = try {
            contentResolver.insert(collection, insertValues)
        } catch (_: Exception) {
            null
        } ?: return null

        val copied = try {
            val outputStream = contentResolver.openOutputStream(createdUri, "w") ?: return cleanupMediaStoreRow(createdUri)
            val result = outputStream.use { output ->
                FileInputStream(item.file).use { input ->
                    StreamCopier.copyBounded(input, output, item.file.length(), cancelled)
                }
            }
            result is CopyResult.Success
        } catch (_: Exception) {
            false
        }

        if (!copied || cancelled.get()) {
            return cleanupMediaStoreRow(createdUri)
        }

        val clearPendingValues = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        return try {
            if (contentResolver.update(createdUri, clearPendingValues, null, null) == 1) {
                createdUri
            } else {
                cleanupMediaStoreRow(createdUri)
            }
        } catch (_: Exception) {
            cleanupMediaStoreRow(createdUri)
        }
    }

    private fun cleanupMediaStoreRow(uri: Uri): Uri? {
        try {
            contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
            // Best-effort cleanup of newly created row only.
        }
        return null
    }

    private fun saveToSafTree(
        treeUri: Uri,
        item: ValidatedOutput,
        displayName: String,
        cancelled: AtomicBoolean
    ): Uri? {
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )

        val createdUri = try {
            DocumentsContract.createDocument(contentResolver, parentDocUri, item.mimeType, displayName)
        } catch (_: Exception) {
            null
        } ?: return null

        val copied = try {
            val outputStream = contentResolver.openOutputStream(createdUri, "w") ?: return cleanupSafRow(createdUri)
            val result = outputStream.use { output ->
                FileInputStream(item.file).use { input ->
                    StreamCopier.copyBounded(input, output, item.file.length(), cancelled)
                }
            }
            result is CopyResult.Success
        } catch (_: Exception) {
            false
        }

        if (!copied || cancelled.get()) {
            return cleanupSafRow(createdUri)
        }
        return createdUri
    }

    private fun cleanupSafRow(uri: Uri): Uri? {
        try {
            DocumentsContract.deleteDocument(contentResolver, uri)
        } catch (_: Exception) {
            // Best-effort cleanup of newly created SAF row only.
        }
        return null
    }

    private fun readSavedRecord(ref: String): SavedRecord? {
        val uriStr = prefs.getString("$KEY_OUTPUT_URI_PREFIX$ref", null)?.trim().orEmpty()
        if (uriStr.isEmpty()) return null
        val uri = try {
            Uri.parse(uriStr)
        } catch (_: Exception) {
            return null
        }
        val stem = prefs.getString("$KEY_OUTPUT_STEM_PREFIX$ref", null)
        return SavedRecord(uri, stem)
    }

    private fun isSavedUriStillPresent(uri: Uri): Boolean {
        return try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                cursor.moveToFirst()
            } ?: true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun clearSavedRecord(ref: String) {
        prefs.edit()
            .remove("$KEY_OUTPUT_URI_PREFIX$ref")
            .remove("$KEY_OUTPUT_STEM_PREFIX$ref")
            .apply()
    }

    private fun recordSuccess(ref: String, uri: Uri, stem: String) {
        prefs.edit()
            .putString("$KEY_OUTPUT_URI_PREFIX$ref", uri.toString())
            .putString("$KEY_OUTPUT_STEM_PREFIX$ref", stem)
            .apply()
    }

    private fun tryStartActivity(activity: Activity, intent: Intent): Boolean {
        return try {
            activity.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    companion object {
        private const val PREFS_NAME = "lrec_group_output_export"
        private const val KEY_OUTPUT_URI_PREFIX = "uri_"
        private const val KEY_OUTPUT_STEM_PREFIX = "stem_"
        private const val KEY_SAF_TREE_URI = "saf_tree_uri"

        private const val MEDIASTORE_RELATIVE_PATH_NO_SLASH = "Download/LREC"
        private const val MEDIASTORE_RELATIVE_PATH = "Download/LREC/"
        private const val FOLDER_LABEL_DOWNLOADS = "Downloads/LREC"
        private const val FOLDER_LABEL_SAF_FALLBACK = "Selected folder"

        private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
        private const val PRIMARY_DOWNLOAD_LREC_DOC_ID = "primary:Download/LREC"
        private const val DEFAULT_BASE_NAME = "lrec_export"
        private const val MAX_BASE_NAME_LENGTH = 80

        private val OPAQUE_REF_REGEX = Regex("^out_[0-9a-f]{32}$")
        private val ILLEGAL_FILENAME_CHARS = Regex("[<>:\"/\\\\|?*\\u0000-\\u001F]+")
        private val MULTI_UNDERSCORE = Regex("_+")
        private val WHITESPACE_RUNS = Regex("\\s+")
        private val EXTENSION_TO_MIME = mapOf(
            "mp4" to "video/mp4",
            "mp3" to "audio/mpeg"
        )

        private fun isNumberedVariant(stem: String, sanitizedBase: String): Boolean {
            val prefix = "$sanitizedBase ("
            if (!stem.startsWith(prefix) || !stem.endsWith(")")) return false
            val num = stem.substring(prefix.length, stem.length - 1)
            return num.isNotEmpty() && num.all { it.isDigit() }
        }

        internal fun sanitizeBaseName(rawBaseName: String?): String {
            val cleaned = rawBaseName
                .orEmpty()
                .trim()
                .replace(ILLEGAL_FILENAME_CHARS, "_")
                .replace("..", "_")
                .replace(WHITESPACE_RUNS, " ")
                .replace(MULTI_UNDERSCORE, "_")
                .trim('.', ' ', '_')
            if (cleaned.isEmpty()) return DEFAULT_BASE_NAME
            val truncated = if (cleaned.length > MAX_BASE_NAME_LENGTH) {
                cleaned.substring(0, MAX_BASE_NAME_LENGTH).trim('.', ' ', '_')
            } else {
                cleaned
            }
            return truncated.ifEmpty { DEFAULT_BASE_NAME }
        }
    }
}
