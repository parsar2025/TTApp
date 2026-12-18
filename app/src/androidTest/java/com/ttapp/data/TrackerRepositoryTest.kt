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
        val trackerId = repo.start(task, sessionNotes = "Initial work")
        val session = requireNotNull(repo.dao.activeTracker(trackerId)?.sessionId)
        clock.advance(2500)
        assertEquals(TimeSnapshot(2500, 2500, start), repo.checkTime(trackerId))

        repo.pause(trackerId)
        clock.advance(60_000)
        assertEquals(TimeSnapshot(2500, 2500, start), repo.checkTime(trackerId))
        repo.resume(trackerId)
        clock.advance(750)
        repo.stop(trackerId, finalNotes = "Finished work")

        val intervals = repo.dao.allIntervals()
        assertEquals(listOf(2500L, 750L), intervals.map { it.durationMs })
        assertEquals("Finished work", repo.dao.session(session)?.notes)
        assertEquals(3250L, repo.dao.taskMs(task))
        assertTrue(repo.dao.allActiveTrackers().isEmpty())
    }

    @Test
    fun multipleTasksRunSimultaneouslyWithoutStoppingEachOther() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock, minSessionDurationMs = 0L)
        val taskA = repo.create("Uni")
        val taskB = repo.create("Work")

        val trA = repo.start(taskA, sessionNotes = "Paper review")
        clock.advance(2000)
        val trB = repo.start(taskB, sessionNotes = "Client meeting")
        clock.advance(3000)

        // Both are running concurrently!
        assertEquals(2, repo.dao.allActiveTrackers().size)
        assertEquals(5000L, repo.checkTime(trA).sessionMs)
        assertEquals(3000L, repo.checkTime(trB).sessionMs)

        // Stopping B leaves A running undisturbed
        repo.stop(trB)
        clock.advance(1000)
        assertEquals(1, repo.dao.allActiveTrackers().size)
        assertEquals(6000L, repo.checkTime(trA).sessionMs)
        assertEquals(3000L, repo.dao.taskMs(taskB))

        repo.stop(trA)
        assertEquals(6000L, repo.dao.taskMs(taskA))
        assertTrue(repo.dao.allActiveTrackers().isEmpty())
    }

    @Test
    fun manualRangeAndManualDurationLogSeparateSessionsWithDescriptions() = runBlocking {
        val zone = ZoneId.of("UTC")
        val day = LocalDate.of(2026, 12, 18)
        val clock = TestClock(day.atTime(18, 0).atZone(zone).toInstant().toEpochMilli())
        val repo = TrackerRepository(db, clock)

        val startMs = day.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val endMs = day.atTime(12, 30).atZone(zone).toInstant().toEpochMilli()
        val s1 = repo.logManualRange("Uni", "Slides prep", startMs, endMs)
        val s2 = repo.logManualDuration("uni", "Reading articles", day, 5_400_000L, zone)

        // Both unified under the single canonical task
        assertEquals(1, repo.dao.allTasks().size)
        val sessions = repo.dao.allSessions().associateBy { it.id }
        assertEquals("Slides prep", sessions[s1]?.notes)
        assertTrue(sessions[s1]!!.isManual && sessions[s1]!!.hasTimeRange)
        assertEquals("Reading articles", sessions[s2]?.notes)
        assertTrue(sessions[s2]!!.isManual && !sessions[s2]!!.hasTimeRange)
        assertEquals(day.toString(), sessions[s2]?.workDayOverride)
    }

    @Test
    fun backupV2RestoresMultipleActiveTrackersAndSettings() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock, minSessionDurationMs = 0L)
        repo.setWorkdayCutoff(2, 30)
        val t1 = repo.create("Uni")
        val t2 = repo.create("Work")
        repo.start(t1, sessionNotes = "Note A")
        repo.start(t2, sessionNotes = "Note B")
        clock.advance(5000)

        val file = File.createTempFile("tracker-v2", ".json", context.cacheDir)
        try {
            val uri = Uri.fromFile(file)
            BackupIO.write(context, repo, uri)
            repo.stop()
            repo.stop()
            repo.setWorkdayCutoff(0, 0)

            BackupIO.restore(context, repo, uri)
            val policy = repo.getWorkdayPolicy()
            assertEquals(2, policy.cutoffHour)
            assertEquals(30, policy.cutoffMinute)
            val restoredTrackers = repo.dao.allActiveTrackers()
            assertEquals(2, restoredTrackers.size)
            assertTrue(restoredTrackers.all { !it.running })
        } finally {
            file.delete()
        }
    }

    @Test
    fun stopDiscardsSessionsUnderOneMinuteAndDeletesEmptyTask() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock)
        val shortTask = repo.create("Quick test")
        val tr = repo.start(shortTask)
        clock.advance(45_000L)
        val keptShort = repo.stop(tr)
        assertFalse(keptShort)
        assertNull(repo.dao.task(shortTask))
    }

    @Test
    fun migration1To2PreservesAllDataAndMigratesActiveTrackingAndDescriptions() = runBlocking {
        val dbName = "migration-test-" + java.util.UUID.randomUUID()
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        val raw = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            raw.execSQL("CREATE TABLE `projects` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `color` TEXT NOT NULL)")
            raw.execSQL("CREATE TABLE `tasks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `description` TEXT NOT NULL, `projectId` INTEGER, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL)")
            raw.execSQL("CREATE INDEX `index_tasks_projectId` ON `tasks` (`projectId`)")
            raw.execSQL("CREATE TABLE `labels` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `color` TEXT NOT NULL)")
            raw.execSQL("CREATE TABLE `task_labels` (`taskId` INTEGER NOT NULL, `labelId` INTEGER NOT NULL, PRIMARY KEY(`taskId`, `labelId`), FOREIGN KEY(`taskId`) REFERENCES `tasks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(`labelId`) REFERENCES `labels`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
            raw.execSQL("CREATE INDEX `index_task_labels_labelId` ON `task_labels` (`labelId`)")
            raw.execSQL("CREATE TABLE `sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `taskId` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER, `notes` TEXT NOT NULL, FOREIGN KEY(`taskId`) REFERENCES `tasks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
            raw.execSQL("CREATE INDEX `index_sessions_taskId` ON `sessions` (`taskId`)")
            raw.execSQL("CREATE TABLE `intervals` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `taskId` INTEGER NOT NULL, `sessionId` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `notes` TEXT NOT NULL, FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(`taskId`) REFERENCES `tasks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)")
            raw.execSQL("CREATE INDEX `index_intervals_sessionId` ON `intervals` (`sessionId`)")
            raw.execSQL("CREATE INDEX `index_intervals_taskId` ON `intervals` (`taskId`)")
            raw.execSQL("CREATE TABLE `tracking` (`id` INTEGER NOT NULL, `taskId` INTEGER, `sessionId` INTEGER, `running` INTEGER NOT NULL, `startWallMs` INTEGER NOT NULL, `startElapsedMs` INTEGER NOT NULL, `startBootId` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            raw.execSQL("INSERT INTO `tasks` VALUES (1, 'Uni', 'Old task desc', NULL, 1000, 1000)")
            raw.execSQL("INSERT INTO `sessions` VALUES (10, 1, 2000, NULL, '')")
            raw.execSQL("INSERT INTO `intervals` VALUES (100, 1, 10, 2000, 62000, 60000, '')")
            raw.execSQL("INSERT INTO `tracking` VALUES (1, 1, 10, 1, 62000, 5000, 1)")
            raw.version = 1
        } finally {
            raw.close()
        }

        val migrated = Room.databaseBuilder(context, TrackerDatabase::class.java, dbName)
            .addMigrations(TrackerDatabase.MIGRATION_1_2, TrackerDatabase.MIGRATION_2_3)
            .build()
        try {
            val dao = migrated.dao()
            assertEquals(1, dao.allTasks().size)
            val s = dao.session(10)!!
            assertEquals("Old task desc", s.notes)
            assertFalse(s.isManual)
            assertTrue(s.hasTimeRange)
            assertEquals(1, dao.allActiveTrackers().size)
            assertEquals(10L, dao.allActiveTrackers().single().sessionId)
            val settings = dao.settings()!!
            assertEquals(1, settings.dayCutoffHour)
            assertEquals(0, settings.dayCutoffMinute)
            assertEquals("CYAN", settings.themeId)
        } finally {
            migrated.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun renameTaskAndSelectiveDuplicateMergePreserveSessionsAndNotes() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock, minSessionDurationMs = 0L)
        val uni1 = repo.create("Uni")
        val uni2 = repo.create("uni ")
        val work1 = repo.create("Work")
        val work2 = repo.create("WORK")

        val tr1 = repo.start(uni1, sessionNotes = "Lecture 1")
        clock.advance(2000)
        repo.stop(tr1)
        val tr2 = repo.start(uni2, sessionNotes = "Lecture 2")
        clock.advance(3000)
        repo.stop(tr2)
        val tr3 = repo.start(work1, sessionNotes = "Sprint")
        clock.advance(4000)
        repo.stop(tr3)
        val tr4 = repo.start(work2, sessionNotes = "Review")
        clock.advance(1000)
        repo.stop(tr4)

        // Merge ONLY "uni", leave "work" duplicates untouched
        val merged = repo.mergeSelectedDuplicateGroups(setOf("uni"))
        assertEquals(1, merged)
        assertEquals(3, repo.dao.allTasks().size)
        val remainingUni = repo.dao.allTasks().single { it.title.trim().equals("uni", ignoreCase = true) }
        assertEquals(2, repo.dao.sessionsForTask(remainingUni.id).size)
        assertEquals(5000L, repo.dao.taskMs(remainingUni.id))

        // Rename typo on remainingUni
        repo.renameTask(remainingUni.id, "University")
        assertEquals("University", repo.dao.task(remainingUni.id)?.title)
        assertEquals(2, repo.dao.sessionsForTask(remainingUni.id).size)
    }

    @Test
    fun themeAndWorkdayCutoffPersistIndependentlyWithClampingAndBackupRoundTrip() = runBlocking {
        val clock = TestClock()
        val repo = TrackerRepository(db, clock, minSessionDurationMs = 0L)

        repo.setAppTheme("VIOLET")
        repo.setWorkdayCutoff(99, 99) // should clamp to 12:59 without resetting themeId
        assertEquals("VIOLET", repo.getAppThemeId())
        assertEquals(12, repo.getWorkdayPolicy().cutoffHour)
        assertEquals(59, repo.getWorkdayPolicy().cutoffMinute)

        val file = File.createTempFile("tracker-v3", ".json", context.cacheDir)
        try {
            val uri = Uri.fromFile(file)
            BackupIO.write(context, repo, uri)
            repo.setAppTheme("CYAN")
            repo.setWorkdayCutoff(0, 0)
            BackupIO.restore(context, repo, uri)
            assertEquals("VIOLET", repo.getAppThemeId())
            assertEquals(12, repo.getWorkdayPolicy().cutoffHour)
            assertEquals(59, repo.getWorkdayPolicy().cutoffMinute)
        } finally {
            file.delete()
        }
    }

    @Test
    fun editCompletedSessionUpdatesDescriptionWorkdayAndDuration() = runBlocking {
        val zone = ZoneId.of("UTC")
        val day = LocalDate.of(2026, 12, 18)
        val clock = TestClock(day.atTime(15, 0).atZone(zone).toInstant().toEpochMilli())
        val repo = TrackerRepository(db, clock)

        val sid = repo.logManualDuration("Guitar", "", day, 1_800_000L, zone)
        val prevDay = day.minusDays(1)
        repo.updateSessionDetails(
            sessionId = sid,
            notes = "Fingerstyle chords practice",
            workDayOverride = prevDay,
            newStartMs = null,
            newEndMs = null,
            manualDurationMs = 2_700_000L,
            hasTimeRange = false
        )

        val updated = repo.dao.session(sid)!!
        assertEquals("Fingerstyle chords practice", updated.notes)
        assertEquals(prevDay.toString(), updated.workDayOverride)
        assertEquals(2_700_000L, repo.dao.sessionMs(sid))
    }
}
