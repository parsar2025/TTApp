package com.ttapp.integration

import android.app.Notification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
    fun runningNotificationConfiguresPublicNowBarWithoutTickingChronometer() {
        val notification = TrackerNotification.buildNotification(
            context = context,
            title = "Deep Work",
            elapsedMs = 3_723_000L,
            running = true,
            revealElapsed = false
        )

        assertEquals(TrackerNotification.CHANNEL, notification.channelId)
        assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
        assertEquals(Notification.CATEGORY_STOPWATCH, notification.category)
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertFalse(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, true))
        assertFalse(notification.extras.getBoolean(Notification.EXTRA_SHOW_WHEN, true))
        assertEquals("Deep Work", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Running", notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(1, notification.extras.getInt("android.ongoingActivityNoti.style"))
        assertEquals("Deep Work", notification.extras.getString("android.ongoingActivityNoti.nowbarPrimaryInfo"))
        assertEquals("Running", notification.extras.getString("android.ongoingActivityNoti.nowbarSecondaryInfo"))
        assertFalse(notification.extras.containsKey("android.ongoingActivityNoti.chronometerRemoteView"))
        assertEquals(listOf("Pause", "Show Time", "Stop"), notification.actions.map { it.title.toString() })

        val publicVersion = requireNotNull(notification.publicVersion)
        assertEquals("Deep Work", publicVersion.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Running", publicVersion.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(3, publicVersion.actions.size)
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
        assertEquals("Paused", paused.extras.getString("android.ongoingActivityNoti.nowbarSecondaryInfo"))
        assertEquals(listOf("Continue", "Show Time", "Stop"), paused.actions.map { it.title.toString() })

        val revealed = TrackerNotification.buildNotification(
            context = context,
            title = "Reading",
            elapsedMs = 3_723_000L,
            running = true,
            revealElapsed = true
        )
        assertEquals("Elapsed 01:02:03", revealed.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("Elapsed 01:02:03", revealed.extras.getString("android.ongoingActivityNoti.nowbarSecondaryInfo"))
        assertNotNull(revealed.publicVersion)
        assertEquals("Elapsed 01:02:03", revealed.publicVersion!!.extras.getString(Notification.EXTRA_TEXT))
    }
}
