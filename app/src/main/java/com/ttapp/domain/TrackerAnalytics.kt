package com.ttapp.domain

import com.ttapp.data.ActiveTrackerEntity
import com.ttapp.data.TaskEntity
import com.ttapp.data.TimeIntervalEntity
import com.ttapp.data.WorkSessionEntity
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

const val MIN_TRACKED_DURATION_MS = 60_000L

/**
 * Defines when a new logical workday begins.
 * With default 01:00, any session starting before 01:00 belongs to the previous day,
 * and sessions crossing 00:00 stay intact on the day they started instead of slicing at midnight.
 */
data class WorkdayPolicy(
    val cutoffHour: Int = 1,
    val cutoffMinute: Int = 0
) {
    val cutoffTime: LocalTime
        get() = LocalTime.of(cutoffHour.coerceIn(0, 12), cutoffMinute.coerceIn(0, 59))

    fun formatCutoff(): String =
        String.format(Locale.US, "%02d:%02d", cutoffHour.coerceIn(0, 12), cutoffMinute.coerceIn(0, 59))
}

fun workdayForInstant(
    epochMs: Long,
    zone: ZoneId,
    policy: WorkdayPolicy = WorkdayPolicy()
): LocalDate {
    val zdt = Instant.ofEpochMilli(epochMs).atZone(zone)
    val cutoff = policy.cutoffTime
    return if (cutoff > LocalTime.MIDNIGHT && zdt.toLocalTime().isBefore(cutoff)) {
        zdt.toLocalDate().minusDays(1)
    } else {
        zdt.toLocalDate()
    }
}

fun resolveSessionWorkDay(
    session: WorkSessionEntity,
    sessionIntervals: List<TimeIntervalEntity>,
    zone: ZoneId,
    policy: WorkdayPolicy = WorkdayPolicy()
): LocalDate {
    val override = session.workDayOverride?.trim()
    if (!override.isNullOrEmpty()) {
        try {
            return LocalDate.parse(override)
        } catch (_: Exception) {
            // Fall back to automatic rule if override is malformed.
        }
    }
    val anchorMs = sessionIntervals.minOfOrNull { it.startedAt } ?: session.startedAt
    return workdayForInstant(anchorMs, zone, policy)
}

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
private val DIACRITICS_AND_ZERO_WIDTH_REGEX = Regex("[\\p{Mn}\\u200B\\u200D\\u200E\\u200F\\uFEFF\\u0640]+")

/**
 * Normalizes task names across Unicode compatibility forms, Persian/Arabic character variants
 * (ك->ک, ي/ى->ی, Persian/Arabic digits->ASCII), ZWNJ half-spaces, case, spacing, and punctuation.
 */
fun normalizeTaskName(raw: String): String {
    val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
    val mapped = buildString(nfkc.length) {
        for (ch in nfkc) {
            when (ch) {
                '\u0643', '\u06AA' -> append('\u06A9') // Arabic Kaf -> Persian Kaf
                '\u064A', '\u0649', '\u06D2', '\u0626' -> append('\u06CC') // Arabic Yeh -> Persian Yeh
                '\u0629' -> append('\u0647') // Teh Marbuta -> Heh
                '\u0622', '\u0623', '\u0625' -> append('\u0627') // Alef variants -> Alef
                '\u200C' -> append(' ') // ZWNJ half-space -> regular space
                in '\u06F0'..'\u06F9' -> append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                in '\u0660'..'\u0669' -> append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                else -> append(ch)
            }
        }
    }
    val cleaned = DIACRITICS_AND_ZERO_WIDTH_REGEX.replace(mapped, "")
    val collapsed = NON_ALNUM_REGEX.replace(cleaned.trim(), " ").trim().lowercase(Locale.ROOT)
    return collapsed.ifBlank { cleaned.trim().lowercase(Locale.ROOT) }
}

fun formatHours(ms: Long): String {
    val hours = ms.coerceAtLeast(0L) / 3_600_000.0
    return String.format(Locale.US, "%.2f h", hours)
}

fun formatHoursDecimal(ms: Long): String {
    val hours = ms.coerceAtLeast(0L) / 3_600_000.0
    return String.format(Locale.US, "%.2f", hours)
}

fun csvSafeCell(value: String): String {
    val clean = value.replace("\r\n", " ").replace("\n", " ").replace("\r", " ")
    val safe = if (clean.startsWith('=') || clean.startsWith('+') ||
        clean.startsWith('-') || clean.startsWith('@')
    ) "'" + clean else clean
    return "\"" + safe.replace("\"", "\"\"") + "\""
}

