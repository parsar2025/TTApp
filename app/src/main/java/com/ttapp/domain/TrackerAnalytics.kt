package com.ttapp.domain

import com.ttapp.data.TaskEntity
import com.ttapp.data.TimeIntervalEntity
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

const val MIN_TRACKED_DURATION_MS = 60_000L

data class DailyWork(val duration: Long, val firstStart: Long, val lastEnd: Long)

fun splitDailyWork(intervals: List<TimeIntervalEntity>, zone: ZoneId): Map<LocalDate, DailyWork> {
    val days = sortedMapOf<LocalDate, DailyWork>()
    for (item in intervals) {
        var pos = item.startedAt
        while (pos < item.endedAt) {
            val date = Instant.ofEpochMilli(pos).atZone(zone).toLocalDate()
            val next = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val end = minOf(next, item.endedAt)
            if (end <= pos) break
            val earlier = days[date]
            days[date] = DailyWork(
                duration = (earlier?.duration ?: 0L) + (end - pos),
                firstStart = minOf(earlier?.firstStart ?: pos, pos),
                lastEnd = maxOf(earlier?.lastEnd ?: end, end)
            )
            pos = end
        }
    }
    return days
}

private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")

/** Normalizes task names across case, spacing, and punctuation for matching/merging. */
fun normalizeTaskName(raw: String): String {
    val collapsed = NON_ALNUM_REGEX.replace(raw.trim(), " ").trim().lowercase(Locale.ROOT)
    return collapsed.ifBlank { raw.trim().lowercase(Locale.ROOT) }
}

fun formatHours(ms: Long): String {
    val hours = ms.coerceAtLeast(0L) / 3_600_000.0
    return String.format(Locale.US, "%.2f h", hours)
}

fun filterValidSessionIntervals(
    intervals: List<TimeIntervalEntity>,
    activeSessionId: Long? = null,
    minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
): List<TimeIntervalEntity> {
    if (minSessionDurationMs <= 0L) return intervals
    val validSessionIds = intervals.groupBy { it.sessionId }
        .filter { (sessionId, rows) ->
            sessionId == activeSessionId || rows.sumOf { it.durationMs } >= minSessionDurationMs
        }
        .keys
    return intervals.filter { it.sessionId in validSessionIds }
}

data class TaskSuggestion(
    val taskId: Long,
    val title: String,
    val normalizedName: String,
    val usageCount: Int,
    val totalDurationMs: Long,
    val lastUsedAt: Long
)

fun buildTaskSuggestions(
    tasks: List<TaskEntity>,
    intervals: List<TimeIntervalEntity>,
    query: String,
    minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
): List<TaskSuggestion> {
    val validIntervals = filterValidSessionIntervals(intervals, minSessionDurationMs = minSessionDurationMs)
    val intervalsByTask = validIntervals.groupBy { it.taskId }

    data class TaskUsage(
        val task: TaskEntity,
        val normalized: String,
        val sessions: Int,
        val totalMs: Long,
        val lastUsedAt: Long
    )

    val usages = tasks.mapNotNull { task ->
        val normalized = normalizeTaskName(task.title)
        if (normalized.isBlank()) return@mapNotNull null
        val rows = intervalsByTask[task.id].orEmpty()
        val sessions = rows.map { it.sessionId }.distinct().size
        val totalMs = rows.sumOf { it.durationMs }
        if (sessions == 0) return@mapNotNull null
        val lastUsed = rows.maxOfOrNull { it.endedAt } ?: task.updatedAt
        TaskUsage(task, normalized, sessions, totalMs, lastUsed)
    }

    val grouped = usages.groupBy { it.normalized }.values.map { group ->
        val representative = group.maxWith(
            compareBy<TaskUsage>({ it.sessions }, { it.lastUsedAt }, { it.task.updatedAt })
        )
        TaskSuggestion(
            taskId = representative.task.id,
            title = representative.task.title,
            normalizedName = representative.normalized,
            usageCount = group.sumOf { it.sessions },
            totalDurationMs = group.sumOf { it.totalMs },
            lastUsedAt = group.maxOf { it.lastUsedAt }
        )
    }

    val trimmedQuery = query.trim()
    val normalizedQuery = normalizeTaskName(trimmedQuery)
    val filtered = if (trimmedQuery.isBlank()) {
        grouped
    } else {
        grouped.filter { suggestion ->
            suggestion.title.contains(trimmedQuery, ignoreCase = true) ||
                (normalizedQuery.isNotBlank() && suggestion.normalizedName.contains(normalizedQuery))
        }
    }

    return filtered.sortedWith(
        compareByDescending<TaskSuggestion> { it.usageCount }
            .thenByDescending { it.totalDurationMs }
            .thenByDescending { it.lastUsedAt }
            .thenBy { it.title.lowercase(Locale.ROOT) }
    )
}

