package com.ttapp.data

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ttapp.domain.ClockSample
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class TrackerRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var db: TrackerDatabase

    @Before
    fun openDatabase() {
        db = Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java).build()
    }

    @After
    fun closeDatabase() {
        db.close()
    }

    private class TestClock(
        initialWallMs: Long = 1_700_000_000_000L
    ) : TimeSource {
        var sample = ClockSample(initialWallMs, 1000, 1)
            private set

        override fun now() = sample

        fun advance(ms: Long, wallDelta: Long = ms) {
            sample = sample.copy(
                wallMs = sample.wallMs + wallDelta,
                elapsedMs = sample.elapsedMs + ms
            )
        }
    }

    @Test
    fun pauseResumeAndStopSaveExactIntervalsWithoutCountingBreaks() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock, minSessionDurationMs = 0L)
        val task = repo.create("Stopwatch")
        val start = clock.sample.wallMs
        repo.start(task)
        val session = requireNotNull(repo.dao.tracking()?.sessionId)
        clock.advance(2500)
        assertEquals(TimeSnapshot(2500, 2500, start), repo.checkTime())
        assertEquals(TimeSnapshot(2500, 2500, start), repo.checkTime())
        assertEquals(emptyList<TimeIntervalEntity>(), repo.dao.allIntervals())

        repo.pause()
        clock.advance(60_000)
        assertEquals(TimeSnapshot(2500, 2500, start), repo.checkTime())
        repo.start(task)
        assertEquals(session, repo.dao.tracking()?.sessionId)
        clock.advance(750)
        repo.stop()

        val intervals = repo.dao.allIntervals()
        assertEquals(listOf(2500L, 750L), intervals.map { it.durationMs })
        assertEquals(listOf(start, start + 62_500), intervals.map { it.startedAt })
        assertEquals(listOf(start + 2500, start + 63_250), intervals.map { it.endedAt })
        assertEquals(listOf(session, session), intervals.map { it.sessionId })
        assertEquals(clock.sample.wallMs, repo.dao.session(session)?.endedAt)
        assertEquals(3250L, repo.dao.taskMs(task))
        assertEquals(TimeSnapshot(0, 0, null), repo.checkTime())
    }

    @Test
    fun stoppingPausedAndStartingAgainKeepsSeparateSessionAndLifetimeTotals() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock, minSessionDurationMs = 0L)
        val task = repo.create("Repeat")
        repo.start(task)
        clock.advance(2000)
        repo.pause()
        clock.advance(30_000)
        repo.stop()

        repo.start(task)
        clock.advance(3000)
        assertEquals(3000L, repo.checkTime().sessionMs)
        assertEquals(5000L, repo.checkTime().taskMs)
        repo.stop()
        val sessions = repo.dao.allSessions()
        assertEquals(2, sessions.size)
        assertEquals(listOf(2000L, 3000L), repo.dao.allIntervals().map { it.durationMs })
        assertEquals(5000L, repo.dao.taskMs(task))
    }

    @Test
    fun duplicateActionsAndImmediateStopDoNotAddExtraIntervals() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock, minSessionDurationMs = 0L)
        val task = repo.create("Repeated actions")
        repo.start(task)
        repo.stop()
        assertEquals(0, repo.dao.allIntervals().size)
        repo.start(task)
        clock.advance(1000)
        repo.start(task)
        clock.advance(500)
        repo.pause()
        repo.pause()
        repo.stop()
        repo.stop()

        assertEquals(listOf(1500L), repo.dao.allIntervals().map { it.durationMs })
        assertEquals(1500L, repo.dao.taskMs(task))
        assertEquals(null, repo.dao.tracking()?.taskId)
    }

    @Test
    fun wallClockCorrectionDoesNotChangeSavedDuration() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock, minSessionDurationMs = 0L)
        val task = repo.create("Clock change")
        val start = clock.sample.wallMs
        repo.start(task)
        clock.advance(2000, wallDelta = -3_600_000)
        assertEquals(2000L, repo.checkTime().sessionMs)
        repo.stop()
        val saved = repo.dao.allIntervals().single()
        assertEquals(start, saved.startedAt)
        assertEquals(start + 2000, saved.endedAt)
        assertEquals(2000L, saved.durationMs)
        assertEquals(saved.endedAt, repo.dao.session(saved.sessionId)?.endedAt)
    }

    @Test
    fun switchingAndResumingPreserveSeparateTaskTotals() = runBlocking {
        var now = ClockSample(1_700_000_000_000L, 1000, 1)
        val repo = TrackerRepository(db, object : TimeSource {
            override fun now() = now
        }, minSessionDurationMs = 0L)
        fun advance(ms: Long) {
            now = now.copy(wallMs = now.wallMs + ms, elapsedMs = now.elapsedMs + ms)
        }
        val first = repo.create("First")
        val second = repo.create("Second")
        repo.start(first)
        advance(2000)
        repo.start(second)
        advance(3000)
        repo.pause()
        advance(9000)
        repo.start(first)
        advance(4000)
        assertEquals(6000L, repo.checkTime().sessionMs)
        repo.stop()
        assertEquals(6000L, repo.dao.taskMs(first))
        assertEquals(3000L, repo.dao.taskMs(second))
    }

    @Test
    fun persistedAnchorRecoversAcrossDatabaseReopenAndBootChange() = runBlocking {
        val name = "tracker-test-" + java.util.UUID.randomUUID()
        var now = ClockSample(1_700_000_000_000L, 1000, 1)
        val clock = object : TimeSource {
            override fun now() = now
        }
        fun open() = Room.databaseBuilder(context, TrackerDatabase::class.java, name).build()
        var disk = open()
        try {
            val repo = TrackerRepository(disk, clock, minSessionDurationMs = 0L)
            val task = repo.create("Persistent timer")
            repo.start(task)
            disk.close()
            now = now.copy(wallMs = now.wallMs + 4000, elapsedMs = 5000)
            disk = open()
            val reopened = TrackerRepository(disk, clock, minSessionDurationMs = 0L)
            assertEquals(4000L, reopened.checkTime().sessionMs)
            now = now.copy(wallMs = now.wallMs + 6000, elapsedMs = 100, bootId = 2)
            reopened.stop()
            assertEquals(10_000L, reopened.dao.taskMs(task))
        } finally {
            disk.close()
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun backupRestoresActiveSessionAsPaused() = runBlocking {
        var now = ClockSample(1_700_000_000_000L, 1000, 1)
        val repo = TrackerRepository(db, object : TimeSource {
            override fun now() = now
        }, minSessionDurationMs = 0L)
        val task = repo.create("Backup test")
        repo.start(task)
        now = now.copy(wallMs = now.wallMs + 5000, elapsedMs = now.elapsedMs + 5000)
        val file = File.createTempFile("tracker", ".json", context.cacheDir)
        try {
            val uri = Uri.fromFile(file)
            BackupIO.write(context, repo, uri)
            assertEquals(true, repo.dao.tracking()?.running)
            repo.stop()
            repo.create("After backup")
            BackupIO.restore(context, repo, uri)
            assertEquals(listOf(task), repo.dao.allTasks().map { it.id })
            assertFalse(requireNotNull(repo.dao.tracking()).running)
            assertEquals(5000L, repo.checkTime().sessionMs)
        } finally {
            file.delete()
        }
    }

    @Test
    fun stopDiscardsSessionsUnderOneMinuteAndDeletesEmptyTask() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock) // default 60_000ms
        val shortTask = repo.create("Quick test")
        repo.start(shortTask)
        clock.advance(45_000L)
        val keptShort = repo.stop()
        assertFalse(keptShort)
        assertNull(repo.dao.task(shortTask))
        assertTrue(repo.dao.allSessions().isEmpty())
        assertTrue(repo.dao.allIntervals().isEmpty())

        val validTask = repo.create("Valid work")
        repo.start(validTask)
        clock.advance(75_000L)
        val keptValid = repo.stop()
        assertTrue(keptValid)
        assertEquals(75_000L, repo.dao.taskMs(validTask))
    }

    @Test
    fun deleteHomeItemsDeletesOnlyTargetDayAndPreservesOtherDays() = runBlocking {
        val zone = ZoneId.of("UTC")
        val day1 = LocalDate.of(2026, 12, 10)
        val day2 = LocalDate.of(2026, 12, 11)
        val day1Start = day1.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val clock = TestClock(day1Start)
        val repo = TrackerRepository(db, clock)
        val task = repo.create("Reading")
        repo.start(task)
        clock.advance(3_600_000L)
        repo.stop()

        val day2Start = day2.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        clock.advance(day2Start - clock.sample.wallMs)
        repo.start(task)
        clock.advance(7_200_000L)
        repo.stop()

        repo.deleteHomeItems(listOf(day1 to task), zone)
        assertEquals(7_200_000L, repo.dao.taskMs(task))
        assertEquals(1, repo.dao.allSessions().size)
    }

    @Test
    fun mergeTasksMovesSessionsIntervalsAndLabelsIntoTarget() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock)
        val primary = repo.create("Reading Papers")
        val duplicate = repo.create("reading-papers", "Extra notes")
        val labelId = repo.dao.insertLabel(LabelEntity(name = "Study"))
        repo.dao.addLabel(TaskLabelEntity(duplicate, labelId))

        repo.start(primary)
        clock.advance(120_000L)
        repo.stop()

        repo.start(duplicate)
        clock.advance(180_000L)
        repo.stop()

        repo.mergeTasks(primary, listOf(duplicate))
        assertNull(repo.dao.task(duplicate))
        assertEquals("Reading Papers", repo.dao.task(primary)?.title)
        assertEquals("Extra notes", repo.dao.task(primary)?.description)
        assertEquals(300_000L, repo.dao.taskMs(primary))
        assertEquals(2, repo.dao.sessionsForTask(primary).size)
        assertEquals(listOf(labelId), repo.dao.labelIdsForTask(primary))
    }
}
