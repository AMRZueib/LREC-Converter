package com.example.lrecconverter.playback

import android.app.Activity
import android.app.Application
import android.os.Bundle
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Flutter Android plugin exposing bounded, versioned MethodChannel/EventChannel APIs
 * for synthetic preview and committed output playback.
 */
class LrecPlaybackPlugin :
    FlutterPlugin,
    MethodChannel.MethodCallHandler,
    EventChannel.StreamHandler,
    ActivityAware {

    private var methodChannel: MethodChannel? = null
    private var eventChannel: EventChannel? = null
    private var controller: PlaybackController? = null

    private var attachedActivity: Activity? = null
    private var registeredApplication: Application? = null

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) {
            if (activity === attachedActivity) {
                controller?.onHostResumed()
            }
        }

        override fun onActivityPaused(activity: Activity) {
            if (activity === attachedActivity) {
                controller?.onHostPaused()
            }
        }

        override fun onActivityStopped(activity: Activity) {
            if (activity === attachedActivity) {
                controller?.onHostPaused()
            }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (activity === attachedActivity) {
                attachedActivity = null
            }
        }
    }

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        val playbackController = PlaybackController(
            appContext = binding.applicationContext,
            textureRegistry = binding.textureRegistry
        )
        controller = playbackController

        val mChannel = MethodChannel(binding.binaryMessenger, PlaybackContract.METHOD_CHANNEL)
        mChannel.setMethodCallHandler(this)
        methodChannel = mChannel

        val eChannel = EventChannel(binding.binaryMessenger, PlaybackContract.EVENT_CHANNEL)
        eChannel.setStreamHandler(this)
        eventChannel = eChannel
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        unregisterLifecycle()
        methodChannel?.setMethodCallHandler(null)
        methodChannel = null
        eventChannel?.setStreamHandler(null)
        eventChannel = null
        controller?.dispose()
        controller = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        unregisterLifecycle()
        attachedActivity = binding.activity
        val app = binding.activity.application
        registeredApplication = app
        app.registerActivityLifecycleCallbacks(lifecycleCallbacks)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        unregisterLifecycle()
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        onAttachedToActivity(binding)
    }

    override fun onDetachedFromActivity() {
        unregisterLifecycle()
    }

    override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
        controller?.setEventSink(events)
    }

    override fun onCancel(arguments: Any?) {
        controller?.setEventSink(null)
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val activeController = controller
        if (activeController == null) {
            result.error(PlaybackContract.ERR_PLAYBACK_FAILED, "Plugin not attached.", null)
            return
        }

        val args = call.arguments as? Map<*, *>
        if (args == null || !hasValidVersion(args)) {
            result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid playback request.", null)
            return
        }

        when (call.method) {
            PlaybackContract.METHOD_GET_CAPABILITIES -> {
                result.success(activeController.getCapabilities())
            }
            PlaybackContract.METHOD_OPEN_PREVIEW -> {
                val sessionId = extractSessionId(args)
                val sourceRef = extractBoundedString(args, PlaybackContract.ARG_SOURCE_REF)
                if (sessionId == null || sourceRef == null) {
                    result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid preview request.", null)
                    return
                }
                activeController.openPreview(sessionId, sourceRef, result)
            }
            PlaybackContract.METHOD_OPEN_OUTPUT -> {
                val sessionId = extractSessionId(args)
                val outputRef = extractBoundedString(args, PlaybackContract.ARG_OUTPUT_REF)
                if (sessionId == null || outputRef == null) {
                    result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid output request.", null)
                    return
                }
                activeController.openOutput(sessionId, outputRef, result)
            }
            PlaybackContract.METHOD_PLAY -> {
                val sessionId = extractSessionId(args)
                if (sessionId == null) {
                    result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid session.", null)
                    return
                }
                activeController.play(sessionId, result)
            }
            PlaybackContract.METHOD_PAUSE -> {
                val sessionId = extractSessionId(args)
                if (sessionId == null) {
                    result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid session.", null)
                    return
                }
                activeController.pause(sessionId, result)
            }
            PlaybackContract.METHOD_SEEK -> {
                val sessionId = extractSessionId(args)
                val positionMs = extractPositionMs(args)
                if (sessionId == null || positionMs == null) {
                    result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid seek request.", null)
                    return
                }
                activeController.seek(sessionId, positionMs, result)
            }
            PlaybackContract.METHOD_REPLAY -> {
                val sessionId = extractSessionId(args)
                if (sessionId == null) {
                    result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid session.", null)
                    return
                }
                activeController.replay(sessionId, result)
            }
            PlaybackContract.METHOD_CLOSE -> {
                val sessionId = extractSessionId(args)
                if (sessionId == null) {
                    result.error(PlaybackContract.ERR_INVALID_REQUEST, "Invalid session.", null)
                    return
                }
                activeController.close(sessionId, result)
            }
            else -> result.notImplemented()
        }
    }

    private fun unregisterLifecycle() {
        registeredApplication?.unregisterActivityLifecycleCallbacks(lifecycleCallbacks)
        registeredApplication = null
        attachedActivity = null
    }

    private fun hasValidVersion(args: Map<*, *>): Boolean {
        val raw = args[PlaybackContract.ARG_VERSION]
        return raw is Int && raw == PlaybackContract.PROTOCOL_VERSION ||
            raw is Long && raw == PlaybackContract.PROTOCOL_VERSION.toLong()
    }

    private fun extractSessionId(args: Map<*, *>): String? {
        val raw = args[PlaybackContract.ARG_SESSION_ID] as? String ?: return null
        if (raw.length > PlaybackContract.MAX_SESSION_ID_LENGTH) return null
        return if (PlaybackContract.SESSION_ID_REGEX.matches(raw)) raw else null
    }

    private fun extractBoundedString(args: Map<*, *>, key: String): String? {
        val raw = args[key] as? String ?: return null
        if (raw.isEmpty() || raw.length > PlaybackContract.MAX_REF_LENGTH) return null
        return raw
    }

    private fun extractPositionMs(args: Map<*, *>): Long? {
        return when (val raw = args[PlaybackContract.ARG_POSITION_MS]) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> null
        }
    }
}
