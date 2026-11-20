package com.ttapp.data

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ttapp.domain.ClockSample
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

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

    @Test
    fun switchingAndResumingPreserveSeparateTaskTotals() = runBlocking {
        var now = ClockSample(1_700_000_000_000L, 1000, 1)
        val repo = TrackerRepository(db, object : TimeSource {
            override fun now() = now
        })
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
            val repo = TrackerRepository(disk, clock)
            val task = repo.create("Persistent timer")
            repo.start(task)
            disk.close()
            now = now.copy(wallMs = now.wallMs + 4000, elapsedMs = 5000)
            disk = open()
            val reopened = TrackerRepository(disk, clock)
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
        })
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
}
