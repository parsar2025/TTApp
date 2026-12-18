package com.ttapp.domain

import com.ttapp.data.ActiveTrackerEntity
import com.ttapp.data.TaskEntity
import com.ttapp.data.TimeIntervalEntity
import com.ttapp.data.WorkSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TrackerAnalyticsEdgeCaseTest {
    private val zone = ZoneId.of("UTC")

    @Test
    fun csvSanitizesFormulaInjectionAndEscapesCommasQuotesAndNewlines() {
        val tasks = listOf(TaskEntity(id = 1, title = "=CMD(\"calc\")", createdAt = 1, updatedAt = 1))
        val day = LocalDate.of(2026, 12, 18)
        val start = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val end = start + 3_600_000L
        val sessions = listOf(
            WorkSessionEntity(
                id = 10,
                taskId = 1,
                startedAt = start,
                endedAt = end,
                notes = "+SUM(A1:A2), \"quoted\"\nline2"
            )
        )
        val intervals = listOf(
            TimeIntervalEntity(id = 100, taskId = 1, sessionId = 10, startedAt = start, endedAt = end, durationMs = 3_600_000L)
        )
        val resolved = resolveValidSessions(tasks, sessions, intervals, emptyList(), emptyMap(), zone)

        val csv = buildGroupedCsv(
            resolvedSessions = resolved,
            allTasks = tasks,
            allSessions = sessions,
            options = CsvExportOptions(day, day, dateCalendar = CsvDateCalendar.Gregorian),
            zone = zone
        )

        // Leading '=' and '+' must be neutralized with leading apostrophe so Excel won't execute formulas
        assertTrue(csv.contains("\"'=CMD("))
        assertTrue(csv.contains("\"'+SUM(A1:A2)"))
    }

    @Test
    fun csvSupportsGregorianShamsiAndBothCalendarModesAndEmptyRange() {
        val tasks = listOf(TaskEntity(id = 1, title = "Uni", createdAt = 1, updatedAt = 1))
        val day = LocalDate.of(2026, 12, 18)
        val start = day.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val end = start + 1_800_000L
        val sessions = listOf(WorkSessionEntity(id = 1, taskId = 1, startedAt = start, endedAt = end, notes = "Study"))
        val intervals = listOf(TimeIntervalEntity(id = 1, taskId = 1, sessionId = 1, startedAt = start, endedAt = end, durationMs = 1_800_000L))
        val resolved = resolveValidSessions(tasks, sessions, intervals, emptyList(), emptyMap(), zone)

        val shamsiOnly = buildGroupedCsv(
            resolved, tasks, sessions,
            CsvExportOptions(day, day, dateCalendar = CsvDateCalendar.Shamsi), zone
        )
        assertTrue(shamsiOnly.startsWith("\uFEFFTask / Job,Workday (Shamsi),Start,End,"))
        assertTrue(shamsiOnly.contains("1405-09-27"))
        assertFalse(shamsiOnly.contains("2026-12-18"))

        val gregOnly = buildGroupedCsv(
            resolved, tasks, sessions,
            CsvExportOptions(day, day, dateCalendar = CsvDateCalendar.Gregorian), zone
        )
        assertTrue(gregOnly.startsWith("\uFEFFTask / Job,Workday,Start,End,"))
        assertTrue(gregOnly.contains("2026-12-18"))
        assertFalse(gregOnly.contains("1405-09-27"))

        val emptyRange = buildGroupedCsv(
            resolved, tasks, sessions,
            CsvExportOptions(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 2), dateCalendar = CsvDateCalendar.Both), zone
        )
        assertTrue(emptyRange.contains("GRAND TOTAL (0 sessions)"))
    }

    @Test
    fun workdayCutoffBoundaryAtExactCutoffMinuteAndManualOverride() {
        val policy = WorkdayPolicy(cutoffHour = 1, cutoffMinute = 30)
        val beforeCutoff = LocalDate.of(2026, 12, 18).atTime(1, 29, 59).atZone(zone).toInstant().toEpochMilli()
        val atCutoff = LocalDate.of(2026, 12, 18).atTime(1, 30, 0).atZone(zone).toInstant().toEpochMilli()

        assertEquals(LocalDate.of(2026, 12, 17), workdayForInstant(beforeCutoff, zone, policy))
        assertEquals(LocalDate.of(2026, 12, 18), workdayForInstant(atCutoff, zone, policy))

        val midnightPolicy = WorkdayPolicy(cutoffHour = 0, cutoffMinute = 0)
        val justAfterMidnight = LocalDate.of(2026, 12, 18).atTime(0, 0, 1).atZone(zone).toInstant().toEpochMilli()
        assertEquals(LocalDate.of(2026, 12, 18), workdayForInstant(justAfterMidnight, zone, midnightPolicy))
    }

    @Test
    fun resolveValidSessionsFiltersShortCompletedButKeepsActiveZeroSecondTrackers() {
        val day = LocalDate.of(2026, 12, 18)
        val tStart = day.atTime(11, 0).atZone(zone).toInstant().toEpochMilli()
        val tasks = listOf(
            TaskEntity(id = 1, title = "Short", createdAt = 1, updatedAt = 1),
            TaskEntity(id = 2, title = "ActiveNow", createdAt = 2, updatedAt = 2)
        )
        val sessions = listOf(
            WorkSessionEntity(id = 10, taskId = 1, startedAt = tStart, endedAt = tStart + 20_000L),
            WorkSessionEntity(id = 20, taskId = 2, startedAt = tStart, endedAt = null)
        )
        val intervals = listOf(
            TimeIntervalEntity(id = 100, taskId = 1, sessionId = 10, startedAt = tStart, endedAt = tStart + 20_000L, durationMs = 20_000L)
        )
        val active = listOf(
            ActiveTrackerEntity(id = 1, taskId = 2, sessionId = 20, running = true, startWallMs = tStart, startElapsedMs = 100, startBootId = 1)
        )

        val resolved = resolveValidSessions(
            tasks = tasks,
            sessions = sessions,
            intervals = intervals,
            activeTrackers = active,
            liveDurationsBySession = mapOf(20L to 5_000L),
            zone = zone,
            minSessionDurationMs = 60_000L
        )

        assertEquals(1, resolved.size)
        assertEquals("ActiveNow", resolved.single().task.title)
        assertTrue(resolved.single().isRunning)
        assertEquals(5_000L, resolved.single().durationMs)
    }

    @Test
    fun duplicateTaskGroupsPickCanonicalTaskWithMostSessionsAndNormalizeUnicode() {
        val tasks = listOf(
            TaskEntity(id = 1, title = "  uni ", createdAt = 10, updatedAt = 100),
            TaskEntity(id = 2, title = "Uni", createdAt = 20, updatedAt = 90),
            TaskEntity(id = 3, title = "Work", createdAt = 30, updatedAt = 80)
        )
        val sessions = listOf(
            WorkSessionEntity(id = 1, taskId = 2, startedAt = 1000, endedAt = 2000),
            WorkSessionEntity(id = 2, taskId = 2, startedAt = 3000, endedAt = 4000),
            WorkSessionEntity(id = 3, taskId = 1, startedAt = 5000, endedAt = 6000)
        )

        val groups = findDuplicateTaskGroups(tasks, sessions)
        assertEquals(1, groups.size)
        assertEquals(2L, groups.single().primaryTask.id)
        assertEquals(listOf(1L), groups.single().duplicateTasks.map { it.id })
    }
}
