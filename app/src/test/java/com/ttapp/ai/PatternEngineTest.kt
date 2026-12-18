package com.ttapp.ai

import com.ttapp.data.TaskEntity
import com.ttapp.data.TimeIntervalEntity
import com.ttapp.data.WorkSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class PatternEngineTest {
    private val zone = ZoneId.of("UTC")

    private fun sessionPair(
        id: Long,
        taskId: Long,
        day: LocalDate,
        hour: Int,
        durationMin: Int,
        notes: String = ""
    ): Pair<WorkSessionEntity, TimeIntervalEntity> {
        val start = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        val dur = durationMin * 60_000L
        val end = start + dur
        return WorkSessionEntity(
            id = id,
            taskId = taskId,
            startedAt = start,
            endedAt = end,
            notes = notes
        ) to TimeIntervalEntity(
            id = id * 10,
            taskId = taskId,
            sessionId = id,
            startedAt = start,
            endedAt = end,
            durationMs = dur,
            notes = notes
        )
    }

    @Test
    fun learnsPeakWindowTransitionsAndNextTaskRecommendations() {
        val tasks = listOf(
            TaskEntity(id = 1, title = "workout", createdAt = 1, updatedAt = 1),
            TaskEntity(id = 2, title = "Uni", createdAt = 2, updatedAt = 2),
            TaskEntity(id = 3, title = "belief", createdAt = 3, updatedAt = 3)
        )
        val d1 = LocalDate.of(2026, 12, 15)
        val d2 = LocalDate.of(2026, 12, 16)
        val d3 = LocalDate.of(2026, 12, 17)
        val d4 = LocalDate.of(2026, 12, 18)

        val pairs = listOf(
            // Consistent morning routine: workout (09:00) -> Uni (10:00, 90m)
            sessionPair(1, 1, d1, 9, 45, "Gym"),
            sessionPair(2, 2, d1, 10, 90, "Papers"),
            sessionPair(3, 1, d2, 9, 45, "Gym"),
            sessionPair(4, 2, d2, 10, 90, "Lecture"),
            sessionPair(5, 1, d3, 9, 45, "Gym"),
            sessionPair(6, 2, d3, 10, 90, "Slides"),
            // Late night belief
            sessionPair(7, 3, d3, 23, 30, "Reflection"),
            // Today (d4): just finished workout at 09:45
            sessionPair(8, 1, d4, 9, 45, "Morning gym")
        )

        val nowMs = d4.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val report = PatternEngine.analyze(
            tasks = tasks,
            sessions = pairs.map { it.first },
            intervals = pairs.map { it.second },
            zone = zone,
            nowMs = nowMs
        )

        assertEquals(8, report.totalSessionsAnalyzed)
        assertEquals(DayBlock.MORNING, report.currentBlock)
        assertEquals("09:00 – 11:00", report.peakHourLabel)
        // Top recommendation right after workout at 10:00 must be Uni
        assertTrue(report.recommendations.isNotEmpty())
        assertEquals("Uni", report.recommendations.first().title)
        assertTrue(report.recommendations.first().confidencePercent >= 70)
        // Markov transition workout -> Uni learned with 100% probability
        val topTrans = report.transitions.first()
        assertEquals("workout", topTrans.fromTitle)
        assertEquals("Uni", topTrans.toTitle)
        assertEquals(100, topTrans.probabilityPercent)

        val llmContext = PatternEngine.buildLlmContext(
            report = report,
            recentDescriptions = listOf("workout: Morning gym", "Uni: Slides"),
            zone = zone,
            nowMs = nowMs
        )
        assertTrue(llmContext.contains("Peak focus window: 09:00 – 11:00"))
        assertTrue(llmContext.contains("BEST NEXT TASK RIGHT NOW"))
        assertTrue(llmContext.contains("1. Uni"))
        assertTrue(llmContext.contains("workout -> Uni"))

        val cleaned = LocalLlmEngine.normalizeBriefMarkdown(
            "1) ** Next Best Focus: ** Start Uni\n* ** Focus Tip: ** Protect 09:00–11:00"
        )
        assertEquals(
            "- **Next Best Focus:** Start Uni\n- **Focus Tip:** Protect 09:00–11:00",
            cleaned
        )
    }
}
