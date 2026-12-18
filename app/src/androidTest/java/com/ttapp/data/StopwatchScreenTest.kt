package com.ttapp.data

import android.Manifest
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ttapp.TTApp
import com.ttapp.domain.ClockSample
import com.ttapp.ui.TTTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class StopwatchScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun unlockActivity() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
        if (Build.VERSION.SDK_INT >= 27) {
            compose.activityRule.scenario.onActivity {
                it.setShowWhenLocked(true)
                it.setTurnScreenOn(true)
            }
        }
    }

    @Test
    fun openingStopwatchShowsRunningTaskAndStopSavesDisplayedTimeAndDescription() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            var sample = ClockSample(1_700_000_000_000, 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            }, minSessionDurationMs = 0L)
            val task = runBlocking {
                repo.create("Existing stopwatch").also { repo.start(it, sessionNotes = "Deep focus") }
            }
            sample = sample.copy(wallMs = sample.wallMs + 7000, elapsedMs = 8000)

            compose.setContent { TTTheme { TTApp(repo) } }
            waitForText("Existing stopwatch")
            waitForText("Pause")
            compose.onNodeWithText("Check").assertIsEnabled().performClick()
            waitForText("00:00:07")
            compose.onNodeWithText("00:00:07").assertIsDisplayed()
            compose.onNodeWithText("Stop").performClick()
            waitForText("Ready whenever you are")

            runBlocking {
                assertEquals(7000L, repo.dao.taskMs(task))
                assertEquals("Deep focus", repo.dao.allSessions().single().notes)
                assertEquals(0, repo.dao.allActiveTrackers().size)
            }
        } finally {
            compose.activityRule.scenario.close()
            db.close()
        }
    }

    @Test
    fun startingSecondTaskKeepsFirstTaskRunningSimultaneously() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            var sample = ClockSample(1_700_000_000_000, 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            }, minSessionDurationMs = 0L)
            runBlocking {
                val t1 = repo.create("Uni")
                repo.start(t1, sessionNotes = "Lecture")
            }

            compose.setContent { TTTheme { TTApp(repo) } }
            waitForText("Uni")
            compose.onNodeWithText("New task").performClick()
            compose.onNodeWithText("What are you working on?").performTextInput("Work")
            compose.onNodeWithText("Start").performClick()
            waitForText("Tracker (2)")

            runBlocking {
                assertEquals(2, repo.dao.allActiveTrackers().size)
                assertEquals(2, repo.dao.allActiveTrackers().count { it.running })
            }
        } finally {
            compose.activityRule.scenario.close()
            db.close()
        }
    }

    @Test
    fun stoppingUnderOneMinuteSessionRemovesIt() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            var sample = ClockSample(1_700_000_000_000, 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            })
            val shortTask = runBlocking {
                repo.create("Too short").also { repo.start(it) }
            }
            sample = sample.copy(wallMs = sample.wallMs + 30_000L, elapsedMs = sample.elapsedMs + 30_000L)

            compose.setContent { TTTheme { TTApp(repo) } }
            waitForText("Too short")
            compose.onNodeWithText("Stop").performClick()
            waitForText("Session under 1 min was removed.")

            runBlocking {
                assertNull(repo.dao.task(shortTask))
                assertEquals(0, repo.dao.allIntervals().size)
            }
        } finally {
            compose.activityRule.scenario.close()
            db.close()
        }
    }

    @Test
    fun homeDisplaysSessionsWithPerSessionDescriptionsAndInsightsNormalizes() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            val today = LocalDate.of(2026, 12, 18).atTime(9, 0).atZone(ZoneId.systemDefault())
            val sample = ClockSample(today.toInstant().toEpochMilli(), 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            })
            runBlocking {
                val s1 = today.toInstant().toEpochMilli()
                repo.logManualRange("Uni", "Chapter 1 summary", s1, s1 + 3_600_000L)
                repo.logManualDuration("uni", "Problem set 4", today.toLocalDate(), 1_800_000L, ZoneId.systemDefault())
            }

            compose.setContent { TTTheme { TTApp(repo) } }
            compose.onNodeWithText("Home").performClick()
            waitForText("Uni")
            waitForText("Chapter 1 summary")
            waitForText("Problem set 4")
            waitForText("Total (2 sessions)")

            compose.onNodeWithContentDescription("Insights").performClick()
            waitForText("Hours by job (normalized)")
            waitForText("1.50 h")
        } finally {
            compose.activityRule.scenario.close()
            db.close()
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(5000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
