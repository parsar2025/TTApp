package com.ttapp.domain

import com.ttapp.data.TaskEntity
import com.ttapp.data.TimeIntervalEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TrackerAnalyticsTest {
    private val zone = ZoneId.of("UTC")

    private fun interval(
        id: Long,
        taskId: Long,
        sessionId: Long,
        date: LocalDate,
        hour: Int,
        durationMs: Long
    ): TimeIntervalEntity {
        val start = date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        return TimeIntervalEntity(
            id = id,
            taskId = taskId,
            sessionId = sessionId,
            startedAt = start,
            endedAt = start + durationMs,
            durationMs = durationMs
        )
    }

    @Test
    fun normalizeTaskNameHandlesCaseSpacingPunctuationAndUnicode() {
        assertEquals("reading papers", normalizeTaskName("  Reading   Papers! "))
        assertEquals("reading papers", normalizeTaskName("reading-papers"))
        assertEquals("reading papers", normalizeTaskName("READING_PAPERS"))
        assertEquals("مطالعه مقاله", normalizeTaskName("  مطالعه   مقاله! "))
    }

    @Test
    fun suggestionsAreOrderedByMostUsedAndExcludeUnderOneMinute() {
        val day = LocalDate.of(2026, 12, 10)
        val tasks = listOf(
            TaskEntity(id = 1, title = "Deep Work", createdAt = 100, updatedAt = 100),
            TaskEntity(id = 2, title = "Emails", createdAt = 200, updatedAt = 200),
            TaskEntity(id = 3, title = "Quick Ping", createdAt = 300, updatedAt = 300),
            TaskEntity(id = 4, title = "deep-work", createdAt = 400, updatedAt = 400)
        )
        val intervals = listOf(
            // Deep Work (id=1): 2 valid sessions; deep-work (id=4): 2 valid sessions -> 4 total combined
            interval(1, 1, 10, day, 9, 3_600_000L),
            interval(2, 1, 11, day, 11, 1_800_000L),
            interval(3, 4, 12, day, 14, 1_800_000L),
            interval(4, 4, 13, day, 16, 1_800_000L),
            // Emails (id=2): 3 valid sessions
            interval(5, 2, 20, day, 8, 600_000L),
            interval(6, 2, 21, day, 12, 600_000L),
            interval(7, 2, 22, day, 17, 600_000L),
            // Quick Ping (id=3): 45 seconds -> excluded
            interval(8, 3, 30, day, 18, 45_000L)
        )

        val all = buildTaskSuggestions(tasks, intervals, query = "")
        assertEquals(2, all.size)
        assertEquals("deep work", all[0].normalizedName)
        assertEquals(4, all[0].usageCount)
        assertEquals("Emails", all[1].title)
        assertEquals(3, all[1].usageCount)

        val filtered = buildTaskSuggestions(tasks, intervals, query = "mail")
        assertEquals(listOf("Emails"), filtered.map { it.title })
    }

    @Test
    fun sameDayMergeCandidatesFlagMatchingNormalizedNamesOnlyOnSameDay() {
        val day1 = LocalDate.of(2026, 12, 10)
        val day2 = LocalDate.of(2026, 12, 11)
        val tasks = listOf(
            TaskEntity(id = 1, title = "Reading Papers", createdAt = 100, updatedAt = 100),
            TaskEntity(id = 2, title = "reading-papers ", createdAt = 200, updatedAt = 200),
            TaskEntity(id = 3, title = "Coding", createdAt = 300, updatedAt = 300),
            TaskEntity(id = 4, title = "coding", createdAt = 400, updatedAt = 400)
        )
        val intervals = listOf(
            // Same day match on day1: tasks 1 and 2
            interval(1, 1, 10, day1, 9, 1_800_000L),
            interval(2, 1, 11, day1, 11, 1_800_000L),
            interval(3, 2, 12, day1, 14, 1_200_000L),
            // Different days: task 3 on day1, task 4 on day2 -> not same-day merge candidate
            interval(4, 3, 13, day1, 16, 1_200_000L),
            interval(5, 4, 14, day2, 10, 1_200_000L)
        )

        val candidates = findSameDayMergeCandidates(tasks, intervals, zone)
        assertEquals(setOf(day1), candidates.keys)
        val day1Candidate = candidates[day1]!!.single()
        assertEquals(1L, day1Candidate.primaryTask.id)
        assertEquals(listOf(2L), day1Candidate.duplicateTasks.map { it.id })

        val matchToday = findSameDayMatchForNewTask("  CODING! ", tasks, intervals, today = day2, zone = zone)
        assertNotNull(matchToday)
        assertEquals(4L, matchToday?.id)

        val noMatchToday = findSameDayMatchForNewTask("Reading Papers", tasks, intervals, today = day2, zone = zone)
        assertNull(noMatchToday)
    }

    @Test
    fun insightsReportCalculatesDailyMonthlyYearlyAndAverageHoursPerTask() {
        val today = LocalDate.of(2026, 12, 11)
        val earlierThisMonth = LocalDate.of(2026, 12, 2)
        val earlierThisYear = LocalDate.of(2026, 5, 15)
        val lastYear = LocalDate.of(2025, 11, 1)

        val tasks = listOf(
            TaskEntity(id = 1, title = "Writing", createdAt = 1, updatedAt = 1),
            TaskEntity(id = 2, title = "Tiny Task", createdAt = 2, updatedAt = 2)
        )
        val intervals = listOf(
            // Today: 2h in 2 sessions (1h each)
            interval(1, 1, 101, today, 9, 3_600_000L),
            interval(2, 1, 102, today, 14, 3_600_000L),
            // Earlier this month: 2h in 1 session
            interval(3, 1, 103, earlierThisMonth, 10, 7_200_000L),
            // Earlier this year: 4h in 1 session
            interval(4, 1, 104, earlierThisYear, 10, 14_400_000L),
            // Last year: 4h in 1 session
            interval(5, 1, 105, lastYear, 10, 14_400_000L),
            // Under 1 min session on Tiny Task -> ignored
            interval(6, 2, 201, today, 16, 30_000L)
        )

        val report = buildInsightsReport(tasks, intervals, zone, today = today)
        assertEquals(1, report.taskInsights.size)
        val writing = report.taskInsights.single()
        assertEquals("Writing", writing.title)
        assertEquals(2 * 3_600_000L, writing.dailyMs)
        assertEquals(4 * 3_600_000L, writing.monthlyMs)
        assertEquals(8 * 3_600_000L, writing.yearlyMs)
        assertEquals(12 * 3_600_000L, writing.totalMs)
        assertEquals(4, writing.activeDays)
        assertEquals(5, writing.sessionCount)
        assertEquals(3 * 3_600_000L, writing.avgPerDayMs)
        assertEquals((12 * 3_600_000L) / 5L, writing.avgPerSessionMs)

        assertEquals("2.00 h", formatHours(writing.dailyMs))
        assertEquals("4.00 h", formatHours(writing.monthlyMs))
        assertEquals("8.00 h", formatHours(writing.yearlyMs))
        assertEquals("3.00 h", formatHours(writing.avgPerDayMs))
        assertEquals("2.40 h", formatHours(writing.avgPerSessionMs))

        assertEquals(4, report.dailySummaries.size)
        assertEquals(3, report.monthlySummaries.size)
        assertEquals(2, report.yearlySummaries.size)
        assertEquals("2026", report.yearlySummaries.first().label)
        assertEquals(8 * 3_600_000L, report.yearlySummaries.first().totalMs)
    }
}
