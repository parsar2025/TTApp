package com.ttapp.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.room.withTransaction
import com.ttapp.domain.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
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
    val activeTrackers: Flow<List<ActiveTrackerEntity>> = dao.activeTrackersFlow()
    val sessions: Flow<List<WorkSessionEntity>> = dao.sessionsFlow()
    val intervals: Flow<List<TimeIntervalEntity>> = dao.intervalsFlow()
    val workdayPolicy: Flow<WorkdayPolicy> = dao.settingsFlow().map { s ->
        if (s == null) WorkdayPolicy(1, 0) else WorkdayPolicy(s.dayCutoffHour, s.dayCutoffMinute)
    }
    val appThemeId: Flow<String> = dao.settingsFlow().map { s ->
        s?.themeId?.ifBlank { "CYAN" } ?: "CYAN"
    }

    val tasks: Flow<List<TaskListItem>> = combine(dao.tasks(), dao.totals()) { tasks, totals ->
        val map = totals.associate { it.taskId to it.totalMs }
        tasks.map { TaskListItem(it, map[it.id] ?: 0) }
    }

    suspend fun getWorkdayPolicy(): WorkdayPolicy {
        val s = dao.settings()
        return if (s == null) WorkdayPolicy(1, 0) else WorkdayPolicy(s.dayCutoffHour, s.dayCutoffMinute)
    }

    suspend fun getAppThemeId(): String = dao.settings()?.themeId?.ifBlank { "CYAN" } ?: "CYAN"

    suspend fun setAppTheme(themeId: String) = db.withTransaction {
        val cur = dao.settings() ?: AppSettingsEntity()
        dao.setSettings(cur.copy(id = 1, themeId = themeId.uppercase()))
    }

    suspend fun setWorkdayCutoff(hour: Int, minute: Int) = db.withTransaction {
        val cur = dao.settings() ?: AppSettingsEntity()
        val clampedH = hour.coerceIn(0, 12)
        val clampedM = minute.coerceIn(0, 59)
        dao.setSettings(cur.copy(id = 1, dayCutoffHour = clampedH, dayCutoffMinute = clampedM))
    }

    suspend fun renameTask(taskId: Long, newTitle: String) {
        val trimmed = newTitle.trim()
        require(trimmed.isNotBlank())
        db.withTransaction {
            val old = dao.task(taskId) ?: return@withTransaction
            if (old.title == trimmed) return@withTransaction
            dao.updateTask(old.copy(title = trimmed, updatedAt = clock.now().wallMs))
        }
    }

    suspend fun create(title: String, description: String = ""): Long {
        require(title.isNotBlank())
        val now = clock.now().wallMs
        return dao.insertTask(
            TaskEntity(
                title = title.trim(),
                description = description.trim(),
                createdAt = now,
                updatedAt = now
            )
        )
    }

    suspend fun findOrCreateTask(title: String, defaultDescription: String = ""): Long {
        require(title.isNotBlank())
        return db.withTransaction {
            val allTasks = dao.allTasks()
            val allSessions = dao.allSessions()
            val existing = findCanonicalTaskByName(title, allTasks, allSessions)
            if (existing != null) {
                existing.id
            } else {
                val now = clock.now().wallMs
                dao.insertTask(
                    TaskEntity(
                        title = title.trim(),
                        description = defaultDescription.trim(),
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
        }
    }

    suspend fun updateTask(taskId: Long, title: String, description: String, projectId: Long? = null) {
        require(title.isNotBlank())
        db.withTransaction {
            val old = dao.task(taskId) ?: return@withTransaction
            dao.updateTask(
                old.copy(
                    title = title.trim(),
                    description = description.trim(),
                    projectId = projectId,
                    updatedAt = clock.now().wallMs
                )
            )
        }
    }

    suspend fun updateTaskDescription(taskId: Long, description: String) {
        db.withTransaction {
            val old = dao.task(taskId) ?: return@withTransaction
            val trimmed = description.trim()
            if (old.description == trimmed) return@withTransaction
            dao.updateTask(old.copy(description = trimmed, updatedAt = clock.now().wallMs))
        }
    }

    /**
     * Starts or resumes a timer for [taskId] WITHOUT stopping any other currently running tasks.
     * Returns the ActiveTrackerEntity id.
     */
    suspend fun start(
        taskId: Long,
        sessionNotes: String? = null,
        forceNewSession: Boolean = false
    ): Long = db.withTransaction {
        val now = clock.now()
        val task = dao.task(taskId) ?: return@withTransaction -1L

        val existingTracker = if (forceNewSession) null else dao.activeTrackerForTask(taskId)
        if (existingTracker != null) {
            if (sessionNotes != null) {
                dao.session(existingTracker.sessionId)?.let { s ->
                    val trimmed = sessionNotes.trim()
                    if (s.notes != trimmed) dao.updateSession(s.copy(notes = trimmed))
                }
            }
            val updated = if (existingTracker.running) {
                existingTracker.copy(lastInteractedAt = now.wallMs)
            } else {
                existingTracker.copy(
                    running = true,
                    startWallMs = now.wallMs,
                    startElapsedMs = now.elapsedMs,
                    startBootId = now.bootId,
                    lastInteractedAt = now.wallMs
                )
            }
            dao.updateActiveTracker(updated)
            dao.updateTask(task.copy(updatedAt = now.wallMs))
            syncLegacyTracking()
            return@withTransaction updated.id
        }

        val sessionId = dao.insertSession(
            WorkSessionEntity(
                taskId = taskId,
                startedAt = now.wallMs,
                endedAt = null,
                notes = sessionNotes?.trim() ?: "",
                workDayOverride = null,
                isManual = false,
                hasTimeRange = true
            )
        )
        val trackerId = dao.insertActiveTracker(
            ActiveTrackerEntity(
                taskId = taskId,
                sessionId = sessionId,
                running = true,
                startWallMs = now.wallMs,
                startElapsedMs = now.elapsedMs,
                startBootId = now.bootId,
                lastInteractedAt = now.wallMs
            )
        )
        dao.updateTask(task.copy(updatedAt = now.wallMs))
        syncLegacyTracking()
        trackerId
    }

    suspend fun startByTitle(title: String, sessionNotes: String = ""): Long = db.withTransaction {
        val taskId = findOrCreateTask(title)
        val existingTracker = dao.activeTrackerForTask(taskId)
        start(taskId = taskId, sessionNotes = sessionNotes, forceNewSession = existingTracker == null)
    }

    suspend fun focusTracker(trackerId: Long) = db.withTransaction {
        val tracker = dao.activeTracker(trackerId) ?: return@withTransaction
        dao.updateActiveTracker(tracker.copy(lastInteractedAt = clock.now().wallMs))
        syncLegacyTracking()
    }

    suspend fun pause(trackerId: Long? = null) = db.withTransaction {
        val tracker = resolveTracker(trackerId) ?: return@withTransaction
        if (!tracker.running) return@withTransaction
        val now = clock.now()
        persistInterval(tracker, now)
        dao.updateActiveTracker(tracker.copy(running = false, lastInteractedAt = now.wallMs))
        syncLegacyTracking()
    }

    suspend fun resume(trackerId: Long) = db.withTransaction {
        val tracker = dao.activeTracker(trackerId) ?: return@withTransaction
        val now = clock.now()
        if (tracker.running) {
            dao.updateActiveTracker(tracker.copy(lastInteractedAt = now.wallMs))
        } else {
            dao.updateActiveTracker(
                tracker.copy(
                    running = true,
                    startWallMs = now.wallMs,
                    startElapsedMs = now.elapsedMs,
                    startBootId = now.bootId,
                    lastInteractedAt = now.wallMs
                )
            )
        }
        syncLegacyTracking()
    }

    /** Stops the specified active tracker (or primary tracker if null). Returns false if discarded (< minDuration). */
    suspend fun stop(trackerId: Long? = null, finalNotes: String? = null): Boolean = db.withTransaction {
        val tracker = resolveTracker(trackerId) ?: return@withTransaction true
        val now = clock.now()
        if (tracker.running) persistInterval(tracker, now)
        if (finalNotes != null) {
            dao.session(tracker.sessionId)?.let { s ->
                val trimmed = finalNotes.trim()
                if (s.notes != trimmed) dao.updateSession(s.copy(notes = trimmed))
            }
        }
        val sessionTotalMs = dao.sessionMs(tracker.sessionId)
        dao.deleteActiveTracker(tracker.id)
        var kept = true
        if (minSessionDurationMs > 0L && sessionTotalMs < minSessionDurationMs) {
            dao.deleteSession(tracker.sessionId)
            if (dao.sessionCountForTask(tracker.taskId) == 0 && dao.activeTrackerForTask(tracker.taskId) == null) {
                dao.deleteTask(tracker.taskId)
            }
            kept = false
        } else {
            dao.session(tracker.sessionId)?.let { session ->
                val lastIntervalEnd = dao.lastIntervalEnd(tracker.sessionId) ?: session.startedAt
                dao.updateSession(
                    session.copy(
                        endedAt = maxOf(now.wallMs, session.startedAt, lastIntervalEnd)
                    )
                )
            }
            dao.task(tracker.taskId)?.let { t ->
                dao.updateTask(t.copy(updatedAt = now.wallMs))
            }
        }
        syncLegacyTracking()
        kept
    }

    suspend fun logManualRange(
        title: String,
        notes: String,
        startMs: Long,
        endMs: Long,
        workDayOverride: LocalDate? = null
    ): Long {
        require(title.isNotBlank())
        require(endMs > startMs)
        return db.withTransaction {
            val taskId = findOrCreateTask(title)
            val duration = TimeMath.safeDuration(startMs, endMs)
            val sessionId = dao.insertSession(
                WorkSessionEntity(
                    taskId = taskId,
                    startedAt = startMs,
                    endedAt = endMs,
                    notes = notes.trim(),
                    workDayOverride = workDayOverride?.toString(),
                    isManual = true,
                    hasTimeRange = true
                )
            )
            dao.insertInterval(
                TimeIntervalEntity(
                    taskId = taskId,
                    sessionId = sessionId,
                    startedAt = startMs,
                    endedAt = endMs,
                    durationMs = duration,
                    notes = notes.trim()
                )
            )
            dao.task(taskId)?.let { dao.updateTask(it.copy(updatedAt = maxOf(it.updatedAt, clock.now().wallMs))) }
            sessionId
        }
    }

    suspend fun logManualDuration(
        title: String,
        notes: String,
        workDay: LocalDate,
        durationMs: Long,
        zone: ZoneId
    ): Long {
        require(title.isNotBlank())
        require(durationMs > 0L)
        return db.withTransaction {
            val taskId = findOrCreateTask(title)
            val nowMs = clock.now().wallMs
            val today = workdayForInstant(nowMs, zone, getWorkdayPolicy())
            val anchorStart = if (workDay == today) {
                (nowMs - durationMs).coerceAtLeast(workDay.atStartOfDay(zone).toInstant().toEpochMilli())
            } else {
                workDay.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            }
            val anchorEnd = anchorStart + durationMs
            val sessionId = dao.insertSession(
                WorkSessionEntity(
                    taskId = taskId,
                    startedAt = anchorStart,
                    endedAt = anchorEnd,
                    notes = notes.trim(),
                    workDayOverride = workDay.toString(),
                    isManual = true,
                    hasTimeRange = false
                )
            )
            dao.insertInterval(
                TimeIntervalEntity(
                    taskId = taskId,
                    sessionId = sessionId,
                    startedAt = anchorStart,
                    endedAt = anchorEnd,
                    durationMs = durationMs,
                    notes = notes.trim()
                )
            )
            dao.task(taskId)?.let { dao.updateTask(it.copy(updatedAt = maxOf(it.updatedAt, nowMs))) }
            sessionId
        }
    }

    suspend fun updateSessionDetails(
        sessionId: Long,
        notes: String,
        workDayOverride: LocalDate?,
        newStartMs: Long? = null,
        newEndMs: Long? = null,
        manualDurationMs: Long? = null,
        hasTimeRange: Boolean? = null,
        newTaskTitle: String? = null
    ) = db.withTransaction {
        val old = dao.session(sessionId) ?: return@withTransaction
        val trimmed = notes.trim()
        if (!newTaskTitle.isNullOrBlank()) {
            val cleanTitle = newTaskTitle.trim()
            dao.task(old.taskId)?.let { t ->
                if (t.title != cleanTitle) {
                    dao.updateTask(t.copy(title = cleanTitle, updatedAt = clock.now().wallMs))
                }
            }
        }
        val effectiveHasRange = hasTimeRange ?: old.hasTimeRange
        var updatedSession = old.copy(
            notes = trimmed,
            workDayOverride = workDayOverride?.toString(),
            hasTimeRange = effectiveHasRange
        )

        if (effectiveHasRange && newStartMs != null && newEndMs != null && newEndMs >= newStartMs) {
            val duration = TimeMath.safeDuration(newStartMs, newEndMs)
            dao.deleteIntervalsForSession(sessionId)
            if (duration > 0L) {
                dao.insertInterval(
                    TimeIntervalEntity(
                        taskId = old.taskId,
                        sessionId = sessionId,
                        startedAt = newStartMs,
                        endedAt = newEndMs,
                        durationMs = duration,
                        notes = trimmed
                    )
                )
            }
            updatedSession = updatedSession.copy(
                startedAt = newStartMs,
                endedAt = if (old.endedAt != null) newEndMs else null
            )
        } else if (!effectiveHasRange && manualDurationMs != null && manualDurationMs > 0L) {
            val anchorStart = old.startedAt
            val anchorEnd = anchorStart + manualDurationMs
            dao.deleteIntervalsForSession(sessionId)
            dao.insertInterval(
                TimeIntervalEntity(
                    taskId = old.taskId,
                    sessionId = sessionId,
                    startedAt = anchorStart,
                    endedAt = anchorEnd,
                    durationMs = manualDurationMs,
                    notes = trimmed
                )
            )
            updatedSession = updatedSession.copy(
                startedAt = anchorStart,
                endedAt = anchorEnd,
                isManual = true
            )
        }

        dao.updateSession(updatedSession)
    }

    suspend fun setSessionWorkDayOverride(sessionId: Long, workDay: LocalDate?) = db.withTransaction {
        val old = dao.session(sessionId) ?: return@withTransaction
        dao.updateSession(old.copy(workDayOverride = workDay?.toString()))
    }

    suspend fun setSessionNotes(sessionId: Long, notes: String) = db.withTransaction {
        val old = dao.session(sessionId) ?: return@withTransaction
        val trimmed = notes.trim()
        if (old.notes == trimmed) return@withTransaction
        dao.updateSession(old.copy(notes = trimmed))
    }

    suspend fun pruneShortEntries() {
        if (minSessionDurationMs <= 0L) return
        db.withTransaction {
            val activeSessionIds = dao.allActiveTrackers().map { it.sessionId }.toSet()
            val activeTaskIds = dao.allActiveTrackers().map { it.taskId }.toSet()
            for (session in dao.allSessions()) {
                if (session.endedAt != null && session.id !in activeSessionIds) {
                    if (dao.sessionMs(session.id) < minSessionDurationMs) {
                        dao.deleteSession(session.id)
                    }
                }
            }
            for (task in dao.allTasks()) {
                if (task.id !in activeTaskIds && dao.sessionCountForTask(task.id) == 0) {
                    dao.deleteTask(task.id)
                }
            }
        }
    }

    suspend fun deleteSessions(sessionIds: Collection<Long>) {
        if (sessionIds.isEmpty()) return
        db.withTransaction {
            val affectedTasks = mutableSetOf<Long>()
            for (sid in sessionIds.distinct()) {
                dao.session(sid)?.let { affectedTasks.add(it.taskId) }
                dao.deleteActiveTrackerBySession(sid)
                dao.deleteSession(sid)
            }
            for (tid in affectedTasks) {
                if (dao.sessionCountForTask(tid) == 0 && dao.activeTrackerForTask(tid) == null) {
                    dao.deleteTask(tid)
                }
            }
            syncLegacyTracking()
        }
    }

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
                dao.reassignActiveTrackers(source.id, targetTaskId)
                dao.deleteTask(source.id)
            }
            dao.updateTask(
                target.copy(
                    description = description,
                    projectId = projectId,
                    updatedAt = clock.now().wallMs
                )
            )
            syncLegacyTracking()
        }
    }

    suspend fun mergeSelectedGroups(selections: List<Pair<Long, List<Long>>>): Int = db.withTransaction {
        var mergedCount = 0
        for ((targetId, sourceIds) in selections) {
            val clean = sourceIds.distinct().filter { it != targetId }
            if (clean.isNotEmpty()) {
                mergeTasks(targetId, clean)
                mergedCount += clean.size
            }
        }
        mergedCount
    }

    suspend fun mergeAllDuplicateTasks(): Int = db.withTransaction {
        val groups = findDuplicateTaskGroups(dao.allTasks(), dao.allSessions())
        mergeSelectedDuplicateGroups(groups.map { it.normalizedName }.toSet())
    }

    suspend fun mergeSelectedDuplicateGroups(selectedNormalizedNames: Set<String>): Int = db.withTransaction {
        if (selectedNormalizedNames.isEmpty()) return@withTransaction 0
        val groups = findDuplicateTaskGroups(dao.allTasks(), dao.allSessions())
            .filter { it.normalizedName in selectedNormalizedNames }
        var mergedCount = 0
        for (group in groups) {
            val ids = group.duplicateTasks.map { it.id }
            if (ids.isNotEmpty()) {
                mergeTasks(group.primaryTask.id, ids)
                mergedCount += ids.size
            }
        }
        mergedCount
    }

    suspend fun checkTime(trackerId: Long? = null): TimeSnapshot = db.withTransaction {
        val tracker = resolveTracker(trackerId) ?: return@withTransaction TimeSnapshot(0, 0, null)
        val live = if (tracker.running) elapsed(tracker, clock.now()) else 0L
        TimeSnapshot(
            sessionMs = dao.sessionMs(tracker.sessionId) + live,
            taskMs = dao.taskMs(tracker.taskId) + live,
            sessionStartMs = dao.session(tracker.sessionId)?.startedAt
        )
    }

    internal fun elapsed(tracker: ActiveTrackerEntity, now: ClockSample = clock.now()): Long =
        TimeMath.elapsedMs(TimeAnchor(tracker.startWallMs, tracker.startElapsedMs, tracker.startBootId), now)

    internal fun elapsed(anchor: TrackingEntity, now: ClockSample = clock.now()): Long =
        TimeMath.elapsedMs(TimeAnchor(anchor.startWallMs, anchor.startElapsedMs, anchor.startBootId), now)

    internal fun currentDate(zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(clock.now().wallMs).atZone(zone).toLocalDate()

    internal fun currentWorkday(zone: ZoneId, policy: WorkdayPolicy): LocalDate =
        workdayForInstant(clock.now().wallMs, zone, policy)

    private suspend fun resolveTracker(trackerId: Long?): ActiveTrackerEntity? =
        if (trackerId != null) dao.activeTracker(trackerId) else dao.allActiveTrackers().firstOrNull()

    private suspend fun persistInterval(tracker: ActiveTrackerEntity, now: ClockSample) {
        val duration = elapsed(tracker, now)
        if (duration == 0L) return
        val end = tracker.startWallMs + duration
        dao.insertInterval(
            TimeIntervalEntity(
                taskId = tracker.taskId,
                sessionId = tracker.sessionId,
                startedAt = tracker.startWallMs,
                endedAt = end,
                durationMs = duration
            )
        )
    }

    private suspend fun syncLegacyTracking() {
        val primary = dao.allActiveTrackers().firstOrNull()
        if (primary == null) {
            dao.setTracking(TrackingEntity())
        } else {
            dao.setTracking(
                TrackingEntity(
                    id = 1,
                    taskId = primary.taskId,
                    sessionId = primary.sessionId,
                    running = primary.running,
                    startWallMs = primary.startWallMs,
                    startElapsedMs = primary.startElapsedMs,
                    startBootId = primary.startBootId
                )
            )
        }
    }

    suspend fun editInterval(id: Long, from: Long, to: Long, notes: String) {
        require(to >= from)
        db.withTransaction {
            dao.interval(id)?.let {
                dao.updateInterval(
                    it.copy(
                        startedAt = from,
                        endedAt = to,
                        durationMs = TimeMath.safeDuration(from, to),
                        notes = notes
                    )
                )
            }
        }
    }

    suspend fun deleteInterval(id: Long) = db.withTransaction { dao.deleteInterval(id) }

    suspend fun deleteSession(id: Long) = db.withTransaction {
        dao.deleteActiveTrackerBySession(id)
        dao.deleteSession(id)
        syncLegacyTracking()
    }

    suspend fun setProject(taskId: Long, projectId: Long?) {
        db.withTransaction {
            dao.task(taskId)?.let {
                dao.updateTask(it.copy(projectId = projectId, updatedAt = clock.now().wallMs))
            }
        }
    }
}
