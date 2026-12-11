package com.ttapp.data

import android.Manifest
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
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
    fun openingStopwatchShowsRunningTaskAndStopSavesDisplayedTime() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            var sample = ClockSample(1_700_000_000_000, 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            }, minSessionDurationMs = 0L)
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
    fun homeSeparatesReadingTimeByDateAndShowsSumForMultipleTimes() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            val morning = LocalDate.of(2026, 11, 27).atTime(9, 0)
                .atZone(ZoneId.systemDefault())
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
            waitForText("Total (2 times)")
            assertEquals(2, compose.onAllNodesWithText("Reading papers").fetchSemanticsNodes().size)
            assertEquals(1, compose.onAllNodesWithText("Total (2 times)").fetchSemanticsNodes().size)
            assertEquals(2, compose.onAllNodesWithText("03:00:00").fetchSemanticsNodes().size)
            assertEquals(0, compose.onAllNodesWithText("05:00:00").fetchSemanticsNodes().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun longPressSelectionAndTrashRemovesSelectedItemFromHome() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            val morning = LocalDate.of(2026, 12, 10).atTime(9, 0)
                .atZone(ZoneId.systemDefault())
            var sample = ClockSample(morning.toInstant().toEpochMilli(), 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            })
            runBlocking {
                val keep = repo.create("Keep task")
                repo.start(keep)
                sample = sample.copy(wallMs = sample.wallMs + 180_000L, elapsedMs = sample.elapsedMs + 180_000L)
                repo.stop()

                val remove = repo.create("Delete me")
                repo.start(remove)
                sample = sample.copy(wallMs = sample.wallMs + 120_000L, elapsedMs = sample.elapsedMs + 120_000L)
                repo.stop()
            }

            compose.setContent { TTTheme { TTApp(repo) } }
            compose.onNodeWithText("Home").performClick()
            waitForText("Delete me")
            waitForText("Keep task")

            compose.onNodeWithText("Delete me").performTouchInput { longClick() }
            waitForText("1 selected")
            compose.onNodeWithContentDescription("Delete selected").performClick()
            waitForText("Remove selected?")
            compose.onNodeWithText("Remove").performClick()

            compose.waitUntil(5000) {
                compose.onAllNodesWithText("Delete me").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText("Keep task").assertIsDisplayed()
        } finally {
            db.close()
        }
    }

    @Test
    fun existingTaskNameIsLockedAndNewTaskShowsMostUsedSuggestionsAndStartsFresh() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            val yesterday = LocalDate.of(2026, 12, 10).atTime(9, 0)
                .atZone(ZoneId.systemDefault())
            var sample = ClockSample(yesterday.toInstant().toEpochMilli(), 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            })
            val existingId = runBlocking {
                val frequent = repo.create("Deep Work")
                repeat(3) {
                    repo.start(frequent)
                    sample = sample.copy(wallMs = sample.wallMs + 120_000L, elapsedMs = sample.elapsedMs + 120_000L)
                    repo.stop()
                }
                val rare = repo.create("Emails")
                repo.start(rare)
                sample = sample.copy(wallMs = sample.wallMs + 120_000L, elapsedMs = sample.elapsedMs + 120_000L)
                repo.stop()
                // Move to next day and leave Deep Work running
                val today = yesterday.plusDays(1).toInstant().toEpochMilli()
                sample = ClockSample(today, sample.elapsedMs + 86_400_000L, 1)
                repo.start(frequent)
                frequent
            }

            compose.setContent { TTTheme { TTApp(repo) } }
            waitForText("Task name (locked)")
            compose.onNodeWithContentDescription("Task name locked").assertIsDisplayed()

            // Tap New task -> unlocks title and shows most-used suggestions
            compose.onNodeWithText("New task").performClick()
            waitForText("Most used suggestions")
            waitForText("3x")
            waitForText("1x")

            compose.onNodeWithText("What are you working on?").performTextInput("Brand New Task")
            compose.onNodeWithText("Start").performClick()
            waitForText("Task name (locked)")

            runBlocking {
                assertEquals("Deep Work", repo.dao.task(existingId)?.title)
                val allTitles = repo.dao.allTasks().map { it.title }
                assertEquals(true, "Brand New Task" in allTitles)
            }
        } finally {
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
            compose.onNodeWithText("Stop session").performClick()
            waitForText("Session under 1 min was removed.")

            runBlocking {
                assertNull(repo.dao.task(shortTask))
                assertEquals(0, repo.dao.allIntervals().size)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun sameDayNormalizedMatchSuggestsMergingOnHomeAndNewTask() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            val today = LocalDate.of(2026, 12, 11).atTime(9, 0)
                .atZone(ZoneId.systemDefault())
            var sample = ClockSample(today.toInstant().toEpochMilli(), 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            })
            runBlocking {
                val t1 = repo.create("Reading Papers")
                repo.start(t1)
                sample = sample.copy(wallMs = sample.wallMs + 3_600_000L, elapsedMs = sample.elapsedMs + 3_600_000L)
                repo.stop()

                val t2 = repo.create("reading-papers")
                repo.start(t2)
                sample = sample.copy(wallMs = sample.wallMs + 1_800_000L, elapsedMs = sample.elapsedMs + 1_800_000L)
                repo.stop()
            }

            compose.setContent { TTTheme { TTApp(repo) } }
            // First verify merge dialog when starting a matching task today
            compose.onNodeWithText("What are you working on?").performTextInput("READING PAPERS!")
            compose.onNodeWithText("Start").performClick()
            waitForText("Merge with today's task?")
            compose.onNodeWithText("Merge & Start").performClick()
            waitForText("Task name (locked)")
            // Advance 2 min and stop so it stays saved
            sample = sample.copy(wallMs = sample.wallMs + 120_000L, elapsedMs = sample.elapsedMs + 120_000L)
            compose.onNodeWithText("Stop session").performClick()
            waitForText("Ready whenever you are")

            // Now verify Home same-day merge banner merges the remaining two tasks
            compose.onNodeWithText("Home").performClick()
            waitForText("Merge")
            compose.onNodeWithText("Merge").performClick()

            compose.waitUntil(5000) {
                compose.onAllNodesWithText("Merge").fetchSemanticsNodes().isEmpty()
            }
            waitForText("Total (3 times)")
            runBlocking {
                assertEquals(1, repo.dao.allTasks().size)
                assertEquals(3, repo.dao.allSessions().size)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun insightsShowsDailyMonthlyYearlyAndAverageHoursPerTask() {
        unlockActivity()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
        try {
            val today = LocalDate.of(2026, 12, 11).atTime(9, 0).atZone(ZoneId.systemDefault())
            val prevMonth = LocalDate.of(2026, 10, 5).atTime(9, 0).atZone(ZoneId.systemDefault())
            var sample = ClockSample(prevMonth.toInstant().toEpochMilli(), 1000, 1)
            val repo = TrackerRepository(db, object : TimeSource {
                override fun now() = sample
            })
            runBlocking {
                val task = repo.create("Writing")
                repo.start(task)
                sample = sample.copy(wallMs = sample.wallMs + 7_200_000L, elapsedMs = sample.elapsedMs + 7_200_000L)
                repo.stop()

                sample = ClockSample(today.toInstant().toEpochMilli(), sample.elapsedMs + 1_000_000L, 1)
                repo.start(task)
                sample = sample.copy(wallMs = sample.wallMs + 3_600_000L, elapsedMs = sample.elapsedMs + 3_600_000L)
                repo.stop()
            }

            compose.setContent { TTTheme { TTApp(repo) } }
            compose.onNodeWithText("Home").performClick()
            compose.onNodeWithContentDescription("Insights").performClick()

            waitForText("Hours by task")
            waitForText("Writing")
            waitForText("1.00 h") // daily & monthly
            waitForText("3.00 h") // yearly & total
            waitForText("Avg / day (2d)")
            waitForText("1.50 h") // avg per day & session
            compose.onNode(hasText("Monthly") and hasClickAction()).performClick()
            compose.onNode(hasText("Yearly") and hasClickAction()).performClick()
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
