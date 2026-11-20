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

    private fun waitForText(text: String) {
        compose.waitUntil(5000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
