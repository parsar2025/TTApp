package com.ttapp.data

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ttapp.TTApp
import com.ttapp.domain.ClockSample
import com.ttapp.ui.TTTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StopwatchScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun openingStopwatchShowsRunningTaskAndStopSavesDisplayedTime() {
        if (Build.VERSION.SDK_INT >= 27) {
            compose.activityRule.scenario.onActivity { it.setShowWhenLocked(true) }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            var sample = ClockSample(1_700_000_000_000, 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            })
            val task = runBlocking { repo.create("Existing stopwatch").also { repo.start(it) } }
            sample = sample.copy(wallMs = sample.wallMs + 7000, elapsedMs = 8000)

            compose.setContent { TTTheme { TTApp(repo) } }
            waitForText("Existing stopwatch")
            waitForText("Pause")
            compose.onNodeWithText("Check Time").assertIsEnabled().performClick()
            waitForText("00:00:07")
            compose.onNodeWithText("00:00:07").assertIsDisplayed()
            compose.onNodeWithText("Stop session").performClick()
            waitForText("Ready whenever you are")

            runBlocking {
                assertEquals(7000L, repo.dao.taskMs(task))
                assertEquals(7000L, repo.dao.allIntervals().single().durationMs)
                assertEquals(null, repo.dao.tracking()?.taskId)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun homeSeparatesReadingTimeByDate() {
        if (Build.VERSION.SDK_INT >= 27) {
            compose.activityRule.scenario.onActivity { it.setShowWhenLocked(true) }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            val morning = java.time.LocalDate.of(2026, 11, 27).atTime(9, 0)
                .atZone(java.time.ZoneId.systemDefault())
            var sample = ClockSample(morning.toInstant().toEpochMilli(), 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            })
            runBlocking {
                val task = repo.create("Reading papers")
                for ((day, hour, hours) in listOf(Triple(0, 0, 2), Triple(0, 6, 1), Triple(1, 0, 3))) {
                    val start = morning.plusDays(day.toLong()).plusHours(hour.toLong()).toInstant().toEpochMilli()
                    sample = ClockSample(start, 1000L + day * 86_400_000L, 1)
                    repo.start(task)
                    val duration = hours * 3_600_000L
                    sample = sample.copy(wallMs = start + duration, elapsedMs = sample.elapsedMs + duration)
                    repo.stop()
                }
            }
            compose.setContent { TTTheme { TTApp(repo) } }
            compose.onNodeWithText("Home").performClick()
            waitForText("03:00:00")
            waitForText("02:00:00")
            waitForText("01:00:00")
            assertEquals(2, compose.onAllNodesWithText("Reading papers").fetchSemanticsNodes().size)
            assertEquals(0, compose.onAllNodesWithText("05:00:00").fetchSemanticsNodes().size)
        } finally {
            db.close()
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(5000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
