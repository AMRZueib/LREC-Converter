package com.example.lrecconverter.importing

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Read-only opener seam consumed by conversion workers.
 * Each [openInputStream] call opens a fresh stream lazily via ContentResolver.
 */
interface SourceOpener {
    @Throws(SourceAccessException::class)
    fun openInputStream(sourceRef: String): InputStream

    fun contains(sourceRef: String): Boolean

    fun release(sourceRef: String): Boolean
}

class SourceAccessException(
    val failureCode: LrecImportFailureCode,
    message: String,
) : IOException(message)

/**
 * Lightweight private persistence for opaque sourceRef -> internal URI mappings.
 * Never logs or exposes stored URIs outside this registry.
 */
interface SourceUriPersistence {
    fun loadAll(): Map<String, String>
    fun put(sourceRef: String, uriString: String)
    fun remove(sourceRef: String)
    fun clear()
}

class InMemorySourceUriPersistence : SourceUriPersistence {
    private val map = ConcurrentHashMap<String, String>()

    override fun loadAll(): Map<String, String> = map.toMap()

    override fun put(sourceRef: String, uriString: String) {
        map[sourceRef] = uriString
    }

    override fun remove(sourceRef: String) {
        map.remove(sourceRef)
    }

    override fun clear() {
        map.clear()
    }
}

class SharedPreferencesSourceUriPersistence(
    context: Context,
    prefsName: String = "lrec_source_registry_v1",
) : SourceUriPersistence {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun loadAll(): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for ((key, value) in prefs.all) {
            if (value is String && key.isNotBlank() && value.isNotBlank()) {
                result[key] = value
            }
        }
        return result
    }

    override fun put(sourceRef: String, uriString: String) {
        prefs.edit().putString(sourceRef, uriString).apply()
    }

    override fun remove(sourceRef: String) {
        prefs.edit().remove(sourceRef).apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }
}

/**
 * Abstraction over Android ContentResolver so registry logic is unit-testable without real providers.
 * Implementations must never include URIs or filenames in thrown exception messages.
 */
interface ContentSourceGateway {
    fun isSupportedUri(uriString: String): Boolean

    /**
     * Attempts to persist read permission. Returns true if persisted, false if the provider
     * only allows transient session grants (non-fatal).
     */
    fun takePersistableReadPermission(uriString: String): Boolean

    fun releasePersistableReadPermission(uriString: String)

    @Throws(SecurityException::class, IOException::class)
    fun openInputStream(uriString: String): InputStream

    fun queryDisplayName(uriString: String): String?
}

