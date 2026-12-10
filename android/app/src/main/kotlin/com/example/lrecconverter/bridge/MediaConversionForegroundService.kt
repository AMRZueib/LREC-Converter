package com.example.lrecconverter.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.Locale

/**
 * Non-exported, START_NOT_STICKY foreground service for media conversion.
 *
 * - Started only via explicit user-visible queue action (never on boot or background auto-restart).
 * - Android 35+ (API 35+): uses `FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING`.
 * - Android 29-34: falls back to `FOREGROUND_SERVICE_TYPE_DATA_SYNC`.
 * - Android 26-28: uses 2-argument `startForeground(id, notification)`.
 * - Detached from Recents/task UI (`onTaskRemoved` does not stop active conversion).
 * - Public/lock screen notification never exposes source names, paths, or output names.
 */
class MediaConversionForegroundService : Service() {

    private lateinit var notificationManager: NotificationManager
    private var adapter: BridgeForegroundAdapter? = null
    @Volatile private var activeLocale: Locale = Locale.getDefault()
    private var isForegroundActive = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        activeLocale = resolveLocale()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_CANCEL_CURRENT) {
            val jobId = intent.getStringExtra(EXTRA_JOB_ID)
            val attemptId = intent.getStringExtra(EXTRA_ATTEMPT_ID)
            val hostEpoch = intent.getLongExtra(EXTRA_HOST_EPOCH, -1L)
            adapter?.requestCancelFromNotification(jobId, attemptId, hostEpoch)
            if (adapter == null) stopSelf(startId)
            return START_NOT_STICKY
        }

        // Allow caller/controller to pass a stable locale tag without blocking main thread on DB/DataStore.
        intent?.getStringExtra(EXTRA_LOCALE_TAG)?.takeIf { it.isNotBlank() }?.let { tag ->
            activeLocale = Locale.forLanguageTag(tag)
            ensureChannel()
        }

        val initialNotification = buildNotification(state = null)
        startForegroundCompat(initialNotification)

        val bridge = BridgeServiceRegistry.bridgePort
        if (bridge == null) {
            // No host registered; stop cleanly without leaving a dangling FGS.
            stopForegroundCompat()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (adapter == null) {
            val completion = BridgeServiceRegistry.mainActivityClass?.let {
                CompletionNotificationCoordinator(this, it)
            }
            adapter = BridgeForegroundAdapter(
                bridge = bridge,
                onStateForNotification = { state ->
                    mainHandler.post {
                        if (isForegroundActive) {
                            notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
                        }
                    }
                },
                onSnapshotForCompletion = { snapshot ->
                    completion?.onSnapshot(snapshot.attempts, activeLocale.language == "ar")
                },
                onStopRequested = {
                    mainHandler.post {
                        val active = adapter ?: return@post
                        if (active.isSafeToStop()) {
                            active.onForegroundStopping()
                            stopForegroundCompat()
                            stopSelf(latestStartId)
                        }
                    }
                }
            ).also { it.attach() }
        }

        // Enable head-claim permit ONLY after startForeground() has succeeded.
        adapter?.onForegroundStarted()

        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Recents / task UI detachment must NOT stop an active conversion service.
        super.onTaskRemoved(rootIntent)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 14+/15+ mediaProcessing timeout:
        // Hold new claims, cooperatively cancel active attempt unless past commit, and stop within deadline.
        adapter?.onTimeout()
        stopForegroundCompat()
        stopSelf(startId)
    }

    override fun onDestroy() {
        adapter?.onForegroundStopping()
        adapter?.detach()
        adapter = null
        isForegroundActive = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(notification: Notification) {
        if (isForegroundActive) {
            notificationManager.notify(NOTIFICATION_ID, notification)
            return
        }
        when {
            Build.VERSION.SDK_INT >= 35 -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            }
            else -> {
                @Suppress("DEPRECATION")
                startForeground(NOTIFICATION_ID, notification)
            }
        }
        isForegroundActive = true
    }

    private fun stopForegroundCompat() {
        if (!isForegroundActive) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        isForegroundActive = false
    }

    private fun ensureChannel() {
        val strings = NotificationStrings.forLocale(activeLocale)
        val channel = NotificationChannel(
            CHANNEL_ID,
            strings.channelName,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = strings.channelDescription
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(state: ServiceNotificationState?): Notification {
        val strings = NotificationStrings.forLocale(activeLocale)
        val isArabic = NotificationStrings.isArabicLocale(activeLocale)

        val bodyText = if (state == null) {
            strings.genericOngoingBody
        } else {
            strings.progressBody(state, isArabic)
        }

        val publicVersion = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(strings.title)
            .setContentText(strings.publicLockScreenBody)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(strings.title)
            .setContentText(bodyText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)

        createMainActivityPendingIntent()?.let { builder.setContentIntent(it) }

        val pct = state?.progress
        if (pct != null) {
            builder.setProgress(100, pct, false)
        } else {
            builder.setProgress(0, 0, true)
        }

        if (state?.activeJobId != null &&
            state.activeAttemptId != null &&
            state.activeState == AttemptState.RUNNING
        ) {
            val cancelIntent = Intent(this, MediaConversionForegroundService::class.java).apply {
                action = ACTION_CANCEL_CURRENT
                data = Uri.Builder().scheme("lrec").authority("cancel")
                    .appendPath(state.hostEpoch.toString()).appendPath(state.activeJobId)
                    .appendPath(state.activeAttemptId).build()
                putExtra(EXTRA_JOB_ID, state.activeJobId)
                putExtra(EXTRA_ATTEMPT_ID, state.activeAttemptId)
                putExtra(EXTRA_HOST_EPOCH, state.hostEpoch)
            }
            val cancelPendingIntent = PendingIntent.getService(
                this,
                REQUEST_CODE_CANCEL,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                Notification.Action.Builder(
                    null,
                    strings.cancelActionLabel,
                    cancelPendingIntent
                ).build()
            )
        }

        return builder.build()
    }

    private fun createMainActivityPendingIntent(): PendingIntent? {
        val activityClass = BridgeServiceRegistry.mainActivityClass ?: return null
        val intent = Intent(this, activityClass).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            REQUEST_CODE_OPEN_APP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun resolveLocale(): Locale {
        return BridgeServiceRegistry.preferredLocaleProvider?.invoke()
            ?: resources.configuration.locales.get(0)
            ?: Locale.getDefault()
    }

    companion object {
        const val CHANNEL_ID = "lrec_media_conversion"
        const val NOTIFICATION_ID = 4101

        const val ACTION_START_CONVERSION = "com.example.lrecconverter.bridge.action.START_CONVERSION"
        const val ACTION_CANCEL_CURRENT = "com.example.lrecconverter.bridge.action.CANCEL_CURRENT"

        const val EXTRA_JOB_ID = "extra_job_id"
        const val EXTRA_ATTEMPT_ID = "extra_attempt_id"
        const val EXTRA_HOST_EPOCH = "extra_host_epoch"
        const val EXTRA_LOCALE_TAG = "extra_locale_tag"

        private const val REQUEST_CODE_OPEN_APP = 1001
        private const val REQUEST_CODE_CANCEL = 1002

        /**
         * Explicit start helper for `MainActivity` or attached Flutter plugin
         * after journaled queue admission on user tap.
         */
        fun startConversionService(context: Context, localeTag: String? = null) {
            val intent = Intent(context, MediaConversionForegroundService::class.java).apply {
                action = ACTION_START_CONVERSION
                if (!localeTag.isNullOrBlank()) {
                    putExtra(EXTRA_LOCALE_TAG, localeTag)
                }
            }
            context.startForegroundService(intent)
        }
    }
}

/**
 * Process-level registry connecting [MediaConversionForegroundService] to the
 * single-process [BridgeHost] and [MainActivity] without coupling to Flutter's EventSink.
 */
object BridgeServiceRegistry {
    @Volatile
    var bridgePort: ConversionBridgePort? = null

    @Volatile
    var mainActivityClass: Class<*>? = null

    @Volatile
    var preferredLocaleProvider: (() -> Locale?)? = null
}
