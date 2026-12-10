package com.example.lrecconverter.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class NotificationStringsTest {

    @Test
    fun englishAndArabicTextsAreGenericAndSafe() {
        val state = ServiceNotificationState(
            hostEpoch = 1L,
            activeJobId = "job-1",
            activeAttemptId = "att-1",
            activeState = AttemptState.RUNNING,
            progress = 42,
            queuedCount = 2,
            runningCount = 1,
            cancellingCount = 0
        )

        val en = NotificationStrings.forLocale(Locale.ENGLISH)
        val enBody = en.progressBody(state, isArabic = false)
        assertTrue(enBody.contains("42%"))
        assertTrue(enBody.contains("3 remaining"))
        assertFalse(en.publicLockScreenBody.contains("42%"))

        val ar = NotificationStrings.forLocale(Locale("ar"))
        val arBody = ar.progressBody(state, isArabic = true)
        assertTrue(arBody.contains("42%"))
        assertTrue(arBody.contains("3"))
        assertFalse(ar.publicLockScreenBody.contains("42%"))
    }
}
