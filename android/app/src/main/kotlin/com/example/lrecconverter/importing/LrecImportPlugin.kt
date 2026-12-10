package com.example.lrecconverter.importing

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.PluginRegistry
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Flutter plugin handling SAF ACTION_OPEN_DOCUMENT multi-selection and read-only LREC inspection.
 *
 * Lifecycle guarantees:
 * - No broad storage permissions requested.
 * - All ContentResolver queries and LrecInspector I/O run off the UI thread.
 * - Configuration-change detach/reattach preserves the pending pick request without duplicate replies.
 * - Engine detach cancels in-flight inspections and prevents stale replies on a dead channel.
 */
class LrecImportPlugin(
    private val sourceRegistry: AndroidSourceRegistry,
) : FlutterPlugin,
    ActivityAware,
    PluginRegistry.ActivityResultListener,
    MethodChannel.MethodCallHandler {

    private data class PendingPickRequest(
        val requestId: Int,
        val result: MethodChannel.Result,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
    )

    private var channel: MethodChannel? = null
    private var activityBinding: ActivityPluginBinding? = null
    private var activity: Activity? = null

    private val attachedToEngine = AtomicBoolean(false)
    private val pendingPick = AtomicReference<PendingPickRequest?>(null)
    private val activeInspectionCancel = AtomicReference<AtomicBoolean?>(null)
    private val nextRequestId = AtomicInteger(1)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var ioExecutor: ExecutorService? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        attachedToEngine.set(true)
        ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "lrec-saf-import-io").apply { isDaemon = true }
        }
        val methodChannel = MethodChannel(binding.binaryMessenger, CHANNEL_NAME)
        methodChannel.setMethodCallHandler(this)
        channel = methodChannel
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        attachedToEngine.set(false)
        channel?.setMethodCallHandler(null)
        channel = null

        pendingPick.getAndSet(null)?.cancelled?.set(true)
        activeInspectionCancel.getAndSet(null)?.set(true)

        ioExecutor?.shutdownNow()
        ioExecutor = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        attachActivity(binding)
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        attachActivity(binding)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        // Keep pendingPick intact across configuration changes so the reattached activity receives
        // onActivityResult without stale or lost replies.
        detachActivityListenersOnly()
    }

    override fun onDetachedFromActivity() {
        detachActivityListenersOnly()
        val orphaned = pendingPick.getAndSet(null)
        if (orphaned != null) {
            orphaned.cancelled.set(true)
            replyCancelled(orphaned)
        }
    }

    private fun attachActivity(binding: ActivityPluginBinding) {
        detachActivityListenersOnly()
        activityBinding = binding
        activity = binding.activity
        binding.addActivityResultListener(this)
    }

    private fun detachActivityListenersOnly() {
        activityBinding?.removeActivityResultListener(this)
        activityBinding = null
        activity = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            METHOD_PICK_AND_IMPORT -> handlePickAndImport(result)
            METHOD_RELEASE_SOURCE -> handleReleaseSource(call, result)
            else -> result.notImplemented()
        }
    }

    private fun handlePickAndImport(result: MethodChannel.Result) {
        val currentActivity = activity
        if (currentActivity == null) {
            result.error("NO_ACTIVITY", "Import picker requires an active foreground activity", null)
            return
        }

        val request = PendingPickRequest(
            requestId = nextRequestId.getAndIncrement(),
            result = result,
        )
        if (!pendingPick.compareAndSet(null, request)) {
            result.error("PICKER_ALREADY_ACTIVE", "A document picker session is already active", null)
            return
        }

        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }

        try {
            currentActivity.startActivityForResult(intent, REQUEST_CODE_OPEN_LREC)
        } catch (_: RuntimeException) {
            if (pendingPick.compareAndSet(request, null)) {
                result.error("PICKER_LAUNCH_FAILED", "Unable to launch system document picker", null)
            }
        }
    }

    private fun handleReleaseSource(call: MethodCall, result: MethodChannel.Result) {
        val sourceRef = call.argument<String>("sourceRef")
        if (sourceRef.isNullOrBlank()) {
            result.error("INVALID_ARGS", "sourceRef must be non-empty", null)
            return
        }
        val executor = ioExecutor
        if (executor == null || executor.isShutdown) {
            result.error("ENGINE_DETACHED", "Import plugin is detached", null)
            return
        }
        executor.execute {
            val released = sourceRegistry.release(sourceRef)
            postToMainIfAttached {
                result.success(released)
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_CODE_OPEN_LREC) {
            return false
        }

        val request = pendingPick.getAndSet(null) ?: return true

        if (resultCode != Activity.RESULT_OK || data == null) {
            replyCancelled(request)
            return true
        }

        val uris = extractSelectedUriStrings(data)
        if (uris.isEmpty()) {
            replyCancelled(request)
            return true
        }

        val executor = ioExecutor
        if (executor == null || executor.isShutdown || !attachedToEngine.get()) {
            request.cancelled.set(true)
            return true
        }

        val cancelFlag = request.cancelled
        activeInspectionCancel.set(cancelFlag)

        executor.execute {
            try {
                val batch = sourceRegistry.registerBatch(
                    uriStrings = uris,
                    cancellationCheck = { cancelFlag.get() || !attachedToEngine.get() },
                )
                postToMainIfAttached {
                    if (attachedToEngine.get()) {
                        request.result.success(batch.toChannelMap())
                    }
                }
            } catch (_: Throwable) {
                postToMainIfAttached {
                    if (attachedToEngine.get()) {
                        request.result.error(
                            "IMPORT_FAILED",
                            "Failed to inspect selected document batch",
                            null,
                        )
                    }
                }
            } finally {
                activeInspectionCancel.compareAndSet(cancelFlag, null)
            }
        }

        return true
    }

    private fun replyCancelled(request: PendingPickRequest) {
        val cancelledBatch = LrecImportBatchResult(
            status = LrecImportBatchStatus.CANCELLED,
            items = emptyList(),
            requestedCount = 0,
            truncatedCount = 0,
        )
        postToMainIfAttached {
            if (attachedToEngine.get()) {
                request.result.success(cancelledBatch.toChannelMap())
            }
        }
    }

    private fun postToMainIfAttached(block: () -> Unit) {
        if (!attachedToEngine.get()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post {
                if (attachedToEngine.get()) {
                    block()
                }
            }
        }
    }

    companion object {
        const val CHANNEL_NAME = "com.example.lrecconverter/import"
        const val METHOD_PICK_AND_IMPORT = "pickAndImportLrec"
        const val METHOD_RELEASE_SOURCE = "releaseSource"
        const val REQUEST_CODE_OPEN_LREC = 44109

        internal fun extractSelectedUriStrings(data: Intent): List<String> {
            val collected = LinkedHashSet<String>()
            val clipData = data.clipData
            if (clipData != null) {
                for (i in 0 until clipData.itemCount) {
                    val uri: Uri? = clipData.getItemAt(i)?.uri
                    if (uri != null) {
                        collected.add(uri.toString())
                    }
                }
            }
            val singleData = data.data
            if (singleData != null) {
                collected.add(singleData.toString())
            }
            return collected.toList()
        }
    }
}
