package com.ttapp.ai

import com.ttapp.data.TaskEntity
import com.ttapp.data.TimeIntervalEntity
import com.ttapp.data.WorkSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class PatternEngineEdgeCaseTest {
    private val zone = ZoneId.of("UTC")

    private fun makeSession(
        id: Long,
        taskId: Long,
        day: LocalDate,
        hour: Int,
        durationMin: Int,
        intervalSplits: Int = 1,
        notes: String = ""
    ): Pair<WorkSessionEntity, List<TimeIntervalEntity>> {
        val start = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        val totalMs = durationMin * 60_000L
        val end = start + totalMs
        val session = WorkSessionEntity(
            id = id,
            taskId = taskId,
            startedAt = start,
            endedAt = end,
            notes = notes
        )
        val perSplit = (totalMs / intervalSplits.coerceAtLeast(1)).coerceAtLeast(1000L)
        val intervals = (0 until intervalSplits).map { idx ->
            val iStart = start + idx * perSplit
            TimeIntervalEntity(
                id = id * 100 + idx,
                taskId = taskId,
                sessionId = id,
                startedAt = iStart,
                endedAt = iStart + perSplit,
                durationMs = perSplit,
                notes = notes
            )
        }
        return session to intervals
    }

    @Test
    fun emptyDatabaseProducesSafeGettingStartedReport() {
        val nowMs = LocalDate.of(2026, 12, 18).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val report = PatternEngine.analyze(
            tasks = emptyList(),
            sessions = emptyList(),
            intervals = emptyList(),
            zone = zone,
            nowMs = nowMs
        )

        assertEquals(0, report.totalSessionsAnalyzed)
        assertEquals(0.0, report.totalTrackedHours, 0.001)
        assertNull(report.peakHourStart)
        assertTrue(report.recommendations.isEmpty())
        assertTrue(report.transitions.isEmpty())
        assertEquals(1, report.insights.size)
        assertEquals("Getting Started", report.insights.first().tag)
    }

    @Test
    fun activeTasksAreExcludedFromNextRecommendations() {
        val tasks = listOf(
            TaskEntity(id = 1, title = "Uni", createdAt = 1, updatedAt = 1),
            TaskEntity(id = 2, title = "Guitar", createdAt = 2, updatedAt = 2)
        )
        val day = LocalDate.of(2026, 12, 18)
        val p1 = makeSession(1, 1, day, 10, 60)
        val p2 = makeSession(2, 2, day, 20, 40)
        val nowMs = day.atTime(10, 30).atZone(zone).toInstant().toEpochMilli()

        val report = PatternEngine.analyze(
            tasks = tasks,
            sessions = listOf(p1.first, p2.first),
            intervals = p1.second + p2.second,
            zone = zone,
            nowMs = nowMs,
            activeNormalizedTasks = setOf("uni")
        )

        assertFalse(report.recommendations.any { it.normalizedName == "uni" })
        assertEquals(listOf("Guitar"), report.recommendations.map { it.title })
    }

    @Test
    fun detectsNeglectedRoutinesFragmentedFocusAndLateNightDrift() {
        val tasks = listOf(
            TaskEntity(id = 1, title = "Guitar", createdAt = 1, updatedAt = 1),
            TaskEntity(id = 2, title = "Coding", createdAt = 2, updatedAt = 2)
        )
        val items = listOf(
            // Guitar: 3 sessions 5-7 days ago at night (22:00) -> neglected + late night
            makeSession(1, 1, LocalDate.of(2026, 12, 11), 22, 35, intervalSplits = 1),
            makeSession(2, 1, LocalDate.of(2026, 12, 12), 22, 30, intervalSplits = 1),
            makeSession(3, 1, LocalDate.of(2026, 12, 13), 23, 40, intervalSplits = 1),
            // Coding: 3 fragmented sessions with 3 intervals each
            makeSession(4, 2, LocalDate.of(2026, 12, 16), 14, 60, intervalSplits = 3),
            makeSession(5, 2, LocalDate.of(2026, 12, 17), 14, 60, intervalSplits = 3),
            makeSession(6, 2, LocalDate.of(2026, 12, 18), 14, 60, intervalSplits = 3)
        )
        val nowMs = LocalDate.of(2026, 12, 18).atTime(20, 0).atZone(zone).toInstant().toEpochMilli()

        val report = PatternEngine.analyze(
            tasks = tasks,
            sessions = items.map { it.first },
            intervals = items.flatMap { it.second },
            zone = zone,
            nowMs = nowMs
        )

        assertEquals(50, report.lateNightPercent)
        val tags = report.insights.map { it.tag }.toSet()
        assertTrue("Expected Night Owl insight, got $tags", "Night Owl" in tags)
        assertTrue("Expected Routine Check insight, got $tags", "Routine Check" in tags)
        assertTrue("Expected Deep Focus insight, got $tags", "Deep Focus" in tags)

        val llmCtx = PatternEngine.buildLlmContext(report, listOf("Coding: Refactored AI"), zone, nowMs)
        assertTrue(llmCtx.contains("NEGLECTED ROUTINES:"))
        assertTrue(llmCtx.contains("Guitar: untouched for 5d"))
        assertTrue(llmCtx.contains("PAUSE / INTERRUPTION RATES:"))
        assertTrue(llmCtx.contains("RECENT SESSION NOTES"))
    }

    @Test
    fun transitionModelIgnoresLargeGapsDifferentDaysAndSelfLoops() {
        val tasks = listOf(
            TaskEntity(id = 1, title = "Uni", createdAt = 1, updatedAt = 1),
            TaskEntity(id = 2, title = "Work", createdAt = 2, updatedAt = 2)
        )
        val d1 = LocalDate.of(2026, 12, 17)
        val d2 = LocalDate.of(2026, 12, 18)
        val items = listOf(
            // Self-loop Uni -> Uni (must be ignored)
            makeSession(1, 1, d1, 9, 30),
            makeSession(2, 1, d1, 10, 30),
            // Gap > 4h on same day: 10:30 end to 16:00 start = 5.5h (must be ignored)
            makeSession(3, 2, d1, 16, 30),
            // Cross-day gap: d1 -> d2 (must be ignored)
            makeSession(4, 1, d2, 9, 30)
        )
        val nowMs = d2.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val report = PatternEngine.analyze(
            tasks = tasks,
            sessions = items.map { it.first },
            intervals = items.flatMap { it.second },
            zone = zone,
            nowMs = nowMs
        )

        assertTrue("Expected no valid transitions, got ${report.transitions}", report.transitions.isEmpty())
    }

    @Test
    fun normalizeBriefMarkdownStripsThinkBlocksAndFixesSloppyAsterisks() {
        val messy = """
            <think>
            internal reasoning that must never be shown
            </think>
            1. ** Peak Window: ** 14:00 – 16:00 is your strongest window.
            * ** Block Length:** Aim for ** 45m ** sprints.
            • **Interruptions: ** Reduce pauses on Coding.
        """.trimIndent()

        val cleaned = LocalLlmEngine.normalizeBriefMarkdown(messy)
        assertFalse(cleaned.contains("internal reasoning"))
        assertEquals(
            listOf(
                "- **Peak Window:** 14:00 – 16:00 is your strongest window.",
                "- **Block Length:** Aim for **45m** sprints.",
                "- **Interruptions:** Reduce pauses on Coding."
            ).joinToString("\n"),
            cleaned
        )

        // Unclosed <think> block should also be stripped cleanly
        assertEquals("", LocalLlmEngine.normalizeBriefMarkdown("<think>cut off mid-thought"))
    }
}
