package com.ttapp.domain

import com.ttapp.data.TaskEntity
import com.ttapp.data.TimeIntervalEntity
import com.ttapp.data.WorkSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TrackerAnalyticsTest {
    private val zone = ZoneId.of("UTC")

    private fun makeSessionAndInterval(
        sessionId: Long,
        taskId: Long,
        date: LocalDate,
        hour: Int,
        minute: Int = 0,
        durationMs: Long,
        notes: String = "",
        workDayOverride: String? = null,
        isManual: Boolean = false,
        hasTimeRange: Boolean = true
    ): Pair<WorkSessionEntity, TimeIntervalEntity> {
        val start = date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        val end = start + durationMs
        val session = WorkSessionEntity(
            id = sessionId,
            taskId = taskId,
            startedAt = start,
            endedAt = end,
            notes = notes,
            workDayOverride = workDayOverride,
            isManual = isManual,
            hasTimeRange = hasTimeRange
        )
        val interval = TimeIntervalEntity(
            id = sessionId * 10,
            taskId = taskId,
            sessionId = sessionId,
            startedAt = start,
            endedAt = end,
            durationMs = durationMs,
            notes = notes
        )
        return session to interval
    }

    @Test
    fun normalizeTaskNameHandlesCaseSpacingPunctuationAndUnicode() {
        assertEquals("reading papers", normalizeTaskName("  Reading   Papers! "))
        assertEquals("reading papers", normalizeTaskName("reading-papers"))
        assertEquals("reading papers", normalizeTaskName("READING_PAPERS"))
        assertEquals("مطالعه مقاله", normalizeTaskName("  مطالعه   مقاله! "))
    }

    @Test
    fun workdayPolicyKeepsLateNightAndPostMidnightBeforeCutoffOnPreviousDayWithoutSlicing() {
        val policy = WorkdayPolicy(cutoffHour = 1, cutoffMinute = 0)
        val dec17 = LocalDate.of(2026, 12, 17)
        val dec18 = LocalDate.of(2026, 12, 18)

        // Started 23:12 on Dec 17, ended 00:02 on Dec 18 -> stays intact on Dec 17!
        val (s1, i1) = makeSessionAndInterval(1, 1, dec17, 23, 12, 50 * 60_000L, notes = "Late work")
        assertEquals(dec17, resolveSessionWorkDay(s1, listOf(i1), zone, policy))

        // Started 00:36 on Dec 18 (before 01:00 cutoff) -> belongs to Dec 17!
        val (s2, i2) = makeSessionAndInterval(2, 1, dec18, 0, 36, 36 * 60_000L, notes = "After midnight")
        assertEquals(dec17, resolveSessionWorkDay(s2, listOf(i2), zone, policy))

        // Started 02:00 on Dec 18 (after 01:00 cutoff) -> belongs to Dec 18 by default
        val (s3, i3) = makeSessionAndInterval(3, 1, dec18, 2, 0, 30 * 60_000L)
        assertEquals(dec18, resolveSessionWorkDay(s3, listOf(i3), zone, policy))

        // Manual override moves 02:00 session to Dec 17
        val (s4, i4) = makeSessionAndInterval(4, 1, dec18, 2, 0, 30 * 60_000L, workDayOverride = "2026-12-17")
        assertEquals(dec17, resolveSessionWorkDay(s4, listOf(i4), zone, policy))
    }

    @Test
    fun insightsNormalizesDuplicateTaskNamesAcrossTaskCardsAndPeriodBreakdowns() {
        val today = LocalDate.of(2026, 12, 18)
        val yesterday = LocalDate.of(2026, 12, 17)
        val tasks = listOf(
            TaskEntity(id = 1, title = "Uni", createdAt = 1, updatedAt = 1),
            TaskEntity(id = 2, title = "  uni! ", createdAt = 2, updatedAt = 2),
            TaskEntity(id = 3, title = "UNI", createdAt = 3, updatedAt = 3)
        )
        val pairs = listOf(
            makeSessionAndInterval(1, 1, today, 9, 0, 3_600_000L, notes = "Lecture"),
            makeSessionAndInterval(2, 2, today, 14, 0, 1_800_000L, notes = "Homework"),
            makeSessionAndInterval(3, 3, yesterday, 10, 0, 5_400_000L, notes = "Reading")
        )
        val report = buildInsightsReport(
            tasks = tasks,
            sessions = pairs.map { it.first },
            intervals = pairs.map { it.second },
            zone = zone,
            today = today
        )

        assertEquals(1, report.taskInsights.size)
        val uni = report.taskInsights.single()
        assertEquals("uni", uni.normalizedName)
        assertEquals(3, uni.sessionCount)
        assertEquals(2, uni.activeDays)
        assertEquals(5_400_000L, uni.dailyMs)
        assertEquals(10_800_000L, uni.totalMs)
        // Daily breakdown for today also shows 1 unified entry
        assertEquals(1, report.dailySummaries.first().tasks.size)
        assertEquals(5_400_000L, report.dailySummaries.first().tasks.single().durationMs)
    }

    @Test
    fun homeDayGroupsSortChronologicallyDescendingAndUnifySameDayTasks() {
        val day = LocalDate.of(2026, 12, 18)
        val tasks = listOf(
            TaskEntity(id = 1, title = "workout", createdAt = 1, updatedAt = 100),
            TaskEntity(id = 2, title = "belief", createdAt = 2, updatedAt = 50),
            TaskEntity(id = 3, title = "Belief", createdAt = 3, updatedAt = 200),
            TaskEntity(id = 4, title = "Uni", createdAt = 4, updatedAt = 10)
        )
        val pairs = listOf(
            makeSessionAndInterval(1, 1, day, 9, 0, 1_800_000L),   // 09:00-09:30
            makeSessionAndInterval(2, 2, day, 12, 0, 1_800_000L),  // 12:00-12:30
            makeSessionAndInterval(3, 3, day, 19, 0, 1_800_000L),  // 19:00-19:30 (latest!)
            makeSessionAndInterval(4, 4, day, 15, 0, 3_600_000L)   // 15:00-16:00
        )
        val resolved = resolveValidSessions(
            tasks = tasks,
            sessions = pairs.map { it.first },
            intervals = pairs.map { it.second },
            activeTrackers = emptyList(),
            liveDurationsBySession = emptyMap(),
            zone = zone
        )
        val groups = buildHomeDayGroups(resolved, tasks, pairs.map { it.first })
        assertEquals(1, groups.size)
        val orderedTitles = groups.single().taskGroups.map { it.normalizedName }
        // Descending order: belief (19:30), uni (16:00), workout (09:30)
        assertEquals(listOf("belief", "uni", "workout"), orderedTitles)
        // belief unified 2 sessions, newest (19:00) on top
        val beliefSessions = groups.single().taskGroups.first().sessions
        assertEquals(listOf(3L, 2L), beliefSessions.map { it.session.id })
    }

    @Test
    fun groupedCsvExportsDateRangeFilteredSubUnitsWithDescriptionsAndSubtotals() {
        val dec15 = LocalDate.of(2026, 12, 15)
        val dec18 = LocalDate.of(2026, 12, 18)
        val nov20 = LocalDate.of(2026, 11, 20)
        val tasks = listOf(
            TaskEntity(id = 1, title = "Uni", createdAt = 1, updatedAt = 1),
            TaskEntity(id = 2, title = "Safeland", createdAt = 2, updatedAt = 2)
        )
        val pairs = listOf(
            makeSessionAndInterval(1, 1, dec15, 10, 0, 3_600_000L, notes = "Read chapter 3"),
            makeSessionAndInterval(2, 1, dec18, 12, 0, 5_400_000L, notes = "Write report", isManual = true, hasTimeRange = false),
            makeSessionAndInterval(3, 2, dec18, 15, 0, 7_200_000L, notes = "Deploy API"),
            makeSessionAndInterval(4, 1, nov20, 9, 0, 3_600_000L, notes = "Outside range")
        )
        val resolved = resolveValidSessions(
            tasks = tasks,
            sessions = pairs.map { it.first },
            intervals = pairs.map { it.second },
            activeTrackers = emptyList(),
            liveDurationsBySession = emptyMap(),
            zone = zone
        )

        val uniOnlyCsv = buildGroupedCsv(
            resolvedSessions = resolved,
            allTasks = tasks,
            allSessions = pairs.map { it.first },
            options = CsvExportOptions(
                startDate = LocalDate.of(2026, 12, 1),
                endDate = LocalDate.of(2026, 12, 31),
                selectedNormalizedTasks = setOf("uni"),
                dateCalendar = CsvDateCalendar.Both
            ),
            zone = zone
        )

        assertTrue(uniOnlyCsv.startsWith("\uFEFFTask / Job,Workday (Gregorian),Workday (Shamsi),"))
        assertTrue(uniOnlyCsv.contains("1405-09-24")) // 2026-12-15 in Shamsi
        assertTrue(uniOnlyCsv.contains("1405-09-27")) // 2026-12-18 in Shamsi
        assertTrue(uniOnlyCsv.contains("Read chapter 3"))
        assertTrue(uniOnlyCsv.contains("Write report"))
        assertTrue(uniOnlyCsv.contains("Manual (Duration)"))
        assertTrue(uniOnlyCsv.contains("Uni — SUBTOTAL (2 sessions)"))
        assertTrue(uniOnlyCsv.contains("2.50"))
        assertTrue(!uniOnlyCsv.contains("Deploy API"))
        assertTrue(!uniOnlyCsv.contains("Outside range"))
    }
}