class AndroidContentSourceGateway(
    private val contentResolver: ContentResolver,
) : ContentSourceGateway {

    override fun isSupportedUri(uriString: String): Boolean {
        val uri = parseValidContentUri(uriString) ?: return false
        return uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()
    }

    override fun takePersistableReadPermission(uriString: String): Boolean {
        val uri = parseValidContentUri(uriString) ?: return false
        return try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            true
        } catch (_: SecurityException) {
            // Some SAF document providers do not grant persistable permissions; transient session
            // read access may still succeed for openInputStream.
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun releasePersistableReadPermission(uriString: String) {
        val uri = parseValidContentUri(uriString) ?: return
        try {
            contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Ignore if already released or transient.
        } catch (_: IllegalArgumentException) {
            // Ignore invalid/unpersisted URI.
        }
    }

    override fun openInputStream(uriString: String): InputStream {
        val uri = parseValidContentUri(uriString)
            ?: throw SourceAccessException(
                LrecImportFailureCode.UNSUPPORTED_SCHEME,
                "Unsupported source scheme",
            )
        return try {
            contentResolver.openInputStream(uri)
                ?: throw SourceAccessException(
                    LrecImportFailureCode.OPEN_FAILED,
                    "Content resolver returned null stream",
                )
        } catch (se: SecurityException) {
            throw SecurityException("Read permission denied for source", se)
        } catch (ioe: IOException) {
            throw IOException("Failed to open source stream", ioe)
        }
    }

    override fun queryDisplayName(uriString: String): String? {
        val uri = parseValidContentUri(uriString) ?: return null
        return try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index < 0 || cursor.isNull(index)) return null
                sanitizeDisplayName(cursor.getString(index))
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun parseValidContentUri(uriString: String): Uri? {
        if (uriString.isBlank()) return null
        val parsed = try {
            Uri.parse(uriString)
        } catch (_: RuntimeException) {
            return null
        }
        if (parsed.scheme != ContentResolver.SCHEME_CONTENT) return null
        if (parsed.authority.isNullOrBlank()) return null
        return parsed
    }

    companion object {
        internal fun sanitizeDisplayName(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val stripped = raw
                .replace('/', '_')
                .replace('\\', '_')
                .filter { ch -> !ch.isISOControl() }
                .trim()
            return stripped.takeIf { it.isNotEmpty() }?.take(255)
        }
    }
}

/**
 * Thread-safe, read-only Android source registry backed by opaque [SourceRef] tokens.
 *
 * Guarantees:
 * - Never exposes raw URIs externally or in logs/exception messages.
 * - Validates scheme (`content://`) before opening.
 * - Transactional per-item registration: failed or cancelled items are never committed.
 * - Failure isolation: one bad URI in a multi-select batch does not fail valid siblings.
 * - Stable IDs: re-importing an already-registered canonical URI preserves its existing `sourceRef`.
 * - Lazy re-open: no InputStreams are cached; [openInputStream] opens a fresh stream per consumer.
 */
class AndroidSourceRegistry(
    private val gateway: ContentSourceGateway,
    private val inspector: LrecContentInspector,
    private val persistence: SourceUriPersistence = InMemorySourceUriPersistence(),
    private val maxImportItems: Int = DEFAULT_MAX_IMPORT_ITEMS,
    private val logger: SafeDiagnosticLogger = SafeDiagnosticLogger.NO_OP,
) : SourceOpener {

    private data class SourceRecord(
        val sourceRef: String,
        val uriString: String,
        val persistableGranted: Boolean,
    )

    private val lock = Any()
    private val refToRecord = ConcurrentHashMap<String, SourceRecord>()
    private val uriToRef = ConcurrentHashMap<String, String>()

    init {
        require(maxImportItems > 0) { "maxImportItems must be positive" }
        restorePersistedMappings()
    }

    private fun restorePersistedMappings() {
        val loaded = persistence.loadAll()
        synchronized(lock) {
            for ((ref, uriString) in loaded) {
                if (!isValidSourceRef(ref) || !gateway.isSupportedUri(uriString)) {
                    persistence.remove(ref)
                    continue
                }
                if (!uriToRef.containsKey(uriString)) {
                    refToRecord[ref] = SourceRecord(
                        sourceRef = ref,
                        uriString = uriString,
                        persistableGranted = true,
                    )
                    uriToRef[uriString] = ref
                }
            }
        }
    }

    fun registerBatch(
        uriStrings: List<String>,
        cancellationCheck: () -> Boolean,
    ): LrecImportBatchResult {
        if (cancellationCheck()) {
            return LrecImportBatchResult(
                status = LrecImportBatchStatus.CANCELLED,
                items = emptyList(),
                requestedCount = uriStrings.size,
                truncatedCount = 0,
            )
        }

        val capped = uriStrings.take(maxImportItems)
        val truncatedCount = (uriStrings.size - capped.size).coerceAtLeast(0)
        val results = ArrayList<LrecImportedItem>(capped.size)

        for (uriString in capped) {
            if (cancellationCheck()) {
                // Cancellation wins on partial batch.
                return LrecImportBatchResult(
                    status = LrecImportBatchStatus.CANCELLED,
                    items = emptyList(),
                    requestedCount = uriStrings.size,
                    truncatedCount = truncatedCount,
                )
            }
            val item = registerSingleInternal(uriString, cancellationCheck)
            if (item.failureCode == LrecImportFailureCode.CANCELLED || cancellationCheck()) {
                return LrecImportBatchResult(
                    status = LrecImportBatchStatus.CANCELLED,
                    items = emptyList(),
                    requestedCount = uriStrings.size,
                    truncatedCount = truncatedCount,
                )
            }
            results.add(item)
        }

        return LrecImportBatchResult(
            status = LrecImportBatchStatus.COMPLETED,
            items = results,
            requestedCount = uriStrings.size,
            truncatedCount = truncatedCount,
        )
    }

    private fun registerSingleInternal(
        uriString: String,
        cancellationCheck: () -> Boolean,
    ): LrecImportedItem {
        if (!gateway.isSupportedUri(uriString)) {
            logger.warn("Rejected source item due to unsupported URI scheme")
            return failedItem(LrecImportFailureCode.UNSUPPORTED_SCHEME)
        }

        val alreadyRegistered = synchronized(lock) { uriToRef.containsKey(uriString) }
        val persistableGranted = synchronized(lock) {
            gateway.takePersistableReadPermission(uriString)
        }

        val inspection: LrecInspectionSnapshot = try {
            gateway.openInputStream(uriString).use { stream ->
                inspector.inspect(stream, cancellationCheck)
            }
        } catch (_: SecurityException) {
            cleanupUncommittedGrant(alreadyRegistered, persistableGranted, uriString)
            logger.warn("Source item failed with permission error")
            return failedItem(LrecImportFailureCode.PERMISSION_DENIED)
        } catch (sae: SourceAccessException) {
            cleanupUncommittedGrant(alreadyRegistered, persistableGranted, uriString)
            logger.warn("Source item failed access check: ${sae.failureCode.name}")
            return failedItem(sae.failureCode)
        } catch (_: IOException) {
            cleanupUncommittedGrant(alreadyRegistered, persistableGranted, uriString)
            logger.warn("Source item failed I/O during inspection")
            return failedItem(LrecImportFailureCode.OPEN_FAILED)
        } catch (t: Throwable) {
            cleanupUncommittedGrant(alreadyRegistered, persistableGranted, uriString)
            if (cancellationCheck() || isCancellationThrowable(t)) {
                return failedItem(LrecImportFailureCode.CANCELLED)
            }
            val lrecCode = extractLrecExceptionCode(t)
            if (lrecCode != null) {
                val mapped = LrecImportFailureCode.fromLrecExceptionCode(lrecCode)
                logger.warn("Source item failed LREC inspection: ${mapped.name}")
                return failedItem(mapped)
            }
            logger.warn("Source item failed inspection with ${t::class.simpleName}")
            return failedItem(LrecImportFailureCode.INSPECTION_FAILED)
        }

        if (cancellationCheck()) {
            cleanupUncommittedGrant(alreadyRegistered, persistableGranted, uriString)
            return failedItem(LrecImportFailureCode.CANCELLED)
        }

        val validationFailure = validateInspection(inspection)
        if (validationFailure != null) {
            cleanupUncommittedGrant(alreadyRegistered, persistableGranted, uriString)
            logger.warn("Source item rejected by content validation: ${validationFailure.name}")
            return failedItem(
                failureCode = validationFailure,
                inspection = inspection,
            )
        }

        val displayName = gateway.queryDisplayName(uriString)

        val assignedRef = synchronized(lock) {
            val existingRef = uriToRef[uriString]
            if (existingRef != null) {
                val prev = refToRecord[existingRef]
                val updatedPersistable = (prev?.persistableGranted == true) || persistableGranted
                refToRecord[existingRef] = SourceRecord(
                    sourceRef = existingRef,
                    uriString = uriString,
                    persistableGranted = updatedPersistable,
                )
                if (updatedPersistable) {
                    persistence.put(existingRef, uriString)
                }
                existingRef
            } else {
                val newRef = generateOpaqueSourceRef()
                refToRecord[newRef] = SourceRecord(
                    sourceRef = newRef,
                    uriString = uriString,
                    persistableGranted = persistableGranted,
                )
                uriToRef[uriString] = newRef
                if (persistableGranted) {
                    persistence.put(newRef, uriString)
                }
                newRef
            }
        }

        return LrecImportedItem(
            sourceRef = assignedRef,
            displayName = displayName,
            durationMs = inspection.resolvedDurationMs(),
            dimensions = inspection.resolvedDimensions(),
            isAudioCandidate = inspection.hasAudioCandidateTrack,
            hasScreen = inspection.hasScreenTrack,
            failureCode = null,
            productName = inspection.productName,
            productVersion = inspection.productVersion,
            totalPackets = inspection.totalPackets,
            totalBytesRead = inspection.totalBytesRead,
        )
    }

    private fun cleanupUncommittedGrant(
        alreadyRegistered: Boolean,
        persistableGranted: Boolean,
        uriString: String,
    ) {
        if (!alreadyRegistered && persistableGranted) {
            gateway.releasePersistableReadPermission(uriString)
        }
    }

    private fun validateInspection(inspection: LrecInspectionSnapshot): LrecImportFailureCode? {
        if (inspection.totalBytesRead <= 0L) {
            return LrecImportFailureCode.EMPTY_INPUT
        }
        if (inspection.totalPackets <= 0) {
            return LrecImportFailureCode.INVALID_LREC_FORMAT
        }
        if (!inspection.hasScreenTrack && !inspection.hasAudioCandidateTrack) {
            return LrecImportFailureCode.NO_MEDIA_TRACKS
        }
        return null
    }

    private fun failedItem(
        failureCode: LrecImportFailureCode,
        inspection: LrecInspectionSnapshot? = null,
    ): LrecImportedItem = LrecImportedItem(
        sourceRef = null,
        displayName = null,
        durationMs = inspection?.resolvedDurationMs(),
        dimensions = inspection?.resolvedDimensions(),
        isAudioCandidate = inspection?.hasAudioCandidateTrack ?: false,
        hasScreen = inspection?.hasScreenTrack ?: false,
        failureCode = failureCode,
        productName = inspection?.productName,
        productVersion = inspection?.productVersion,
        totalPackets = inspection?.totalPackets ?: 0,
        totalBytesRead = inspection?.totalBytesRead ?: 0L,
    )

    @Throws(SourceAccessException::class)
    override fun openInputStream(sourceRef: String): InputStream {
        val record = refToRecord[sourceRef]
            ?: throw SourceAccessException(
                LrecImportFailureCode.OPEN_FAILED,
                "Unknown source reference",
            )
        if (!gateway.isSupportedUri(record.uriString)) {
            throw SourceAccessException(
                LrecImportFailureCode.UNSUPPORTED_SCHEME,
                "Unsupported source scheme",
            )
        }
        return try {
            gateway.openInputStream(record.uriString)
        } catch (_: SecurityException) {
            throw SourceAccessException(
                LrecImportFailureCode.PERMISSION_DENIED,
                "Read permission denied for source",
            )
        } catch (sae: SourceAccessException) {
            throw sae
        } catch (_: IOException) {
            throw SourceAccessException(
                LrecImportFailureCode.OPEN_FAILED,
                "Unable to re-open registered source",
            )
        }
    }

    override fun contains(sourceRef: String): Boolean = refToRecord.containsKey(sourceRef)

    override fun release(sourceRef: String): Boolean {
        val removed = synchronized(lock) {
            val record = refToRecord.remove(sourceRef) ?: return@synchronized null
            uriToRef.remove(record.uriString, sourceRef)
            persistence.remove(sourceRef)
            record
        } ?: return false

        if (removed.persistableGranted) {
            synchronized(lock) {
                if (!uriToRef.containsKey(removed.uriString)) {
                    gateway.releasePersistableReadPermission(removed.uriString)
                }
            }
        }
        return true
    }

    fun registeredCount(): Int = refToRecord.size

    companion object {
        const val DEFAULT_MAX_IMPORT_ITEMS = 25
        private const val SOURCE_REF_PREFIX = "src_"

        private fun generateOpaqueSourceRef(): String =
            SOURCE_REF_PREFIX + UUID.randomUUID().toString().replace("-", "")

        private fun isValidSourceRef(ref: String): Boolean =
            ref.startsWith(SOURCE_REF_PREFIX) && ref.length > SOURCE_REF_PREFIX.length

        private fun isCancellationThrowable(t: Throwable): Boolean =
            t is java.util.concurrent.CancellationException || t is InterruptedException

        private fun extractLrecExceptionCode(t: Throwable): String? =
            try {
                val method = t::class.java.methods.firstOrNull { it.name == "getCode" && it.parameterCount == 0 }
                method?.invoke(t)?.toString()
            } catch (_: Throwable) {
                null
            }
    }
}

interface SafeDiagnosticLogger {
    fun warn(message: String)

    companion object {
        val NO_OP = object : SafeDiagnosticLogger {
            override fun warn(message: String) {}
        }
    }
}