data class SameDayMergeCandidate(
    val day: LocalDate,
    val normalizedName: String,
    val primaryTask: TaskEntity,
    val duplicateTasks: List<TaskEntity>
) {
    val allTasks: List<TaskEntity> get() = listOf(primaryTask) + duplicateTasks
}

fun findSameDayMergeCandidates(
    tasks: List<TaskEntity>,
    intervals: List<TimeIntervalEntity>,
    zone: ZoneId,
    activeSessionId: Long? = null,
    minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
): Map<LocalDate, List<SameDayMergeCandidate>> {
    val validIntervals = filterValidSessionIntervals(intervals, activeSessionId, minSessionDurationMs)
    val tasksById = tasks.associateBy { it.id }
    val sessionCountByTask = validIntervals.groupBy { it.taskId }
        .mapValues { (_, rows) -> rows.map { it.sessionId }.distinct().size }

    val tasksByDay = mutableMapOf<LocalDate, MutableSet<Long>>()
    for ((taskId, rows) in validIntervals.groupBy { it.taskId }) {
        if (taskId !in tasksById) continue
        val dayWork = splitDailyWork(rows, zone)
        for ((day, work) in dayWork) {
            val hasActive = activeSessionId != null && rows.any { it.sessionId == activeSessionId }
            if (hasActive || work.duration >= minSessionDurationMs) {
                tasksByDay.getOrPut(day) { mutableSetOf() }.add(taskId)
            }
        }
    }

    val result = sortedMapOf<LocalDate, List<SameDayMergeCandidate>>()
    for ((day, taskIds) in tasksByDay) {
        val dayTasks = taskIds.mapNotNull { tasksById[it] }
        val candidates = dayTasks
            .groupBy { normalizeTaskName(it.title) }
            .filter { (normalized, group) -> normalized.isNotBlank() && group.size >= 2 }
            .map { (normalized, group) ->
                val ordered = group.sortedWith(
                    compareByDescending<TaskEntity> { sessionCountByTask[it.id] ?: 0 }
                        .thenBy { it.createdAt }
                        .thenBy { it.id }
                )
                SameDayMergeCandidate(
                    day = day,
                    normalizedName = normalized,
                    primaryTask = ordered.first(),
                    duplicateTasks = ordered.drop(1)
                )
            }
            .sortedBy { it.primaryTask.title.lowercase(Locale.ROOT) }
        if (candidates.isNotEmpty()) {
            result[day] = candidates
        }
    }
    return result
}

fun findSameDayMatchForNewTask(
    newTitle: String,
    tasks: List<TaskEntity>,
    intervals: List<TimeIntervalEntity>,
    today: LocalDate,
    zone: ZoneId,
    activeTaskId: Long? = null,
    activeSessionId: Long? = null,
    minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
): TaskEntity? {
    val target = normalizeTaskName(newTitle)
    if (target.isBlank()) return null

    val validIntervals = filterValidSessionIntervals(intervals, activeSessionId, minSessionDurationMs)
    val intervalsByTask = validIntervals.groupBy { it.taskId }

    val todayTaskIds = mutableSetOf<Long>()
    for ((taskId, rows) in intervalsByTask) {
        val work = splitDailyWork(rows, zone)[today]
        val hasActive = activeSessionId != null && rows.any { it.sessionId == activeSessionId }
        if (work != null && (hasActive || work.duration >= minSessionDurationMs)) {
            todayTaskIds.add(taskId)
        }
    }
    if (activeTaskId != null) todayTaskIds.add(activeTaskId)

    val matching = tasks.filter { it.id in todayTaskIds && normalizeTaskName(it.title) == target }
    if (matching.isEmpty()) return null

    return matching.sortedWith(
        compareByDescending<TaskEntity> { task ->
            intervalsByTask[task.id].orEmpty().map { it.sessionId }.distinct().size
        }.thenBy { it.createdAt }.thenBy { it.id }
    ).first()
}

data class TaskHoursInsight(
    val taskId: Long,
    val title: String,
    val dailyMs: Long,
    val monthlyMs: Long,
    val yearlyMs: Long,
    val totalMs: Long,
    val activeDays: Int,
    val sessionCount: Int
) {
    val avgPerDayMs: Long get() = if (activeDays > 0) totalMs / activeDays else 0L
    val avgPerSessionMs: Long get() = if (sessionCount > 0) totalMs / sessionCount else 0L
}

data class PeriodTaskBreakdown(
    val taskId: Long,
    val title: String,
    val durationMs: Long
)

data class PeriodSummary(
    val key: String,
    val label: String,
    val totalMs: Long,
    val tasks: List<PeriodTaskBreakdown>
)

data class InsightsReport(
    val todayMs: Long,
    val monthMs: Long,
    val yearMs: Long,
    val taskInsights: List<TaskHoursInsight>,
    val dailySummaries: List<PeriodSummary>,
    val monthlySummaries: List<PeriodSummary>,
    val yearlySummaries: List<PeriodSummary>
)

