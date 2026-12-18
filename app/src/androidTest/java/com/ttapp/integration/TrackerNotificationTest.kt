package com.ttapp.integration

import android.app.Notification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ttapp.ui.TTThemeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackerNotificationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun runningNotificationUsesHighContrastColorAndNonNullShortCriticalTextForAod() {
        val notification = TrackerNotification.buildNotification(
            context = context,
            title = "Deep Work",
            elapsedMs = 3_723_000L,
            running = true,
            revealElapsed = false,
            extraActiveCount = 1
        )

        assertEquals(TrackerNotification.CHANNEL, notification.channelId)
        assertEquals(TrackerNotification.ACCENT_COLOR, notification.color)
        assertEquals(TrackerNotification.CHIP_BG_COLOR, notification.extras.getInt("android.ongoingActivityNoti.chipBgColor"))
        assertFalse(notification.extras.getBoolean(Notification.EXTRA_COLORIZED, false))
        assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
        assertEquals(Notification.CATEGORY_STOPWATCH, notification.category)
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertFalse(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, true))
        assertEquals("Deep Work", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Running · +1 running", notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(listOf("Pause", "Show Time", "Stop"), notification.actions.map { it.title.toString() })
        assertNotNull(notification.publicVersion)
    }

    @Test
    fun pausedNotificationKeepsOngoingBarWithContinueActionAndOnDemandElapsedReveal() {
        val paused = TrackerNotification.buildNotification(
            context = context,
            title = "Reading",
            elapsedMs = 90_000L,
            running = false,
            revealElapsed = false
        )
        assertTrue((paused.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertEquals("Paused", paused.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(listOf("Continue", "Show Time", "Stop"), paused.actions.map { it.title.toString() })

        val revealed = TrackerNotification.buildNotification(
            context = context,
            title = "Reading",
            elapsedMs = 3_723_000L,
            running = true,
            revealElapsed = true
        )
        assertEquals("Elapsed 01:02:03", revealed.extras.getString(Notification.EXTRA_TEXT))
        assertNotNull(revealed.publicVersion)
    }

    @Test
    fun allFourThemesSyncNotificationAccentAndChipColorsWithoutColorizedDisqualification() {
        val seenAccents = mutableSetOf<Int>()
        for (theme in TTThemeId.entries) {
            val n = TrackerNotification.buildNotification(
                context = context,
                title = "Focus",
                elapsedMs = 120_000L,
                running = true,
                revealElapsed = false,
                appTheme = theme
            )
            assertEquals(theme.notifAccentColor, n.color)
            assertEquals(theme.notifChipBgColor, n.extras.getInt("android.ongoingActivityNoti.chipBgColor"))
            assertFalse(n.extras.getBoolean(Notification.EXTRA_COLORIZED, false))
            seenAccents.add(n.color)
        }
        assertEquals(4, seenAccents.size)
    }
}
