package com.example.lrecconverter.bridge

import java.util.Locale

/**
 * Safe, generic notification strings in English and Arabic.
 * Never includes source file names, paths, or output names.
 */
data class LocalizedNotificationText(
    val channelName: String,
    val channelDescription: String,
    val title: String,
    val genericOngoingBody: String,
    val publicLockScreenBody: String,
    val cancelActionLabel: String,
    val cancellingBody: String
) {
    fun progressBody(state: ServiceNotificationState, isArabic: Boolean): String {
        if (state.activeState == AttemptState.CANCELLING) {
            return cancellingBody
        }
        val remaining = state.totalRemaining
        val pct = state.progress
        return if (isArabic) {
            when {
                pct != null && remaining > 1 -> "جارٍ التحويل ($pct%) • المتبقي $remaining"
                pct != null -> "جارٍ التحويل ($pct%)"
                remaining > 1 -> "جارٍ التحويل • المتبقي $remaining"
                else -> genericOngoingBody
            }
        } else {
            when {
                pct != null && remaining > 1 -> "Converting ($pct%) • $remaining remaining"
                pct != null -> "Converting ($pct%)"
                remaining > 1 -> "Converting • $remaining remaining"
                else -> genericOngoingBody
            }
        }
    }
}

object NotificationStrings {

    fun forLocale(locale: Locale): LocalizedNotificationText {
        return if (isArabicLocale(locale)) ARABIC else ENGLISH
    }

    fun isArabicLocale(locale: Locale): Boolean =
        locale.language.equals("ar", ignoreCase = true)

    private val ENGLISH = LocalizedNotificationText(
        channelName = "Media Conversion",
        channelDescription = "Shows active media conversion progress",
        title = "Media Conversion",
        genericOngoingBody = "Converting media…",
        publicLockScreenBody = "Media conversion in progress",
        cancelActionLabel = "Cancel",
        cancellingBody = "Cancelling current conversion…"
    )

    private val ARABIC = LocalizedNotificationText(
        channelName = "تحويل الوسائط",
        channelDescription = "يعرض تقدم تحويل الوسائط النشط",
        title = "تحويل الوسائط",
        genericOngoingBody = "جارٍ تحويل الوسائط…",
        publicLockScreenBody = "جارٍ تحويل الوسائط",
        cancelActionLabel = "إلغاء",
        cancellingBody = "جارٍ إلغاء التحويل الحالي…"
    )
}
