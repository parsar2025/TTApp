package com.ttapp.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.room.withTransaction
import com.ttapp.domain.ClockSample
import com.ttapp.domain.MIN_TRACKED_DURATION_MS
import com.ttapp.domain.TimeAnchor
import com.ttapp.domain.TimeMath
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

interface TimeSource { fun now(): ClockSample }
class AndroidTimeSource(private val context: Context) : TimeSource {
    override fun now(): ClockSample = ClockSample(
        System.currentTimeMillis(), SystemClock.elapsedRealtime(),
        try { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }
        catch (_: Exception) { -1 }
    )
}
data class TimeSnapshot(val sessionMs: Long, val taskMs: Long, val sessionStartMs: Long?)
data class TaskListItem(val task: TaskEntity, val totalMs: Long)

class TrackerRepository(
    val db: TrackerDatabase,
    private val clock: TimeSource,
    val minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
) {
    val dao = db.dao()
    val tracking: Flow<TrackingEntity?> = dao.trackingFlow()
    val tasks: Flow<List<TaskListItem>> = combine(dao.tasks(), dao.totals()) { tasks, totals ->
        val map = totals.associate { it.taskId to it.totalMs }
        tasks.map { TaskListItem(it, map[it.id] ?: 0) }
    }
    suspend fun create(title: String, description: String = ""): Long {
        require(title.isNotBlank())
        val now = clock.now().wallMs
        return dao.insertTask(TaskEntity(title = title.trim(), description = description.trim(),
            createdAt = now, updatedAt = now))
    }
    suspend fun updateTask(taskId: Long, title: String, description: String, projectId: Long? = null) {
        require(title.isNotBlank())
        db.withTransaction {
            val old = dao.task(taskId) ?: return@withTransaction
            dao.updateTask(old.copy(title = title.trim(), description = description.trim(),
                projectId = projectId, updatedAt = clock.now().wallMs))
        }
    }
    /** Updates only description so an existing task's title remains locked across history. */
    suspend fun updateTaskDescription(taskId: Long, description: String) {
        db.withTransaction {
            val old = dao.task(taskId) ?: return@withTransaction
            val trimmed = description.trim()
            if (old.description == trimmed) return@withTransaction
            dao.updateTask(old.copy(description = trimmed, updatedAt = clock.now().wallMs))
        }
    }
    suspend fun start(taskId: Long) {
        db.withTransaction {
            val now = clock.now()
            if (dao.task(taskId) == null) return@withTransaction
            val old = dao.tracking()
            if (old?.running == true && old.taskId == taskId) return@withTransaction
            if (old?.running == true) persistInterval(old, now)
            val session = dao.openSession(taskId)
            val sessionId = session?.id ?: dao.insertSession(
                WorkSessionEntity(taskId = taskId, startedAt = now.wallMs))
            dao.setTracking(TrackingEntity(taskId = taskId, sessionId = sessionId, running = true,
                startWallMs = now.wallMs, startElapsedMs = now.elapsedMs, startBootId = now.bootId))
        }
    }
    suspend fun pause() {
        db.withTransaction {
            val anchor = dao.tracking() ?: return@withTransaction
            if (!anchor.running) return@withTransaction
            persistInterval(anchor, clock.now())
            dao.setTracking(anchor.copy(running = false))
        }
    }
    /** Stops the active session. Returns false if discarded for being under [minSessionDurationMs]. */
    suspend fun stop(): Boolean = db.withTransaction {
        val anchor = dao.tracking() ?: return@withTransaction true
        val now = clock.now()
        if (anchor.running) persistInterval(anchor, now)
        var kept = true
        anchor.sessionId?.let { id ->
            val sessionTotalMs = dao.sessionMs(id)
            if (minSessionDurationMs > 0L && sessionTotalMs < minSessionDurationMs) {
                dao.deleteSession(id)
                anchor.taskId?.let { taskId ->
                    if (dao.sessionCountForTask(taskId) == 0) {
                        dao.deleteTask(taskId)
                    }
                }
                kept = false
            } else {
                dao.session(id)?.let { session ->
                    val lastIntervalEnd = dao.lastIntervalEnd(id) ?: session.startedAt
                    dao.updateSession(session.copy(
                        endedAt = maxOf(now.wallMs, session.startedAt, lastIntervalEnd)
                    ))
                }
            }
        }
        dao.setTracking(TrackingEntity())
        kept
    }
    /** Removes previously saved closed sessions under [minSessionDurationMs] and empty non-active tasks. */
    suspend fun pruneShortEntries() {
        if (minSessionDurationMs <= 0L) return
        db.withTransaction {
            val active = dao.tracking()
            val sessions = dao.allSessions()
            for (session in sessions) {
                if (session.endedAt != null && session.id != active?.sessionId) {
                    if (dao.sessionMs(session.id) < minSessionDurationMs) {
                        dao.deleteSession(session.id)
                    }
                }
            }
            val tasks = dao.allTasks()
            for (task in tasks) {
                if (task.id != active?.taskId && dao.sessionCountForTask(task.id) == 0) {
                    dao.deleteTask(task.id)
                }
            }
        }
    }
    /** Removes selected (day, taskId) entries from Home, trimming intervals cleanly at day boundaries. */
    suspend fun deleteHomeItems(items: List<Pair<LocalDate?, Long>>, zone: ZoneId) {
        if (items.isEmpty()) return
        db.withTransaction {
            val today = currentDate(zone)
            for ((day, taskId) in items.distinct()) {
                val active = dao.tracking()
                if (day == null) {
                    if (active?.taskId == taskId) {
                        dao.setTracking(TrackingEntity())
                    }
                    dao.deleteTask(taskId)
                    continue
                }
                val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
                val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

                if (active?.taskId == taskId) {
                    val liveTouchesDay = (active.running && (
                        day == today ||
                            (active.startWallMs < dayEnd && clock.now().wallMs > dayStart)
                        )) || (active.sessionId != null && dao.intervalsForSession(active.sessionId)
                        .any { it.startedAt < dayEnd && it.endedAt > dayStart })
                    if (liveTouchesDay) {
                        dao.setTracking(TrackingEntity())
                    }
                }

                val intervals = dao.intervalsForTask(taskId)
                for (interval in intervals) {
                    if (interval.endedAt <= dayStart || interval.startedAt >= dayEnd) continue
                    when {
                        interval.startedAt >= dayStart && interval.endedAt <= dayEnd -> {
                            dao.deleteInterval(interval.id)
                        }
                        interval.startedAt < dayStart && interval.endedAt > dayEnd -> {
                            dao.updateInterval(interval.copy(
                                endedAt = dayStart,
                                durationMs = TimeMath.safeDuration(interval.startedAt, dayStart)
                            ))
                            dao.insertInterval(TimeIntervalEntity(
                                taskId = interval.taskId,
                                sessionId = interval.sessionId,
                                startedAt = dayEnd,
                                endedAt = interval.endedAt,
                                durationMs = TimeMath.safeDuration(dayEnd, interval.endedAt),
                                notes = interval.notes
                            ))
                        }
                        interval.startedAt < dayStart -> {
                            dao.updateInterval(interval.copy(
                                endedAt = dayStart,
                                durationMs = TimeMath.safeDuration(interval.startedAt, dayStart)
                            ))
                        }
                        else -> {
                            dao.updateInterval(interval.copy(
                                startedAt = dayEnd,
                                durationMs = TimeMath.safeDuration(dayEnd, interval.endedAt)
                            ))
                        }
                    }
                }

                val currentTracking = dao.tracking()
                for (session in dao.sessionsForTask(taskId)) {
                    val remaining = dao.intervalsForSession(session.id)
                    val remainingMs = remaining.sumOf { it.durationMs }
                    val isTooShortClosed = minSessionDurationMs > 0L &&
                        session.endedAt != null && remainingMs < minSessionDurationMs
                    if (remaining.isEmpty() || isTooShortClosed) {
                        if (currentTracking?.sessionId == session.id) {
                            dao.setTracking(TrackingEntity())
                        }
                        dao.deleteSession(session.id)
                    }
                }

                if (dao.tracking()?.taskId != taskId && dao.sessionCountForTask(taskId) == 0) {
                    dao.deleteTask(taskId)
                }
            }
        }
    }
    /** Merges all [sourceTaskIds] into [targetTaskId], preserving sessions, intervals, labels, and active tracking. */
    suspend fun mergeTasks(targetTaskId: Long, sourceTaskIds: List<Long>) {
        val cleanSourceIds = sourceTaskIds.distinct().filter { it != targetTaskId }
        if (cleanSourceIds.isEmpty()) return
        db.withTransaction {
            val target = dao.task(targetTaskId) ?: return@withTransaction
            val sources = cleanSourceIds.mapNotNull { dao.task(it) }
            if (sources.isEmpty()) return@withTransaction

            var description = target.description
            var projectId = target.projectId
            for (source in sources) {
                if (description.isBlank() && source.description.isNotBlank()) {
                    description = source.description
                }
                if (projectId == null && source.projectId != null) {
                    projectId = source.projectId
                }
                for (labelId in dao.labelIdsForTask(source.id)) {
                    dao.addLabel(TaskLabelEntity(targetTaskId, labelId))
                }
                dao.reassignSessions(source.id, targetTaskId)
                dao.reassignIntervals(source.id, targetTaskId)
                val active = dao.tracking()
                if (active?.taskId == source.id) {
                    dao.setTracking(active.copy(taskId = targetTaskId))
                }
                dao.deleteTask(source.id)
            }
            dao.updateTask(target.copy(
                description = description,
                projectId = projectId,
                updatedAt = clock.now().wallMs
            ))
        }
    }
    suspend fun checkTime(): TimeSnapshot = db.withTransaction {
        val anchor = dao.tracking() ?: return@withTransaction TimeSnapshot(0, 0, null)
        val live = if (anchor.running) elapsed(anchor, clock.now()) else 0L
        val sessionId = anchor.sessionId ?: return@withTransaction TimeSnapshot(0, 0, null)
        val taskId = anchor.taskId ?: return@withTransaction TimeSnapshot(0, 0, null)
        TimeSnapshot(dao.sessionMs(sessionId) + live, dao.taskMs(taskId) + live,
            dao.session(sessionId)?.startedAt)
    }
    internal fun elapsed(anchor: TrackingEntity, now: ClockSample = clock.now()): Long =
        TimeMath.elapsedMs(TimeAnchor(anchor.startWallMs, anchor.startElapsedMs, anchor.startBootId), now)

    internal fun currentDate(zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(clock.now().wallMs).atZone(zone).toLocalDate()

    private suspend fun persistInterval(anchor: TrackingEntity, now: ClockSample) {
        val taskId = anchor.taskId ?: return
        val sessionId = anchor.sessionId ?: return
        val duration = elapsed(anchor, now)
        if (duration == 0L) return
        // Interval duration is monotonic; wall end is anchored to duration for clock-edit safety.
        val end = anchor.startWallMs + duration
        dao.insertInterval(TimeIntervalEntity(taskId = taskId, sessionId = sessionId,
            startedAt = anchor.startWallMs, endedAt = end, durationMs = duration))
    }
    suspend fun setSessionNotes(sessionId: Long, notes: String) {
        db.withTransaction { dao.session(sessionId)?.let { dao.updateSession(it.copy(notes = notes)) } }
    }
    suspend fun editInterval(id: Long, from: Long, to: Long, notes: String) {
        require(to >= from)
        db.withTransaction { dao.interval(id)?.let {
            dao.updateInterval(it.copy(startedAt = from, endedAt = to,
                durationMs = TimeMath.safeDuration(from, to), notes = notes))
        } }
    }
    suspend fun deleteInterval(id: Long) = db.withTransaction { dao.deleteInterval(id) }
    suspend fun deleteSession(id: Long) = db.withTransaction {
        val current = dao.tracking()
        if (current?.sessionId == id) {
            // No orphaned live anchor after deletion.
            dao.setTracking(TrackingEntity())
        }
        dao.deleteSession(id)
    }
    suspend fun setProject(taskId: Long, projectId: Long?) {
        db.withTransaction { dao.task(taskId)?.let {
            dao.updateTask(it.copy(projectId = projectId, updatedAt = clock.now().wallMs))
        } }
    }
}