fun buildInsightsReport(
    tasks: List<TaskEntity>,
    intervals: List<TimeIntervalEntity>,
    zone: ZoneId,
    today: LocalDate = LocalDate.now(zone),
    activeSessionId: Long? = null,
    minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
): InsightsReport {
    val validIntervals = filterValidSessionIntervals(intervals, activeSessionId, minSessionDurationMs)
    val intervalsByTask = validIntervals.groupBy { it.taskId }
    val currentMonth = YearMonth.from(today)
    val currentYear = today.year

    val perDayByTask = mutableMapOf<LocalDate, MutableMap<Long, Long>>()
    val perMonthByTask = mutableMapOf<YearMonth, MutableMap<Long, Long>>()
    val perYearByTask = mutableMapOf<Int, MutableMap<Long, Long>>()
    val taskTitles = tasks.associate { it.id to it.title }

    val taskInsights = mutableListOf<TaskHoursInsight>()
    for (task in tasks) {
        val rows = intervalsByTask[task.id].orEmpty()
        if (rows.isEmpty()) continue
        val dayWork = splitDailyWork(rows, zone)
        val totalMs = dayWork.values.sumOf { it.duration }
        if (totalMs <= 0L) continue

        var dailyMs = 0L
        var monthlyMs = 0L
        var yearlyMs = 0L
        var activeDays = 0

        for ((date, work) in dayWork) {
            if (work.duration <= 0L) continue
            activeDays++
            if (date == today) dailyMs += work.duration
            val ym = YearMonth.from(date)
            if (ym == currentMonth) monthlyMs += work.duration
            if (date.year == currentYear) yearlyMs += work.duration

            val dayMap = perDayByTask.getOrPut(date) { mutableMapOf() }
            dayMap[task.id] = (dayMap[task.id] ?: 0L) + work.duration

            val monthMap = perMonthByTask.getOrPut(ym) { mutableMapOf() }
            monthMap[task.id] = (monthMap[task.id] ?: 0L) + work.duration

            val yearMap = perYearByTask.getOrPut(date.year) { mutableMapOf() }
            yearMap[task.id] = (yearMap[task.id] ?: 0L) + work.duration
        }

        val sessionCount = rows.map { it.sessionId }.distinct().size
        taskInsights.add(
            TaskHoursInsight(
                taskId = task.id,
                title = task.title,
                dailyMs = dailyMs,
                monthlyMs = monthlyMs,
                yearlyMs = yearlyMs,
                totalMs = totalMs,
                activeDays = activeDays,
                sessionCount = sessionCount
            )
        )
    }

    taskInsights.sortWith(
        compareByDescending<TaskHoursInsight> { it.totalMs }
            .thenBy { it.title.lowercase(Locale.ROOT) }
    )

    val dayFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    val monthFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())

    fun toBreakdowns(map: Map<Long, Long>): List<PeriodTaskBreakdown> =
        map.entries
            .filter { it.value > 0L }
            .map { (taskId, ms) -> PeriodTaskBreakdown(taskId, taskTitles[taskId] ?: "Task", ms) }
            .sortedWith(compareByDescending<PeriodTaskBreakdown> { it.durationMs }.thenBy { it.title.lowercase(Locale.ROOT) })

    val dailySummaries = perDayByTask.entries
        .sortedByDescending { it.key }
        .map { (date, map) ->
            val breakdowns = toBreakdowns(map)
            PeriodSummary(
                key = date.toString(),
                label = date.format(dayFormatter),
                totalMs = breakdowns.sumOf { it.durationMs },
                tasks = breakdowns
            )
        }

    val monthlySummaries = perMonthByTask.entries
        .sortedByDescending { it.key }
        .map { (ym, map) ->
            val breakdowns = toBreakdowns(map)
            PeriodSummary(
                key = ym.toString(),
                label = ym.format(monthFormatter),
                totalMs = breakdowns.sumOf { it.durationMs },
                tasks = breakdowns
            )
        }

    val yearlySummaries = perYearByTask.entries
        .sortedByDescending { it.key }
        .map { (year, map) ->
            val breakdowns = toBreakdowns(map)
            PeriodSummary(
                key = year.toString(),
                label = year.toString(),
                totalMs = breakdowns.sumOf { it.durationMs },
                tasks = breakdowns
            )
        }

    return InsightsReport(
        todayMs = taskInsights.sumOf { it.dailyMs },
        monthMs = taskInsights.sumOf { it.monthlyMs },
        yearMs = taskInsights.sumOf { it.yearlyMs },
        taskInsights = taskInsights,
        dailySummaries = dailySummaries,
        monthlySummaries = monthlySummaries,
        yearlySummaries = yearlySummaries
    )
}
