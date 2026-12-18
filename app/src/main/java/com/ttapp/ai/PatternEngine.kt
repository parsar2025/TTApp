package com.ttapp.ai

import com.ttapp.data.TaskEntity
import com.ttapp.data.TimeIntervalEntity
import com.ttapp.data.WorkSessionEntity
import com.ttapp.domain.*
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

enum class DayBlock(val label: String, val startHour: Int, val endHour: Int) {
    EARLY_MORNING("Early Morning (05–09)", 5, 9),
    MORNING("Morning (09–12)", 9, 12),
    MIDDAY("Midday (12–15)", 12, 15),
    AFTERNOON("Afternoon (15–18)", 15, 18),
    EVENING("Evening (18–22)", 18, 22),
    LATE_NIGHT("Late Night (22–05)", 22, 5);

    companion object {
        fun forHour(hour: Int): DayBlock = when (hour) {
            in 5..8 -> EARLY_MORNING
            in 9..11 -> MORNING
            in 12..14 -> MIDDAY
            in 15..17 -> AFTERNOON
            in 18..21 -> EVENING
            else -> LATE_NIGHT
        }
    }
}

data class NextTaskRecommendation(
    val normalizedName: String,
    val title: String,
    val confidencePercent: Int,
    val suggestedBlockMinutes: Int,
    val reason: String
)

data class TaskTransitionPattern(
    val fromTitle: String,
    val toTitle: String,
    val count: Int,
    val probabilityPercent: Int
)

data class TaskFocusProfile(
    val normalizedName: String,
    val title: String,
    val sessionCount: Int,
    val totalMs: Long,
    val medianSessionMinutes: Int,
    val bestBlock: DayBlock,
    val daysSinceLastTracked: Long,
    val avgPauseIntervalsPerSession: Double
)

data class PatternInsightCard(
    val title: String,
    val detail: String,
    val tag: String
)

data class PersonalPatternReport(
    val totalSessionsAnalyzed: Int,
    val totalTrackedHours: Double,
    val currentBlock: DayBlock,
    val peakHourStart: Int?,
    val peakHourLabel: String,
    val medianFocusMinutes: Int,
    val lateNightPercent: Int,
    val recommendations: List<NextTaskRecommendation>,
    val transitions: List<TaskTransitionPattern>,
    val taskProfiles: List<TaskFocusProfile>,
    val insights: List<PatternInsightCard>,
    val lastCompletedTaskTitle: String?
)

/**
 * 100% on-device statistical ML engine that learns personal work rhythms directly from Room history:
 * - Time-of-day & weekday/weekend smoothed affinity model
 * - First-order Markov task-transition model (P(next | last))
 * - Focus block length, fragmentation, late-night drift & neglect scoring
 */
object PatternEngine {