fun filterValidSessionIntervals(
    intervals: List<TimeIntervalEntity>,
    activeSessionIds: Set<Long> = emptySet(),
    minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
): List<TimeIntervalEntity> {
    if (minSessionDurationMs <= 0L) return intervals
    val validSessionIds = intervals.groupBy { it.sessionId }
        .filter { (sessionId, rows) ->
            sessionId in activeSessionIds || rows.sumOf { it.durationMs } >= minSessionDurationMs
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

data class DuplicateTaskGroup(
    val normalizedName: String,
    val primaryTask: TaskEntity,
    val duplicateTasks: List<TaskEntity>
) {
    val allTasks: List<TaskEntity> get() = listOf(primaryTask) + duplicateTasks
}

fun findDuplicateTaskGroups(
    tasks: List<TaskEntity>,
    sessions: List<WorkSessionEntity>
): List<DuplicateTaskGroup> {
    val sessionsByTask = sessions.groupBy { it.taskId }
    return tasks
        .groupBy { normalizeTaskName(it.title) }
        .filter { (normalized, group) -> normalized.isNotBlank() && group.size >= 2 }
        .map { (normalized, group) ->
            val ordered = group.sortedWith(
                compareByDescending<TaskEntity> { sessionsByTask[it.id]?.size ?: 0 }
                    .thenByDescending { sessionsByTask[it.id]?.maxOfOrNull { s -> s.endedAt ?: s.startedAt } ?: it.updatedAt }
                    .thenBy { it.id }
            )
            DuplicateTaskGroup(
                normalizedName = normalized,
                primaryTask = ordered.first(),
                duplicateTasks = ordered.drop(1)
            )
        }
        .sortedBy { it.primaryTask.title.lowercase(Locale.ROOT) }
}

/**
 * Finds the best existing task matching [newTitle] by normalized name across all history,
 * preferring the task with the most sessions and most recent activity so new sessions
 * consistently unify under the canonical job/task rather than older stray duplicates.
 */
fun findCanonicalTaskByName(
    newTitle: String,
    tasks: List<TaskEntity>,
    sessions: List<WorkSessionEntity>
): TaskEntity? {
    val target = normalizeTaskName(newTitle)
    if (target.isBlank()) return null
    val matching = tasks.filter { normalizeTaskName(it.title) == target }
    if (matching.isEmpty()) return null
    val sessionsByTask = sessions.groupBy { it.taskId }
    return matching.sortedWith(
        compareByDescending<TaskEntity> { sessionsByTask[it.id]?.size ?: 0 }
            .thenByDescending { task ->
                sessionsByTask[task.id]?.maxOfOrNull { it.endedAt ?: it.startedAt } ?: task.updatedAt
            }
            .thenByDescending { it.updatedAt }
            .thenBy { it.id }
    ).first()
}

data class ResolvedSession(
    val session: WorkSessionEntity,
    val task: TaskEntity,
    val normalizedTaskName: String,
    val workDay: LocalDate,
    val firstStartMs: Long,
    val lastEndMs: Long,
    val durationMs: Long,
    val isRunning: Boolean,
    val isPausedActive: Boolean,
    val activeTrackerId: Long?
)

fun resolveValidSessions(
    tasks: List<TaskEntity>,
    sessions: List<WorkSessionEntity>,
    intervals: List<TimeIntervalEntity>,
    activeTrackers: List<ActiveTrackerEntity>,
    liveDurationsBySession: Map<Long, Long>,
    zone: ZoneId,
    policy: WorkdayPolicy = WorkdayPolicy(),
    minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
): List<ResolvedSession> {
    val tasksById = tasks.associateBy { it.id }
    val intervalsBySession = intervals.groupBy { it.sessionId }
    val trackerBySession = activeTrackers.associateBy { it.sessionId }

    val out = mutableListOf<ResolvedSession>()
    for (session in sessions) {
        val task = tasksById[session.taskId] ?: continue
        val tracker = trackerBySession[session.id]
        val savedRows = intervalsBySession[session.id].orEmpty()
        val liveMs = if (tracker?.running == true) (liveDurationsBySession[session.id] ?: 0L) else 0L
        val savedMs = savedRows.sumOf { it.durationMs }
        val totalMs = savedMs + liveMs
        val isActive = tracker != null
        if (!isActive && minSessionDurationMs > 0L && totalMs < minSessionDurationMs) continue
        if (!isActive && totalMs <= 0L) continue

        val workDay = resolveSessionWorkDay(session, savedRows, zone, policy)
        val firstStart = listOfNotNull(
            savedRows.minOfOrNull { it.startedAt },
            tracker?.takeIf { it.running }?.startWallMs,
            session.startedAt
        ).minOrNull() ?: session.startedAt
        val lastEnd = listOfNotNull(
            savedRows.maxOfOrNull { it.endedAt },
            tracker?.takeIf { it.running }?.let { it.startWallMs + liveMs },
            session.endedAt,
            session.startedAt + totalMs
        ).maxOrNull() ?: (firstStart + totalMs)

        out.add(
            ResolvedSession(
                session = session,
                task = task,
                normalizedTaskName = normalizeTaskName(task.title),
                workDay = workDay,
                firstStartMs = firstStart,
                lastEndMs = lastEnd,
                durationMs = totalMs,
                isRunning = tracker?.running == true,
                isPausedActive = tracker != null && !tracker.running,
                activeTrackerId = tracker?.id
            )
        )
    }
    return out
}

data class HomeTaskGroup(
    val day: LocalDate,
    val normalizedName: String,
    val displayTitle: String,
    val primaryTaskId: Long,
    val allTaskIds: Set<Long>,
    val sessions: List<ResolvedSession>,
    val totalDurationMs: Long,
    val latestActivityMs: Long,
    val hasRunningSession: Boolean
)

data class HomeDayGroup(
    val day: LocalDate,
    val totalDurationMs: Long,
    val taskGroups: List<HomeTaskGroup>
)

fun buildHomeDayGroups(
    resolvedSessions: List<ResolvedSession>,
    allTasks: List<TaskEntity>,
    allSessions: List<WorkSessionEntity>
): List<HomeDayGroup> {
    val canonicalByNormalized = allTasks
        .groupBy { normalizeTaskName(it.title) }
        .mapValues { (_, group) ->
            findCanonicalTaskByName(group.first().title, group, allSessions) ?: group.first()
        }

    return resolvedSessions
        .groupBy { it.workDay }
        .entries
        .sortedByDescending { it.key }
        .map { (day, daySessions) ->
            val taskGroups = daySessions
                .groupBy { it.normalizedTaskName.ifBlank { "task-${it.task.id}" } }
                .map { (normalized, groupSessions) ->
                    val sortedSessions = groupSessions.sortedWith(
                        compareByDescending<ResolvedSession> { it.isRunning }
                            .thenByDescending { it.isPausedActive }
                            .thenByDescending { it.lastEndMs }
                            .thenByDescending { it.firstStartMs }
                            .thenByDescending { it.session.id }
                    )
                    val canonical = canonicalByNormalized[normalized] ?: sortedSessions.first().task
                    val hasRunning = sortedSessions.any { it.isRunning }
                    val latest = sortedSessions.maxOf { maxOf(it.lastEndMs, it.firstStartMs) }
                    HomeTaskGroup(
                        day = day,
                        normalizedName = normalized,
                        displayTitle = canonical.title,
                        primaryTaskId = canonical.id,
                        allTaskIds = sortedSessions.map { it.task.id }.toSet(),
                        sessions = sortedSessions,
                        totalDurationMs = sortedSessions.sumOf { it.durationMs },
                        latestActivityMs = latest,
                        hasRunningSession = hasRunning
                    )
                }
                .sortedWith(
                    compareByDescending<HomeTaskGroup> { it.hasRunningSession }
                        .thenByDescending { it.latestActivityMs }
                        .thenBy { it.displayTitle.lowercase(Locale.ROOT) }
                )

            HomeDayGroup(
                day = day,
                totalDurationMs = taskGroups.sumOf { it.totalDurationMs },
                taskGroups = taskGroups
            )
        }
}

data class TaskHoursInsight(
    val normalizedName: String,
    val taskId: Long,
    val title: String,
    val dailyMs: Long,
    val monthlyMs: Long,
    val yearlyMs: Long,
    val totalMs: Long,
    val activeDays: Int,
    val sessionCount: Int,
    val latestActivityMs: Long = 0L
) {
    val avgPerDayMs: Long get() = if (activeDays > 0) totalMs / activeDays else 0L
    val avgPerSessionMs: Long get() = if (sessionCount > 0) totalMs / sessionCount else 0L
}

data class PeriodTaskBreakdown(
    val normalizedName: String,
    val taskId: Long,
    val title: String,
    val durationMs: Long,
    val latestActivityMs: Long = 0L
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

enum class InsightSortOrder(val label: String) {
    Latest("Latest"),
    MostHours("Most hours")
}

/**
 * Builds normalized Insights report where tasks sharing the same normalized name
 * are automatically unified across task cards and daily/monthly/yearly breakdowns,
 * supports filtering by normalized task set, and orders chronologically descending by default.
 */
fun buildInsightsReport(
    tasks: List<TaskEntity>,
    sessions: List<WorkSessionEntity>,
    intervals: List<TimeIntervalEntity>,
    zone: ZoneId,
    today: LocalDate = LocalDate.now(zone),
    policy: WorkdayPolicy = WorkdayPolicy(),
    activeTrackers: List<ActiveTrackerEntity> = emptyList(),
    liveDurationsBySession: Map<Long, Long> = emptyMap(),
    minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS,
    selectedNormalizedTasks: Set<String> = emptySet(),
    sortOrder: InsightSortOrder = InsightSortOrder.Latest
): InsightsReport {
    val allResolved = resolveValidSessions(
        tasks = tasks,
        sessions = sessions,
        intervals = intervals,
        activeTrackers = activeTrackers,
        liveDurationsBySession = liveDurationsBySession,
        zone = zone,
        policy = policy,
        minSessionDurationMs = minSessionDurationMs
    )
    val resolved = if (selectedNormalizedTasks.isEmpty()) allResolved
    else allResolved.filter { it.normalizedTaskName in selectedNormalizedTasks }

    val currentMonth = YearMonth.from(today)
    val currentYear = today.year

    val canonicalByNorm = tasks
        .groupBy { normalizeTaskName(it.title) }
        .mapValues { (_, group) ->
            findCanonicalTaskByName(group.first().title, group, sessions) ?: group.first()
        }

    val perDayByNorm = mutableMapOf<LocalDate, MutableMap<String, Pair<Long, Long>>>()
    val perMonthByNorm = mutableMapOf<YearMonth, MutableMap<String, Pair<Long, Long>>>()
    val perYearByNorm = mutableMapOf<Int, MutableMap<String, Pair<Long, Long>>>()

    val unsortedInsights = resolved
        .groupBy { it.normalizedTaskName.ifBlank { "task-${it.task.id}" } }
        .mapNotNull { (norm, groupSessions) ->
            val totalMs = groupSessions.sumOf { it.durationMs }
            if (totalMs <= 0L) return@mapNotNull null
            val canonical = canonicalByNorm[norm] ?: groupSessions.first().task

            var dailyMs = 0L
            var monthlyMs = 0L
            var yearlyMs = 0L
            var latestMs = 0L
            val activeDaySet = mutableSetOf<LocalDate>()

            for (entry in groupSessions) {
                if (entry.durationMs <= 0L) continue
                val d = entry.workDay
                val ts = maxOf(entry.lastEndMs, entry.firstStartMs)
                if (ts > latestMs) latestMs = ts
                activeDaySet.add(d)
                if (d == today) dailyMs += entry.durationMs
                val ym = YearMonth.from(d)
                if (ym == currentMonth) monthlyMs += entry.durationMs
                if (d.year == currentYear) yearlyMs += entry.durationMs

                val dayMap = perDayByNorm.getOrPut(d) { mutableMapOf() }
                val prevDay = dayMap[norm]
                dayMap[norm] = ((prevDay?.first ?: 0L) + entry.durationMs) to maxOf(prevDay?.second ?: 0L, ts)

                val monthMap = perMonthByNorm.getOrPut(ym) { mutableMapOf() }
                val prevMonth = monthMap[norm]
                monthMap[norm] = ((prevMonth?.first ?: 0L) + entry.durationMs) to maxOf(prevMonth?.second ?: 0L, ts)

                val yearMap = perYearByNorm.getOrPut(d.year) { mutableMapOf() }
                val prevYear = yearMap[norm]
                yearMap[norm] = ((prevYear?.first ?: 0L) + entry.durationMs) to maxOf(prevYear?.second ?: 0L, ts)
            }

            TaskHoursInsight(
                normalizedName = norm,
                taskId = canonical.id,
                title = canonical.title,
                dailyMs = dailyMs,
                monthlyMs = monthlyMs,
                yearlyMs = yearlyMs,
                totalMs = totalMs,
                activeDays = activeDaySet.size,
                sessionCount = groupSessions.size,
                latestActivityMs = latestMs
            )
        }

    val taskInsights = when (sortOrder) {
        InsightSortOrder.Latest -> unsortedInsights.sortedWith(
            compareByDescending<TaskHoursInsight> { it.latestActivityMs }
                .thenByDescending { it.totalMs }
                .thenBy { it.title.lowercase(Locale.ROOT) }
        )
        InsightSortOrder.MostHours -> unsortedInsights.sortedWith(
            compareByDescending<TaskHoursInsight> { it.totalMs }
                .thenByDescending { it.latestActivityMs }
                .thenBy { it.title.lowercase(Locale.ROOT) }
        )
    }

    val dayFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    val monthFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())

    fun toBreakdowns(map: Map<String, Pair<Long, Long>>): List<PeriodTaskBreakdown> {
        val list = map.entries
            .filter { it.value.first > 0L }
            .map { (norm, pair) ->
                val canonical = canonicalByNorm[norm]
                PeriodTaskBreakdown(
                    normalizedName = norm,
                    taskId = canonical?.id ?: 0L,
                    title = canonical?.title ?: norm,
                    durationMs = pair.first,
                    latestActivityMs = pair.second
                )
            }
        return when (sortOrder) {
            InsightSortOrder.Latest -> list.sortedWith(
                compareByDescending<PeriodTaskBreakdown> { it.latestActivityMs }
                    .thenByDescending { it.durationMs }
                    .thenBy { it.title.lowercase(Locale.ROOT) }
            )
            InsightSortOrder.MostHours -> list.sortedWith(
                compareByDescending<PeriodTaskBreakdown> { it.durationMs }
                    .thenByDescending { it.latestActivityMs }
                    .thenBy { it.title.lowercase(Locale.ROOT) }
            )
        }
    }

    val dailySummaries = perDayByNorm.entries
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

    val monthlySummaries = perMonthByNorm.entries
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

    val yearlySummaries = perYearByNorm.entries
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

enum class CsvDateCalendar(val label: String) {
    Gregorian("Gregorian"),
    Shamsi("Shamsi"),
    Both("Both")
}

data class CsvExportOptions(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val selectedNormalizedTasks: Set<String> = emptySet(), // empty = all tasks
    val dateCalendar: CsvDateCalendar = CsvDateCalendar.Both
)

/**
 * Generates a human-readable grouped CSV (Option A) with UTF-8 BOM for Excel compatibility.
 * Supports Gregorian, Shamsi (Jalali), or Both date columns.
 * Each normalized task/job is emitted as a unit containing all its sessions (with individual descriptions),
 * followed by a Task Subtotal row, and a Grand Total row at the bottom.
 */
fun buildGroupedCsv(
    resolvedSessions: List<ResolvedSession>,
    allTasks: List<TaskEntity>,
    allSessions: List<WorkSessionEntity>,
    options: CsvExportOptions,
    zone: ZoneId
): String {
    val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    val canonicalByNorm = allTasks
        .groupBy { normalizeTaskName(it.title) }
        .mapValues { (_, group) ->
            findCanonicalTaskByName(group.first().title, group, allSessions) ?: group.first()
        }

    val filtered = resolvedSessions.filter { entry ->
        !entry.workDay.isBefore(options.startDate) &&
            !entry.workDay.isAfter(options.endDate) &&
            (options.selectedNormalizedTasks.isEmpty() || entry.normalizedTaskName in options.selectedNormalizedTasks)
    }

    val startShamsi = JalaliDate.fromGregorian(options.startDate).formatIso()
    val endShamsi = JalaliDate.fromGregorian(options.endDate).formatIso()
    val includeBoth = options.dateCalendar == CsvDateCalendar.Both
    val blankRow = if (includeBoth) ",,,,,,,,\n" else ",,,,,,,\n"

    val sb = StringBuilder()
    sb.append('\uFEFF') // UTF-8 BOM so Excel displays Persian/Unicode properly
    when (options.dateCalendar) {
        CsvDateCalendar.Gregorian ->
            sb.append("Task / Job,Workday,Start,End,Duration (HH:MM:SS),Duration (Hours),Entry Type,Description\n")
        CsvDateCalendar.Shamsi ->
            sb.append("Task / Job,Workday (Shamsi),Start,End,Duration (HH:MM:SS),Duration (Hours),Entry Type,Description\n")
        CsvDateCalendar.Both ->
            sb.append("Task / Job,Workday (Gregorian),Workday (Shamsi),Start,End,Duration (HH:MM:SS),Duration (Hours),Entry Type,Description\n")
    }

    val grouped = filtered
        .groupBy { it.normalizedTaskName.ifBlank { "task-${it.task.id}" } }
        .entries
        .sortedByDescending { (_, rows) -> rows.sumOf { it.durationMs } }

    var grandTotalMs = 0L
    var grandSessionCount = 0

    fun dateCells(day: LocalDate): List<String> = when (options.dateCalendar) {
        CsvDateCalendar.Gregorian -> listOf(csvSafeCell(day.toString()))
        CsvDateCalendar.Shamsi -> listOf(csvSafeCell(JalaliDate.fromGregorian(day).formatIso()))
        CsvDateCalendar.Both -> listOf(
            csvSafeCell(day.toString()),
            csvSafeCell(JalaliDate.fromGregorian(day).formatIso())
        )
    }

    fun rangeCells(): List<String> = when (options.dateCalendar) {
        CsvDateCalendar.Gregorian -> listOf(csvSafeCell("${options.startDate} to ${options.endDate}"))
        CsvDateCalendar.Shamsi -> listOf(csvSafeCell("$startShamsi to $endShamsi"))
        CsvDateCalendar.Both -> listOf(
            csvSafeCell("${options.startDate} to ${options.endDate}"),
            csvSafeCell("$startShamsi to $endShamsi")
        )
    }

    for ((index, entry) in grouped.withIndex()) {
        val (norm, rows) = entry
        val taskTitle = canonicalByNorm[norm]?.title ?: rows.first().task.title
        val sortedRows = rows.sortedWith(
            compareBy<ResolvedSession>({ it.workDay }, { it.firstStartMs }, { it.session.id })
        )
        var taskTotalMs = 0L
        for (s in sortedRows) {
            taskTotalMs += s.durationMs
            val startStr = if (s.session.hasTimeRange) {
                Instant.ofEpochMilli(s.firstStartMs).atZone(zone).toLocalTime().format(timeFmt)
            } else "Manual"
            val endStr = when {
                !s.session.hasTimeRange -> "—"
                s.isRunning -> "Running"
                else -> Instant.ofEpochMilli(s.lastEndMs).atZone(zone).toLocalTime().format(timeFmt)
            }
            val typeStr = when {
                s.session.isManual && !s.session.hasTimeRange -> "Manual (Duration)"
                s.session.isManual -> "Manual (Range)"
                else -> "Tracked"
            }
            val desc = s.session.notes.ifBlank { s.task.description }
            val cols = buildList {
                add(csvSafeCell(taskTitle))
                addAll(dateCells(s.workDay))
                add(csvSafeCell(startStr))
                add(csvSafeCell(endStr))
                add(csvSafeCell(TimeMath.format(s.durationMs)))
                add(formatHoursDecimal(s.durationMs))
                add(csvSafeCell(typeStr))
                add(csvSafeCell(desc))
            }
            sb.append(cols.joinToString(",")).append('\n')
        }
        grandTotalMs += taskTotalMs
        grandSessionCount += sortedRows.size
        val subCols = buildList {
            add(csvSafeCell("$taskTitle — SUBTOTAL (${sortedRows.size} ${if (sortedRows.size == 1) "session" else "sessions"})"))
            addAll(rangeCells())
            add(csvSafeCell(""))
            add(csvSafeCell(""))
            add(csvSafeCell(TimeMath.format(taskTotalMs)))
            add(formatHoursDecimal(taskTotalMs))
            add(csvSafeCell("SUBTOTAL"))
            add(csvSafeCell(""))
        }
        sb.append(subCols.joinToString(",")).append('\n')
        if (index < grouped.lastIndex) {
            sb.append(blankRow)
        }
    }

    if (grandSessionCount > 0) {
        sb.append(blankRow)
    }
    val grandCols = buildList {
        add(csvSafeCell("GRAND TOTAL ($grandSessionCount ${if (grandSessionCount == 1) "session" else "sessions"})"))
        addAll(rangeCells())
        add(csvSafeCell(""))
        add(csvSafeCell(""))
        add(csvSafeCell(TimeMath.format(grandTotalMs)))
        add(formatHoursDecimal(grandTotalMs))
        add(csvSafeCell("TOTAL"))
        add(csvSafeCell(""))
    }
    sb.append(grandCols.joinToString(",")).append('\n')

    return sb.toString()
}
