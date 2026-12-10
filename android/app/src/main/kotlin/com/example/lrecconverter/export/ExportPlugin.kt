package com.example.lrecconverter.export

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.ActivityNotFoundException
import android.os.Handler
import android.os.Looper
import com.example.lrecconverter.bridge.CompletionNotifications
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import com.example.lrecconverter.playback.PlaybackOutputResolver
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.PluginRegistry
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Native Android export plugin for LREC Converter.
 * Supports:
 * - saveOutput: Save As via Storage Access Framework (ACTION_CREATE_DOCUMENT)
 * - shareOutput: Read-only share sheet via AndroidX FileProvider
 * - openOutput: Read-only open-with chooser via AndroidX FileProvider
 * - cancelExport: Cooperative cancellation of in-flight I/O
 *
 * Security & ownership invariants:
 * - Resolves opaque outputRef via PlaybackOutputResolver off the main thread.
 * - Never exposes raw filesystem paths or content URIs to Flutter.
 * - Never logs file names, cities, or URIs.
 * - Never mutates or deletes managed outputs or original LREC files.
 */
class ExportPlugin :
    FlutterPlugin,
    MethodChannel.MethodCallHandler,
    ActivityAware,
    PluginRegistry.ActivityResultListener {

    companion object {
        const val CHANNEL_NAME = "com.example.lrecconverter/export"
        private const val REQUEST_CODE_CREATE_DOCUMENT = 0x4C52 // "LR"
        private const val REQUEST_CODE_EXPORT_TREE = 0x4C53
        private val OUTPUT_REF_REGEX = Regex("^out_[0-9a-f]{32}$")
    }

    private data class ResolvedSource(
        val file: File,
        val mimeType: String,
    )

    private lateinit var appContext: Context
    private lateinit var channel: MethodChannel
    private lateinit var groupExporter: GroupOutputExporter
    private data class GroupSave(
        val refs: List<String>,
        val name: String?,
        val result: MethodChannel.Result,
    )
    private var pendingGroupSave: GroupSave? = null
    private var groupSaveInProgress = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var activity: Activity? = null
    private var activityBinding: ActivityPluginBinding? = null

    private val coordinator = ExportStateCoordinator<MethodChannel.Result, ResolvedSource>(
        deliverSuccess = { result, payload ->
            mainHandler.post { result.success(payload) }
        },
        deliverError = { result, code, message, details ->
            mainHandler.post { result.error(code, message, details) }
        },
    )

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        appContext = binding.applicationContext
        groupExporter = GroupOutputExporter(appContext)
        channel = MethodChannel(binding.binaryMessenger, CHANNEL_NAME)
        channel.setMethodCallHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        discardPendingGroupSave()
        channel.setMethodCallHandler(null)
        coordinator.onPermanentDetach()
        ioExecutor.shutdownNow()
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
        activityBinding = binding
        binding.addActivityResultListener(this)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activityBinding?.removeActivityResultListener(this)
        activityBinding = null
        activity = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        activity = binding.activity
        activityBinding = binding
        binding.addActivityResultListener(this)
    }

    override fun onDetachedFromActivity() {
        discardPendingGroupSave()
        activityBinding?.removeActivityResultListener(this)
        activityBinding = null
        activity = null
        coordinator.onPermanentDetach()
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "getPendingSaveAttempt" -> result.success(CompletionNotifications.consumePendingSaveAttempt())
            "saveOutputs" -> startGroupSave(call, result)
            "openSavedFolder" -> result.success(activity?.let(groupExporter::openFolder) ?: false)
            "openSavedOutput" -> {
                val refs = call.argument<List<*>>("outputRefs")?.filterIsInstance<String>().orEmpty()
                result.success(activity?.let { groupExporter.openSavedOutput(it, refs.take(2)) } ?: false)
            }
            "saveOutput" -> handleSaveOutput(call, result)
            "shareOutput" -> handleShareOrOpen(call, result, isShare = true)
            "openOutput" -> handleShareOrOpen(call, result, isShare = false)
            "cancelExport" -> {
                val cancelled = coordinator.requestCancel()
                result.success(cancelled)
            }
            else -> result.notImplemented()
        }
    }

    fun notifyCompletionOpened() {
        if (::channel.isInitialized) channel.invokeMethod("completionOpened", null)
    }

    private fun discardPendingGroupSave() {
        pendingGroupSave?.result?.error("USER_CANCELLED", "Folder selection ended.", null)
        pendingGroupSave = null
        groupSaveInProgress = false
    }

    private fun startGroupSave(call: MethodCall, result: MethodChannel.Result) {
        val raw = call.argument<List<*>>("outputRefs")
        val refs = raw?.filterIsInstance<String>().orEmpty()
        if (refs.size !in 1..2 || refs.size != raw?.size ||
            refs.distinct().size != refs.size || refs.any { !OUTPUT_REF_REGEX.matches(it) }) {
            result.error("INVALID_OUTPUT_REF", "Invalid output reference.", null)
            return
        }
        if (groupSaveInProgress) {
            result.error("OPERATION_IN_PROGRESS", "Another save is already in progress.", null)
            return
        }
        groupSaveInProgress = true
        dispatchGroupSave(GroupSave(refs, call.argument<String>("baseName"), result))
    }

    private fun dispatchGroupSave(request: GroupSave, tree: Uri? = null) {
        ioExecutor.execute {
            val outcome = runCatching {
                val resolver = PlaybackOutputResolver(appContext)
                val outputs = request.refs.mapNotNull { ref ->
                    val resolved = resolver.resolveCommittedOutput(ref)
                    (resolved as? PlaybackOutputResolver.ResolutionResult.Success)?.let {
                        GroupOutputExporter.OutputInput(ref, it.file)
                    }
                }
                val outcome = groupExporter.saveOutputs(outputs, request.name, safTreeUri = tree)
                if (outcome is GroupOutputExporter.SaveOutcome.Completed) {
                    outcome.copy(failedCount = outcome.failedCount + request.refs.size - outputs.size)
                } else outcome
            }
            mainHandler.post {
                when (val saved = outcome.getOrNull()) {
                    is GroupOutputExporter.SaveOutcome.Completed -> {
                        groupSaveInProgress = false
                        request.result.success(saved.toMap())
                    }
                    GroupOutputExporter.SaveOutcome.NeedsFolderPermission -> chooseExportTree(request)
                    null -> {
                        groupSaveInProgress = false
                        request.result.error("STORAGE_UNAVAILABLE", "Could not save output files.", null)
                    }
                }
            }
        }
    }

    private fun chooseExportTree(request: GroupSave) {
        val host = activity
        if (host == null) {
            groupSaveInProgress = false
            request.result.error("NO_ACTIVITY", "No foreground activity available.", null)
            return
        }
        pendingGroupSave = request
        try {
            host.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }, REQUEST_CODE_EXPORT_TREE)
        } catch (_: ActivityNotFoundException) {
            pendingGroupSave = null
            groupSaveInProgress = false
            request.result.error("NO_DOCUMENT_PROVIDER", "No folder picker available.", null)
        }
    }

    private fun handleSaveOutput(call: MethodCall, result: MethodChannel.Result) {
        val currentActivity = activity
        if (currentActivity == null) {
            result.error("NO_ACTIVITY", "No foreground activity available.", null)
            return
        }
        val outputRef = call.argument<String>("outputRef")
        if (outputRef == null || !OUTPUT_REF_REGEX.matches(outputRef)) {
            result.error("INVALID_OUTPUT_REF", "Invalid output reference.", null)
            return
        }
        val suggestedName = call.argument<String>("suggestedName")

        if (!coordinator.tryStart(result)) {
            return
        }

        ioExecutor.execute {
            val resolved = resolveOutput(outputRef)
            if (resolved == null) {
                return@execute
            }
            if (coordinator.cancelled.get()) {
                coordinator.replyErrorOnce("CANCELLED_BEFORE_CHOOSER", "Export cancelled before document picker.")
                return@execute
            }

            mainHandler.post {
                val activeActivity = activity
                if (activeActivity == null) {
                    coordinator.replyErrorOnce("ACTIVITY_DETACHED", "Activity detached before launching document picker.")
                    return@post
                }

                val defaultTitle = sanitizeSuggestedName(suggestedName, resolved.file.extension)
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = resolved.mimeType
                    putExtra(Intent.EXTRA_TITLE, defaultTitle)
                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                }

                coordinator.markAwaitingChooser(resolved)
                try {
                    @Suppress("DEPRECATION")
                    activeActivity.startActivityForResult(intent, REQUEST_CODE_CREATE_DOCUMENT)
                } catch (_: ActivityNotFoundException) {
                    coordinator.replyErrorOnce("NO_DOCUMENT_PROVIDER", "No document provider available on this device.")
                } catch (e: Exception) {
                    coordinator.replyErrorOnce("CHOOSER_LAUNCH_FAILED", "Failed to launch document picker.")
                }
            }
        }
    }

    private fun handleShareOrOpen(call: MethodCall, result: MethodChannel.Result, isShare: Boolean) {
        val currentActivity = activity
        if (currentActivity == null) {
            result.error("NO_ACTIVITY", "No foreground activity available.", null)
            return
        }
        val outputRef = call.argument<String>("outputRef")
        if (outputRef == null || !OUTPUT_REF_REGEX.matches(outputRef)) {
            result.error("INVALID_OUTPUT_REF", "Invalid output reference.", null)
            return
        }
        val chooserTitle = call.argument<String>("chooserTitle")

        if (!coordinator.tryStart(result)) {
            return
        }

        ioExecutor.execute {
            val resolved = resolveOutput(outputRef) ?: return@execute

            val contentUri: Uri = try {
                val authority = "${appContext.packageName}.outputs"
                FileProvider.getUriForFile(appContext, authority, resolved.file)
            } catch (e: IllegalArgumentException) {
                coordinator.replyErrorOnce(
                    "OUTPUT_NOT_SHAREABLE",
                    "Only durable managed outputs can be shared or opened.",
                )
                return@execute
            }

            mainHandler.post {
                val activeActivity = activity
                if (activeActivity == null) {
                    coordinator.replyErrorOnce("ACTIVITY_DETACHED", "Activity detached before launching chooser.")
                    return@post
                }

                val targetIntent = if (isShare) {
                    Intent(Intent.ACTION_SEND).apply {
                        type = resolved.mimeType
                        putExtra(Intent.EXTRA_STREAM, contentUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        clipData = ClipData.newRawUri(null, contentUri)
                    }
                } else {
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(contentUri, resolved.mimeType)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        clipData = ClipData.newRawUri(null, contentUri)
                    }
                }

                val chooser = Intent.createChooser(targetIntent, chooserTitle).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }

                try {
                    activeActivity.startActivity(chooser)
                    coordinator.replySuccessOnce(mapOf("status" to "launched"))
                } catch (e: Exception) {
                    coordinator.replyErrorOnce("CHOOSER_LAUNCH_FAILED", "Failed to launch chooser.")
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode == REQUEST_CODE_EXPORT_TREE) {
            val request = pendingGroupSave ?: return true
            pendingGroupSave = null
            val tree = data?.data
            if (resultCode != Activity.RESULT_OK || tree == null) {
                groupSaveInProgress = false
                request.result.error("USER_CANCELLED", "Folder selection canceled.", null)
            } else {
                val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                runCatching {
                    appContext.contentResolver.takePersistableUriPermission(tree, flags)
                    groupExporter.rememberSafTreeUri(tree)
                }
                dispatchGroupSave(request, tree)
            }
            return true
        }
        if (requestCode != REQUEST_CODE_CREATE_DOCUMENT) {
            return false
        }
        if (!coordinator.isAwaitingChooser()) {
            return false
        }

        val source = coordinator.takePendingSourceOnChooserResult()
        if (source == null) {
            coordinator.replyErrorOnce("INVALID_STATE", "Missing pending source for document result.")
            return true
        }

        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            coordinator.replyErrorOnce("USER_CANCELLED", "Save cancelled by user.")
            return true
        }

        val targetUri = data.data!!
        if (targetUri.scheme != "content" || !DocumentsContract.isDocumentUri(appContext, targetUri)) {
            coordinator.replyErrorOnce("INVALID_TARGET_URI", "Target URI must use content:// scheme.")
            return true
        }

        ioExecutor.execute {
            performSafCopy(source, targetUri)
        }
        return true
    }

    private fun performSafCopy(source: ResolvedSource, targetUri: Uri) {
        val expectedBytes = source.file.length()
        val copyResult: CopyResult = try {
            FileInputStream(source.file).use { input ->
                val outputStream = appContext.contentResolver.openOutputStream(targetUri, "w")
                    ?: return@use CopyResult.IoFailure("Unable to open target document for writing.")
                outputStream.use { output ->
                    StreamCopier.copyBounded(
                        input = input,
                        output = output,
                        expectedBytes = expectedBytes,
                        cancelled = coordinator.cancelled,
                    )
                }
            }
        } catch (e: Exception) {
            CopyResult.IoFailure("Failed to copy output.")
        }

        when (copyResult) {
            is CopyResult.Success -> {
                coordinator.replySuccessOnce(mapOf("status" to "saved", "bytesCopied" to copyResult.bytesCopied))
            }
            is CopyResult.Cancelled -> {
                val cleaned = attemptCleanupNewlyCreatedDocument(targetUri)
                if (cleaned) {
                    coordinator.replyErrorOnce("CANCELLED_DURING_IO", "Export cancelled.")
                } else {
                    coordinator.replyErrorOnce(
                        "INCOMPLETE_CLEANUP_FAILED",
                        "Export cancelled; incomplete destination file could not be removed.",
                    )
                }
            }
            is CopyResult.SizeMismatch, is CopyResult.IoFailure -> {
                val cleaned = attemptCleanupNewlyCreatedDocument(targetUri)
                if (cleaned) {
                    coordinator.replyErrorOnce("COPY_FAILED", "Failed to write complete output.")
                } else {
                    coordinator.replyErrorOnce(
                        "INCOMPLETE_CLEANUP_FAILED",
                        "Write failed; incomplete destination file could not be removed.",
                    )
                }
            }
        }
    }

    /**
     * Only deletes the newly created SAF document URI returned by ACTION_CREATE_DOCUMENT.
     * Never deletes preexisting or selected remote files by path.
     */
    private fun attemptCleanupNewlyCreatedDocument(targetUri: Uri): Boolean {
        return try {
            DocumentsContract.deleteDocument(appContext.contentResolver, targetUri)
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveOutput(outputRef: String): ResolvedSource? {
        val resolution = PlaybackOutputResolver(appContext).resolveCommittedOutput(outputRef)
        return when (resolution) {
            is PlaybackOutputResolver.ResolutionResult.Success -> {
                val mime = deriveMimeType(resolution.file)
                if (mime == null) {
                    coordinator.replyErrorOnce("UNSUPPORTED_MEDIA_TYPE", "Unsupported output file extension.")
                    null
                } else {
                    ResolvedSource(file = resolution.file, mimeType = mime)
                }
            }
            is PlaybackOutputResolver.ResolutionResult.Error -> {
                coordinator.replyErrorOnce(resolution.errorCode, "Output could not be resolved.")
                null
            }
        }
    }

    private fun deriveMimeType(file: File): String? {
        return when (file.extension.lowercase(Locale.ROOT)) {
            "mp3" -> "audio/mpeg"
            "mp4" -> "video/mp4"
            else -> null
        }
    }

    private fun sanitizeSuggestedName(suggestedName: String?, extension: String): String {
        val ext = extension.lowercase(Locale.ROOT)
        val trimmed = suggestedName?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return "lrec_output.$ext"
        }
        return if (trimmed.lowercase(Locale.ROOT).endsWith(".$ext")) {
            trimmed
        } else {
            "$trimmed.$ext"
        }
    }
}
