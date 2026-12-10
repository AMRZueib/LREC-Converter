package com.example.lrecconverter.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Opaque completion event emitted once per session/group when terminal with >= 1 succeeded output.
 */
data class CompletionEvent(
    val groupKey: String,
    val attemptId: String,
)

/**
 * Pure transition tracker that detects terminal group completions from live active attempts
 * without re-notifying from cold historical snapshots.
 */
class CompletionTransitionTracker(
    private val maxTrackedNotifiedGroups: Int = DEFAULT_MAX_NOTIFIED_GROUPS,
) {
    private val lock = Any()
    private val knownActiveGroupByAttempt = LinkedHashMap<String, String>()
    private val notifiedGroups = LinkedHashSet<String>()

    /**
     * Evaluates a full snapshot of attempts and returns any newly completed groups
     * that have at least one succeeded output and no active siblings.
     */
    fun onSnapshot(attempts: List<AttemptSnapshot>): List<CompletionEvent> = synchronized(lock) {
        val eligibleAttempts = attempts.filter { attempt ->
            attempt.attemptId.isNotBlank() &&
                attempt.jobId.isNotBlank() &&
                isRealSource(attempt.sourceRef)
        }

        val currentAttemptIds = HashSet<String>(eligibleAttempts.size)
        val grouped = LinkedHashMap<String, MutableList<AttemptSnapshot>>()
        val nextActiveByAttempt = LinkedHashMap<String, String>()

        for (attempt in eligibleAttempts) {
            currentAttemptIds.add(attempt.attemptId)
            val groupKey = groupKeyFor(attempt.jobId) + ":" + attempt.sourceRef
            grouped.getOrPut(groupKey) { mutableListOf() }.add(attempt)
            if (!attempt.state.isTerminal) {
                nextActiveByAttempt[attempt.attemptId] = groupKey
            }
        }

        // Track groups whose previously known-active attempt disappeared from the snapshot.
        val vanishedActiveGroups = HashSet<String>()
        for ((attemptId, groupKey) in knownActiveGroupByAttempt) {
            if (attemptId !in currentAttemptIds) {
                vanishedActiveGroups.add(groupKey)
            }
        }

        val events = mutableListOf<CompletionEvent>()
        for ((groupKey, groupAttempts) in grouped) {
            if (groupKey in notifiedGroups) continue

            val hasActiveSibling = groupAttempts.any { !it.state.isTerminal }
            if (hasActiveSibling) continue

            val hasTransitionedFromActive = groupKey in vanishedActiveGroups ||
                groupAttempts.any { it.attemptId in knownActiveGroupByAttempt && it.state.isTerminal }
            if (!hasTransitionedFromActive) continue

            val succeededAttempt = selectSucceededAttempt(groupAttempts) ?: continue
            recordNotifiedGroup(groupKey)
            events.add(
                CompletionEvent(
                    groupKey = groupKey,
                    attemptId = succeededAttempt.attemptId,
                ),
            )
        }

        knownActiveGroupByAttempt.clear()
        knownActiveGroupByAttempt.putAll(nextActiveByAttempt)
        return events
    }

    fun reset() = synchronized(lock) {
        knownActiveGroupByAttempt.clear()
        notifiedGroups.clear()
    }

    private fun recordNotifiedGroup(groupKey: String) {
        if (notifiedGroups.size >= maxTrackedNotifiedGroups) {
            val iterator = notifiedGroups.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        notifiedGroups.add(groupKey)
    }

    private fun selectSucceededAttempt(groupAttempts: List<AttemptSnapshot>): AttemptSnapshot? {
        val succeeded = groupAttempts.filter { it.state == AttemptState.SUCCEEDED }
        if (succeeded.isEmpty()) return null
        return succeeded.firstOrNull { it.jobId.endsWith("_mp4", ignoreCase = true) }
            ?: succeeded.first()
    }

    companion object {
        private const val DEFAULT_MAX_NOTIFIED_GROUPS = 512
        private const val REAL_SOURCE_PREFIX = "src_"
        private val BOTH_JOB_ID_REGEX = Regex("^both_([0-9a-zA-Z]+)_([0-9a-zA-Z]+)_(?:mp4|mp3)$")

        fun isRealSource(sourceRef: String): Boolean = sourceRef.startsWith(REAL_SOURCE_PREFIX)

        fun groupKeyFor(jobId: String): String {
            val match = BOTH_JOB_ID_REGEX.matchEntire(jobId)
            return if (match != null) {
                "group:both_${match.groupValues[1]}_${match.groupValues[2]}"
            } else {
                "single:$jobId"
            }
        }
    }
}

/**
 * Coordinates snapshot observation on the state thread and completion notification posting on main.
 */
class CompletionNotificationCoordinator(
    context: Context,
    private val mainActivityClass: Class<*>,
    @DrawableRes private val smallIconRes: Int = android.R.drawable.stat_sys_download_done,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val tracker: CompletionTransitionTracker = CompletionTransitionTracker(),
) {
    private val appContext = context.applicationContext

    /**
     * Call on the adapter/state thread for every full BridgeSnapshot update.
     */
    fun onSnapshot(attempts: List<AttemptSnapshot>, isArabic: Boolean) {
        val events = tracker.onSnapshot(attempts)
        if (events.isEmpty()) return

        mainHandler.post {
            for (event in events) {
                CompletionNotifications.postCompletionNotification(
                    context = appContext,
                    mainActivityClass = mainActivityClass,
                    event = event,
                    smallIconRes = smallIconRes,
                    isArabic = isArabic,
                )
            }
        }
    }

    fun resetSession() {
        tracker.reset()
    }
}

/**
 * Static completion notification channel, permission gate, PendingIntent builder,
 * and controlled pending-save attempt store.
 */
object CompletionNotifications {
    const val COMPLETION_CHANNEL_ID = "lrec_conversion_completion"
    const val COMPLETION_NOTIFICATION_TAG = "lrec_conversion_completion"
    const val EXPORT_CHANNEL_NAME = "com.example.lrecconverter/export"
    const val METHOD_GET_PENDING_SAVE_ATTEMPT = "getPendingSaveAttempt"
    const val ACTION_OPEN_COMPLETED_ATTEMPT = "com.example.lrecconverter.action.OPEN_COMPLETED_ATTEMPT"
    const val EXTRA_ATTEMPT_ID = "com.example.lrecconverter.extra.ATTEMPT_ID"

    private const val CHANNEL_NAME = "Completed conversions"
    private const val CHANNEL_DESCRIPTION = "Alerts when a media conversion finishes and is ready to save."
    private const val GENERIC_TITLE = "Conversion complete"
    private const val GENERIC_BODY = "Your converted media is ready to save."

    private val CONTROLLED_ATTEMPT_ID_REGEX = Regex("^[A-Za-z0-9_:-]{1,128}$")
    private val pendingLock = Any()
    private var pendingAttemptId: String? = null

    /**
     * Creates or updates the dedicated static completion channel (minSdk 26+).
     */
    fun ensureChannel(context: Context) {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(COMPLETION_CHANNEL_ID)
        if (existing != null) return

        val channel = NotificationChannel(
            COMPLETION_CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = CHANNEL_DESCRIPTION
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * Checks POST_NOTIFICATIONS runtime permission on API 33+ and app-level notification enablement.
     */
    fun canPostCompletionNotifications(context: Context): Boolean {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    /**
     * Posts a private, filename-free completion notification with a single immutable explicit PendingIntent.
     * Returns true if posted, false if gated by permissions or disabled notifications.
     */
    @SuppressLint("MissingPermission") // Guarded by canPostCompletionNotifications(appContext) below.
    fun postCompletionNotification(
        context: Context,
        mainActivityClass: Class<*>,
        event: CompletionEvent,
        @DrawableRes smallIconRes: Int = android.R.drawable.stat_sys_download_done,
        isArabic: Boolean = false,
    ): Boolean {
        val appContext = context.applicationContext
        if (!canPostCompletionNotifications(appContext)) return false
        if (!isControlledAttemptId(event.attemptId)) return false

        ensureChannel(appContext)

        val launchIntent = Intent(appContext, mainActivityClass).apply {
            data = android.net.Uri.fromParts("lrec-completion", event.attemptId, null)
            action = ACTION_OPEN_COMPLETED_ATTEMPT
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ATTEMPT_ID, event.attemptId)
        }

        val requestCode = event.groupKey.hashCode()
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification = NotificationCompat.Builder(appContext, COMPLETION_CHANNEL_ID)
            .setSmallIcon(smallIconRes)
            .setContentTitle(if (isArabic) "اكتمل التحويل" else GENERIC_TITLE)
            .setContentText(if (isArabic) "الملفات جاهزة للحفظ" else GENERIC_BODY)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .addAction(smallIconRes, if (isArabic) "حفظ النتائج" else "Save results", pendingIntent)
            .build()

        NotificationManagerCompat.from(appContext).notify(
            COMPLETION_NOTIFICATION_TAG,
            requestCode,
            notification,
        )
        return true
    }

    /**
     * Validates and captures an opaque attempt ID from our controlled notification Intent.
     * Clears the extra from the Intent so configuration changes do not re-ingest it.
     */
    fun capturePendingSaveAttempt(
        intent: Intent?,
        isSavedInstanceRecreation: Boolean = false,
    ): String? {
        if (isSavedInstanceRecreation || intent == null) return null
        if (intent.action != ACTION_OPEN_COMPLETED_ATTEMPT) return null

        val rawAttemptId = runCatching { intent.getStringExtra(EXTRA_ATTEMPT_ID) }.getOrNull()
        intent.removeExtra(EXTRA_ATTEMPT_ID)
        if (!isControlledAttemptId(rawAttemptId)) return null

        synchronized(pendingLock) {
            pendingAttemptId = rawAttemptId
        }
        return rawAttemptId
    }

    /**
     * Returns and clears the pending attempt ID for single-use consumption by Flutter.
     */
    fun consumePendingSaveAttempt(): String? = synchronized(pendingLock) {
        val current = pendingAttemptId
        pendingAttemptId = null
        current
    }

    fun isControlledAttemptId(attemptId: String?): Boolean =
        attemptId != null && CONTROLLED_ATTEMPT_ID_REGEX.matches(attemptId)
}