    fun analyze(
        tasks: List<TaskEntity>,
        sessions: List<WorkSessionEntity>,
        intervals: List<TimeIntervalEntity>,
        zone: ZoneId,
        nowMs: Long = System.currentTimeMillis(),
        policy: WorkdayPolicy = WorkdayPolicy(),
        activeNormalizedTasks: Set<String> = emptySet(),
        minSessionDurationMs: Long = MIN_TRACKED_DURATION_MS
    ): PersonalPatternReport {
        val nowZdt = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = workdayForInstant(nowMs, zone, policy)
        val currentBlock = DayBlock.forHour(nowZdt.hour)
        val isWeekendNow = nowZdt.dayOfWeek.value >= 6

        val resolved = resolveValidSessions(
            tasks = tasks,
            sessions = sessions,
            intervals = intervals,
            activeTrackers = emptyList(),
            liveDurationsBySession = emptyMap(),
            zone = zone,
            policy = policy,
            minSessionDurationMs = minSessionDurationMs
        ).sortedBy { it.firstStartMs }

        if (resolved.isEmpty()) {
            return PersonalPatternReport(
                totalSessionsAnalyzed = 0,
                totalTrackedHours = 0.0,
                currentBlock = currentBlock,
                peakHourStart = null,
                peakHourLabel = "Not enough data yet",
                medianFocusMinutes = 0,
                lateNightPercent = 0,
                recommendations = emptyList(),
                transitions = emptyList(),
                taskProfiles = emptyList(),
                insights = listOf(
                    PatternInsightCard(
                        title = "Start tracking to train your local model",
                        detail = "Log a few sessions across different times of day so TTApp can learn your peak hours, transitions, and focus rhythm.",
                        tag = "Getting Started"
                    )
                ),
                lastCompletedTaskTitle = null
            )
        }

        val canonicalTitles = tasks
            .groupBy { normalizeTaskName(it.title) }
            .mapValues { (_, group) ->
                findCanonicalTaskByName(group.first().title, group, sessions)?.title ?: group.first().title
            }
        val intervalsBySession = intervals.groupBy { it.sessionId }

        val msByHour = LongArray(24)
        var lateNightSessions = 0
        for (s in resolved) {
            val startZdt = Instant.ofEpochMilli(s.firstStartMs).atZone(zone)
            val h = startZdt.hour
            msByHour[h] += s.durationMs
            if (h >= 22 || h < 5) lateNightSessions++
        }
        var bestWindowStart = 9
        var bestWindowMs = -1L
        for (h in 0 until 24) {
            val windowMs = msByHour[h] + msByHour[(h + 1) % 24]
            if (windowMs > bestWindowMs) {
                bestWindowMs = windowMs
                bestWindowStart = h
            }
        }
        val peakHourLabel = String.format(
            Locale.US,
            "%02d:00 – %02d:00",
            bestWindowStart,
            (bestWindowStart + 2) % 24
        )

        val blockTaskCounts = mutableMapOf<DayBlock, MutableMap<String, Int>>()
        val weekendTaskCounts = mutableMapOf<Boolean, MutableMap<String, Int>>()
        val byTask = resolved.groupBy { it.normalizedTaskName.ifBlank { "task-${it.task.id}" } }

        for (s in resolved) {
            val norm = s.normalizedTaskName.ifBlank { "task-${s.task.id}" }
            val startZdt = Instant.ofEpochMilli(s.firstStartMs).atZone(zone)
            val blk = DayBlock.forHour(startZdt.hour)
            val wknd = startZdt.dayOfWeek.value >= 6
            val bMap = blockTaskCounts.getOrPut(blk) { mutableMapOf() }
            bMap[norm] = (bMap[norm] ?: 0) + 1
            val wMap = weekendTaskCounts.getOrPut(wknd) { mutableMapOf() }
            wMap[norm] = (wMap[norm] ?: 0) + 1
        }

        val taskProfiles = byTask.map { (norm, list) ->
            val durationsMin = list.map { (it.durationMs / 60_000L).toInt().coerceAtLeast(1) }.sorted()
            val medianMin = durationsMin[durationsMin.size / 2]
            val bestBlock = list
                .groupingBy { DayBlock.forHour(Instant.ofEpochMilli(it.firstStartMs).atZone(zone).hour) }
                .eachCount()
                .maxByOrNull { it.value }?.key ?: currentBlock
            val lastDay = list.maxOf { it.workDay }
            val daysSince = ChronoUnit.DAYS.between(lastDay, today).coerceAtLeast(0L)
            val avgIntervals = list.map { (intervalsBySession[it.session.id]?.size ?: 1).toDouble() }.average()
            TaskFocusProfile(
                normalizedName = norm,
                title = canonicalTitles[norm] ?: list.first().task.title,
                sessionCount = list.size,
                totalMs = list.sumOf { it.durationMs },
                medianSessionMinutes = medianMin,
                bestBlock = bestBlock,
                daysSinceLastTracked = daysSince,
                avgPauseIntervalsPerSession = avgIntervals
            )
        }.sortedByDescending { it.totalMs }

        val transitionCounts = mutableMapOf<String, MutableMap<String, Int>>()
        for (i in 0 until resolved.lastIndex) {
            val curr = resolved[i]
            val next = resolved[i + 1]
            val gapMs = next.firstStartMs - curr.lastEndMs
            val sameDay = curr.workDay == next.workDay
            if (sameDay && gapMs in 0L..(4 * 3_600_000L)) {
                val fromNorm = curr.normalizedTaskName
                val toNorm = next.normalizedTaskName
                if (fromNorm.isNotBlank() && toNorm.isNotBlank() && fromNorm != toNorm) {
                    val m = transitionCounts.getOrPut(fromNorm) { mutableMapOf() }
                    m[toNorm] = (m[toNorm] ?: 0) + 1
                }
            }
        }

        val topTransitions = transitionCounts.flatMap { (fromNorm, toMap) ->
            val totalFrom = toMap.values.sum().coerceAtLeast(1)
            toMap.entries.map { (toNorm, count) ->
                TaskTransitionPattern(
                    fromTitle = canonicalTitles[fromNorm] ?: fromNorm,
                    toTitle = canonicalTitles[toNorm] ?: toNorm,
                    count = count,
                    probabilityPercent = ((count.toDouble() / totalFrom) * 100.0).roundToInt()
                )
            }
        }.sortedWith(
            compareByDescending<TaskTransitionPattern> { it.count }
                .thenByDescending { it.probabilityPercent }
        ).take(5)

        val lastSession = resolved.lastOrNull()
        val lastNorm = lastSession?.normalizedTaskName
        val lastWasRecent = lastSession != null && (nowMs - lastSession.lastEndMs) <= 6 * 3_600_000L
        val currentBlockMap = blockTaskCounts[currentBlock].orEmpty()
        val currentBlockTotal = currentBlockMap.values.sum().coerceAtLeast(1)
        val weekendMap = weekendTaskCounts[isWeekendNow].orEmpty()
        val weekendTotal = weekendMap.values.sum().coerceAtLeast(1)
        val fromLastMap = if (lastWasRecent && lastNorm != null) transitionCounts[lastNorm].orEmpty() else emptyMap()
        val fromLastTotal = fromLastMap.values.sum().coerceAtLeast(1)
        val todayTrackedNorms = resolved.filter { it.workDay == today }.map { it.normalizedTaskName }.toSet()

        val scored = taskProfiles
            .filter { it.normalizedName !in activeNormalizedTasks }
            .map { profile ->
                val norm = profile.normalizedName
                val blockProb = (currentBlockMap[norm] ?: 0).toDouble() / currentBlockTotal
                val wkndProb = (weekendMap[norm] ?: 0).toDouble() / weekendTotal
                val transProb = if (fromLastMap.isNotEmpty()) (fromLastMap[norm] ?: 0).toDouble() / fromLastTotal else 0.0
                val neglectBoost = when {
                    profile.sessionCount >= 3 && profile.daysSinceLastTracked >= 3 -> 0.28
                    profile.sessionCount >= 2 && norm !in todayTrackedNorms -> 0.14
                    else -> 0.0
                }
                val freqBase = (profile.sessionCount.toDouble() / resolved.size.coerceAtLeast(1)) * 0.25

                val rawScore = (blockProb * 0.42) + (transProb * 0.30) + (wkndProb * 0.12) + neglectBoost + freqBase
                val reasons = mutableListOf<String>()
                if ((currentBlockMap[norm] ?: 0) >= 2) {
                    reasons.add("Frequent in ${currentBlock.label.substringBefore(" (").lowercase(Locale.US)}")
                }
                if ((fromLastMap[norm] ?: 0) >= 1 && lastNorm != null) {
                    val lastTitle = canonicalTitles[lastNorm] ?: lastNorm
                    reasons.add("Often follows \"$lastTitle\"")
                }
                if (profile.sessionCount >= 3 && profile.daysSinceLastTracked >= 3) {
                    reasons.add("Untouched for ${profile.daysSinceLastTracked}d")
                }
                if (reasons.isEmpty()) {
                    reasons.add("Typical block ~${profile.medianSessionMinutes}m")
                }

                Triple(profile, rawScore, reasons.take(2).joinToString(" · "))
            }
            .sortedByDescending { it.second }

        val maxScore = scored.firstOrNull()?.second?.coerceAtLeast(0.01) ?: 1.0
        val recommendations = scored.take(3).map { (profile, score, reason) ->
            val conf = ((score / maxScore) * 85.0 + 10.0).roundToInt().coerceIn(35, 96)
            NextTaskRecommendation(
                normalizedName = profile.normalizedName,
                title = profile.title,
                confidencePercent = conf,
                suggestedBlockMinutes = profile.medianSessionMinutes.coerceIn(15, 90),
                reason = reason
            )
        }

        val allMinutes = resolved.map { (it.durationMs / 60_000L).toInt().coerceAtLeast(1) }.sorted()
        val medianFocusMin = allMinutes[allMinutes.size / 2]
        val lateNightPct = ((lateNightSessions.toDouble() / resolved.size) * 100.0).roundToInt()

        val insights = mutableListOf<PatternInsightCard>()
        insights.add(
            PatternInsightCard(
                title = "Peak focus window: $peakHourLabel",
                detail = "You log your highest concentration of work in this 2-hour window. Protect it for your hardest job.",
                tag = "Peak Hours"
            )
        )
        insights.add(
            PatternInsightCard(
                title = "Natural focus block: ~${medianFocusMin} min",
                detail = "Your median session lasts $medianFocusMin minutes. Aim for ${medianFocusMin.coerceIn(25, 60)}-min uninterrupted sprints before taking a short break.",
                tag = "Focus Rhythm"
            )
        )
        if (lateNightPct >= 20) {
            insights.add(
                PatternInsightCard(
                    title = "$lateNightPct% of sessions start after 22:00",
                    detail = "You do significant late-night work. Your ${policy.formatCutoff()} workday cutoff keeps midnight spillover clean.",
                    tag = "Night Owl"
                )
            )
        }
        val neglected = taskProfiles.firstOrNull { it.sessionCount >= 3 && it.daysSinceLastTracked >= 3 }
        if (neglected != null) {
            insights.add(
                PatternInsightCard(
                    title = "\"${neglected.title}\" paused for ${neglected.daysSinceLastTracked} days",
                    detail = "Usually one of your core routines (${neglected.sessionCount} sessions, ~${neglected.medianSessionMinutes}m each). Consider a quick session today.",
                    tag = "Routine Check"
                )
            )
        }
        val fragmented = taskProfiles.firstOrNull { it.sessionCount >= 3 && it.avgPauseIntervalsPerSession >= 2.2 }
        if (fragmented != null) {
            insights.add(
                PatternInsightCard(
                    title = "Frequent pauses during \"${fragmented.title}\"",
                    detail = String.format(
                        Locale.US,
                        "Averaging %.1f intervals per session. Try silencing distractions for a single %d-min block.",
                        fragmented.avgPauseIntervalsPerSession,
                        fragmented.medianSessionMinutes.coerceIn(20, 45)
                    ),
                    tag = "Deep Focus"
                )
            )
        }

        return PersonalPatternReport(
            totalSessionsAnalyzed = resolved.size,
            totalTrackedHours = resolved.sumOf { it.durationMs } / 3_600_000.0,
            currentBlock = currentBlock,
            peakHourStart = bestWindowStart,
            peakHourLabel = peakHourLabel,
            medianFocusMinutes = medianFocusMin,
            lateNightPercent = lateNightPct,
            recommendations = recommendations,
            transitions = topTransitions,
            taskProfiles = taskProfiles.take(6),
            insights = insights,
            lastCompletedTaskTitle = lastSession?.let { canonicalTitles[it.normalizedTaskName] ?: it.task.title }
        )
    }

    /** Compact, grounded context prompt fed into the on-device LLM so small models stay strictly factual. */
    fun buildLlmContext(
        report: PersonalPatternReport,
        recentDescriptions: List<String>,
        zone: ZoneId = ZoneId.systemDefault(),
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val nowZdt = Instant.ofEpochMilli(nowMs).atZone(zone)
        val timeStr = String.format(Locale.US, "%02d:%02d", nowZdt.hour, nowZdt.minute)
        val dayType = if (nowZdt.dayOfWeek.value >= 6) "Weekend" else "Weekday"

        val sb = StringBuilder()
        sb.appendLine("NOW: $timeStr ($dayType), current time block = ${report.currentBlock.label}")
        sb.appendLine("OVERALL: ${report.totalSessionsAnalyzed} sessions, ${String.format(Locale.US, "%.1f", report.totalTrackedHours)}h total | Peak focus window: ${report.peakHourLabel} | Median focus block: ${report.medianFocusMinutes}m | Late-night (22-05): ${report.lateNightPercent}%")

        if (report.recommendations.isNotEmpty()) {
            sb.appendLine("BEST NEXT TASK RIGHT NOW (for ${report.currentBlock.label}):")
            report.recommendations.take(2).forEachIndexed { idx, rec ->
                sb.appendLine("  ${idx + 1}. ${rec.title} — ${rec.suggestedBlockMinutes}m sprint (${rec.reason})")
            }
        }

        if (report.taskProfiles.isNotEmpty()) {
            sb.appendLine("TASK TIME-OF-DAY PROFILES (never contradict a task's usual time block):")
            report.taskProfiles.take(5).forEach { p ->
                val hrs = String.format(Locale.US, "%.1f", p.totalMs / 3_600_000.0)
                val pauses = String.format(Locale.US, "%.1f", p.avgPauseIntervalsPerSession)
                sb.appendLine("  * ${p.title}: ${hrs}h, ${p.sessionCount}x, median ${p.medianSessionMinutes}m, usual time: ${p.bestBlock.label}, last: ${p.daysSinceLastTracked}d ago, avg intervals/session: $pauses")
            }
        }

        val neglected = report.taskProfiles.filter { it.sessionCount >= 3 && it.daysSinceLastTracked >= 3 }
        if (neglected.isNotEmpty()) {
            sb.appendLine("NEGLECTED ROUTINES:")
            neglected.take(2).forEach { n ->
                sb.appendLine("  * ${n.title}: untouched for ${n.daysSinceLastTracked}d (usually done in ${n.bestBlock.label}, ~${n.medianSessionMinutes}m)")
            }
        }

        val fragmented = report.taskProfiles
            .filter { it.sessionCount >= 2 }
            .sortedByDescending { it.avgPauseIntervalsPerSession }
            .take(2)
        if (fragmented.isNotEmpty()) {
            sb.appendLine("PAUSE / INTERRUPTION RATES:")
            fragmented.forEach { f ->
                sb.appendLine("  * ${f.title}: ${String.format(Locale.US, "%.1f", f.avgPauseIntervalsPerSession)} intervals/session (median ${f.medianSessionMinutes}m)")
            }
        }

        if (report.transitions.isNotEmpty()) {
            sb.appendLine("COMMON WORKFLOW TRANSITIONS:")
            report.transitions.take(3).forEach { t ->
                sb.appendLine("  * ${t.fromTitle} -> ${t.toTitle} (${t.probabilityPercent}%)")
            }
        }

        if (recentDescriptions.isNotEmpty()) {
            sb.appendLine("RECENT SESSION NOTES (task: note): ${recentDescriptions.take(5).joinToString(" | ")}")
        }
        return sb.toString()
    }
}
