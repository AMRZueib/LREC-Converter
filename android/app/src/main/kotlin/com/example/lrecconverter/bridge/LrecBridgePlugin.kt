package com.example.lrecconverter.bridge

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import com.example.lrecconverter.importing.AndroidContentSourceGateway
import com.example.lrecconverter.importing.AndroidSourceRegistry
import com.example.lrecconverter.importing.SharedPreferencesSourceUriPersistence
import com.example.lrecconverter.persistence.room.LrecDatabase
import com.example.lrecconverter.persistence.room.RoomAttemptJournal
import com.example.lrecconverter.preferences.AppLanguage
import com.example.lrecconverter.preferences.AppearanceMode
import com.example.lrecconverter.preferences.PreferencesRepository
import com.example.lrecconverter.preferences.lrecPreferencesDataStore
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking

/**
 * FlutterPlugin adapter for the Batch 04 native bridge.
 *
 * Delegates all state management and conversion work to a process-owned [BridgeHost]
 * so detaching a FlutterEngine unregisters channel handlers and the active EventSink
 * without terminating in-flight conversions.
 */
class LrecBridgePlugin(
    private val openNotificationSettings: (() -> Unit)? = null,
) :
    FlutterPlugin,
    MethodChannel.MethodCallHandler,
    EventChannel.StreamHandler {

    private var methodChannel: MethodChannel? = null
    private var eventChannel: EventChannel? = null
    @Volatile
    private var context: Context? = null
    private var activePublisher: EventPublisher? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext

        val methods = MethodChannel(binding.binaryMessenger, BridgeContract.METHOD_CHANNEL_NAME)
        methods.setMethodCallHandler(this)
        methodChannel = methods

        val events = EventChannel(binding.binaryMessenger, BridgeContract.EVENT_CHANNEL_NAME)
        events.setStreamHandler(this)
        eventChannel = events
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        methodChannel?.setMethodCallHandler(null)
        methodChannel = null

        eventChannel?.setStreamHandler(null)
        eventChannel = null

        activePublisher?.let { publisher ->
            stateExecutor.execute { sharedHost?.detachPublisher(publisher) }
        }
        activePublisher = null
        context = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        if (call.method == "openConversionNotifications" && openNotificationSettings != null) {
            openNotificationSettings.invoke()
            result.success(null)
            return
        }
        val appContext = context
        if (appContext == null) {
            result.error(BridgeContract.ERR_INVALID_REQUEST, "Bridge host is not attached.", null)
            return
        }

        val args = (call.arguments as? Map<*, *>) ?: run {
            result.error(
                BridgeContract.ERR_INVALID_REQUEST,
                "Arguments must be a map.",
                null,
            )
            return
        }

        stateExecutor.execute {
            try {
                handleCall(appContext, call, args, result)
            } catch (e: BridgeRequestException) {
                result.error(e.code, e.message, null)
            } catch (_: Exception) {
                result.error("STORAGE_UNAVAILABLE", "Local storage is unavailable.", null)
            }
        }
    }

    private fun handleCall(
        appContext: Context,
        call: MethodCall,
        args: Map<*, *>,
        result: MethodChannel.Result,
    ) {
        if (call.method == "getPreferences" || call.method == "updatePreferences") {
            val repository = PreferencesRepository(appContext.lrecPreferencesDataStore)
            val preferences = runBlocking {
                if (call.method == "updatePreferences") {
                    repository.updatePreferences(
                        appearance = (args["appearance"] as? String)?.let(AppearanceMode::fromWireOrDefault),
                        language = (args["language"] as? String)?.let(AppLanguage::fromWireOrDefault),
                        setupComplete = args["setupComplete"] as? Boolean,
                        setupSkipped = args["setupSkipped"] as? Boolean,
                        automaticGithubUpdates = args["automaticGithubUpdates"] as? Boolean,
                        lastGithubCheckMs = (args["lastGithubCheckMs"] as? Number)?.toLong(),
                    )
                }
                repository.loadSnapshot()
            }
            appLanguage = preferences.language
            result.success(preferences.toWireMap())
            return
        }
        val bridgeHost = getOrCreateHost(appContext)
            when (call.method) {
                BridgeContract.METHOD_GET_CAPABILITIES -> {
                    result.success(bridgeHost.getCapabilities(args).toWireMap())
                }

                BridgeContract.METHOD_ENQUEUE_CONVERSION -> {
                    val admitted = bridgeHost.enqueueConversion(args)
                    if (!admitted.state.isTerminal) {
                        startForegroundForQueue(appContext, bridgeHost)
                    }
                    result.success(admitted.toWireMap())
                }

                BridgeContract.METHOD_GET_SNAPSHOT -> {
                    result.success(bridgeHost.getSnapshot(args).toWireMap())
                }

                BridgeContract.METHOD_CANCEL_OPERATION -> {
                    result.success(bridgeHost.cancelOperation(args).toWireMap())
                }

                "resumeQueue" -> {
                    BridgeContract.requireSupportedVersion(args)
                    startForegroundForQueue(appContext, bridgeHost)
                    result.success(mapOf("ok" to true))
                }

                "removeHistoryRecord" -> {
                    bridgeHost.removeHistoryRecord(args)
                    result.success(mapOf("ok" to true))
                }

                else -> result.notImplemented()
            }
    }

    private fun startForegroundForQueue(appContext: Context, bridgeHost: BridgeHost) {
        val language = appLanguage
        val locale = if (language == AppLanguage.SYSTEM) {
            appContext.resources.configuration.locales.get(0)
        } else {
            Locale.forLanguageTag(language.wireValue)
        }
        try {
            MediaConversionForegroundService.startConversionService(appContext, locale.toLanguageTag())
        } catch (_: RuntimeException) {
            bridgeHost.holdQueue()
            throw BridgeRequestException("BACKGROUND_START_FAILED", "Bring the app to the foreground and resume the queue.")
        }
    }

    override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
        val appContext = context ?: return
        val publisher = EventPublisher { payload ->
            mainHandler.post { if (context === appContext) events.success(payload) }
        }
        activePublisher = publisher
        stateExecutor.execute {
            try {
                getOrCreateHost(appContext).attachPublisher(publisher)
            } catch (_: Exception) {
                mainHandler.post {
                    if (context === appContext) events.error("STORAGE_UNAVAILABLE", "Local storage is unavailable.", null)
                }
            }
        }
    }

    override fun onCancel(arguments: Any?) {
        activePublisher?.let { publisher ->
            stateExecutor.execute { sharedHost?.detachPublisher(publisher) }
        }
        activePublisher = null
    }

    companion object {
        private val hostInitLock = Any()
        private val stateExecutor = Executors.newSingleThreadExecutor()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var appLanguage = AppLanguage.SYSTEM

        @Volatile
        private var sharedHost: BridgeHost? = null
        private var sharedImportRegistry: AndroidSourceRegistry? = null

        internal fun importRegistry(context: Context): AndroidSourceRegistry =
            synchronized(hostInitLock) {
                sharedImportRegistry ?: AndroidSourceRegistry(
                    gateway = AndroidContentSourceGateway(context.contentResolver),
                    inspector = RepoLrecContentInspector(),
                    persistence = SharedPreferencesSourceUriPersistence(context),
                ).also { sharedImportRegistry = it }
            }

        internal fun playbackSnapshot(): BridgeSnapshot =
            checkNotNull(sharedHost).getSnapshot(mapOf("version" to BridgeContract.CONTRACT_VERSION))

        private fun getOrCreateHost(appContext: Context): BridgeHost {
            sharedHost?.let { return it }
            synchronized(hostInitLock) {
                sharedHost?.let { return it }
                val isDebuggable =
                    (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
                val hostEpoch = System.currentTimeMillis()
                val privateRoot = File(
                    File(appContext.cacheDir, "lrec_bridge_output"),
                    hostEpoch.toString(),
                )
                val registry = importRegistry(appContext)
                val outputStorage = OutputStorage(appContext.filesDir)
                val commitJournal = FileCommitJournal(appContext.filesDir)
                val journal = RoomAttemptJournal(LrecDatabase.create(appContext))
                val restored = journal.loadBoundedReopen(
                    commitJournal = commitJournal, outputStorage = outputStorage,
                )
                outputStorage.cleanupOwnedStagingAndPlaceholders()
                restored.snapshots.filter { it.state.isTerminal }.forEach {
                    commitJournal.removeCommit(it.attemptId)
                }
                val syntheticWorker = SyntheticConversionWorker(privateRoot)
                val importedWorker = ImportedLrecConversionWorker(
                    sourceOpener = registry,
                    inspector = RepoLrecContentInspector(),
                    codecPorts = RepoCodecPortFactory(),
                    outputPublisher = PrivateOutputPublisher(File(appContext.filesDir, "lrec_outputs"), commitJournal),
                )
                val created = BridgeHost(
                    syntheticEnabled = isDebuggable,
                    worker = ConversionWorker { attempt, signal, callbacks ->
                        val worker = if (attempt.sourceRef in BridgeContract.ALLOWED_SYNTHETIC_SOURCES) {
                            syntheticWorker
                        } else {
                            importedWorker
                        }
                        worker.execute(attempt, signal, callbacks)
                    },
                    stateDispatcher = StateDispatcher(stateExecutor::execute),
                    hostEpoch = hostEpoch,
                    sourceAdmissionPredicate = registry::contains,
                    journal = journal,
                    restored = restored,
                    requireForegroundService = true,
                    removeOwnedOutput = { attempt ->
                        val output = attempt.result
                        output != null && attempt.sourceRef !in BridgeContract.ALLOWED_SYNTHETIC_SOURCES &&
                            outputStorage.verifyCommittedOutput(
                                attempt.attemptId, output.outputRef, output.format, output.sizeBytes
                            ) is OutputVerification.Valid &&
                            outputStorage.deleteOwnedOutput(output.outputRef, output.format).isSuccess
                    },
                )
                val bridgeArgs = mapOf("version" to BridgeContract.CONTRACT_VERSION)
                BridgeServiceRegistry.bridgePort = object : ConversionBridgePort {
                    override fun getSnapshot(): BridgeSnapshot = created.getSnapshot(bridgeArgs)
                    override fun addStateListener(listener: BridgeStateListener) = created.addStateListener(listener)
                    override fun removeStateListener(listener: BridgeStateListener) = created.removeStateListener(listener)
                    override fun setForegroundGate(gate: ForegroundExecutionGate?) = created.setForegroundGate(gate)
                    override fun resumeQueue(args: Map<String, Any?>) {
                        stateExecutor.execute { created.resumeQueue(bridgeArgs) }
                    }
                    override fun cancelOperation(args: Map<String, Any?>) {
                        stateExecutor.execute {
                            runCatching { created.cancelOperation(args + bridgeArgs) }
                        }
                    }
                    override fun holdQueue(reason: String) {
                        stateExecutor.execute { created.holdQueue() }
                    }
                }
                sharedHost = created
                return created
            }
        }
    }
}
