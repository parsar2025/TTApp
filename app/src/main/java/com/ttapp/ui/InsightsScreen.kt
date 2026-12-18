package com.ttapp.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ttapp.data.*
import com.ttapp.domain.*
import com.ttapp.integration.TrackerNotification
import com.ttapp.integration.TrackerWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

typealias DailyWork = com.ttapp.domain.DailyWork

fun perDay(intervals: List<TimeIntervalEntity>, zone: ZoneId): Map<LocalDate, Long> =
    splitDailyWork(intervals, zone).mapValues { it.value.duration }

fun dailyWork(intervals: List<TimeIntervalEntity>, zone: ZoneId): Map<LocalDate, DailyWork> =
    splitDailyWork(intervals, zone)

fun csvValue(value: String): String = csvSafeCell(value)

suspend fun exportGroupedCsv(
    context: Context,
    repo: TrackerRepository,
    uri: Uri,
    options: CsvExportOptions,
    zone: ZoneId = ZoneId.systemDefault()
) {
    val tasks = repo.dao.allTasks()
    val sessions = repo.dao.allSessions()
    val intervals = repo.dao.allIntervals()
    val activeTrackers = repo.dao.allActiveTrackers()
    val policy = repo.getWorkdayPolicy()
    val liveDurations = activeTrackers.filter { it.running }.associate { it.sessionId to repo.elapsed(it) }
    val resolved = resolveValidSessions(
        tasks = tasks,
        sessions = sessions,
        intervals = intervals,
        activeTrackers = activeTrackers,
        liveDurationsBySession = liveDurations,
        zone = zone,
        policy = policy,
        minSessionDurationMs = repo.minSessionDurationMs
    )
    val csvContent = buildGroupedCsv(
        resolvedSessions = resolved,
        allTasks = tasks,
        allSessions = sessions,
        options = options,
        zone = zone
    )
    context.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
        writer.write(csvContent)
    } ?: error("Could not open CSV destination")
}

private enum class InsightPeriod(val label: String) {
    Daily("Daily"),
    Monthly("Monthly"),
    Yearly("Yearly")
}

@Composable
fun InsightsScreen(repo: TrackerRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = TTColors.palette
    var pendingRestore by remember { mutableStateOf<Uri?>(null) }
    var showCsvDialog by remember { mutableStateOf(false) }
    var pendingCsvOptions by remember { mutableStateOf<CsvExportOptions?>(null) }
    var feedback by remember { mutableStateOf("") }
    var selectedPeriod by remember { mutableStateOf(InsightPeriod.Daily) }

    val intervals by repo.intervals.collectAsState(initial = emptyList())
    val sessions by repo.sessions.collectAsState(initial = emptyList())
    val activeTrackers by repo.activeTrackers.collectAsState(initial = emptyList())
    val tasks by repo.dao.tasks().collectAsState(initial = emptyList())
    val projects by repo.dao.projects().collectAsState(initial = emptyList())
    val policy by repo.workdayPolicy.collectAsState(initial = WorkdayPolicy())
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(repo, activeTrackers, intervals, zone, policy) {
        repo.currentWorkday(zone, policy)
    }

    val liveDurations = remember(activeTrackers) {
        activeTrackers.filter { it.running }.associate { it.sessionId to repo.elapsed(it) }
    }

    val resolvedSessions = remember(
        tasks, sessions, intervals, activeTrackers, liveDurations, zone, policy, repo.minSessionDurationMs
    ) {
        resolveValidSessions(
            tasks = tasks,
            sessions = sessions,
            intervals = intervals,
            activeTrackers = activeTrackers,
            liveDurationsBySession = liveDurations,
            zone = zone,
            policy = policy,
            minSessionDurationMs = repo.minSessionDurationMs
        )
    }

    val report = remember(
        tasks, sessions, intervals, zone, today, policy, activeTrackers, liveDurations, repo.minSessionDurationMs
    ) {
        buildInsightsReport(
            tasks = tasks,
            sessions = sessions,
            intervals = intervals,
            zone = zone,
            today = today,
            policy = policy,
            activeTrackers = activeTrackers,
            liveDurationsBySession = liveDurations,
            minSessionDurationMs = repo.minSessionDurationMs
        )
    }

    val availableTasksForCsv = remember(report) {
        report.taskInsights.map { it.normalizedName to it.title }
    }

    val backup = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) scope.launch {
            try {
                BackupIO.write(context, repo, uri)
                feedback = "Backup saved"
            } catch (e: Exception) {
                feedback = "Backup failed: " + e.message
            }
        }
    }
    val restore = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) pendingRestore = uri }

    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        val opts = pendingCsvOptions
        pendingCsvOptions = null
        if (uri != null && opts != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        exportGroupedCsv(context, repo, uri, opts, zone)
                    }
                    feedback = "CSV saved (${opts.dateCalendar.label})"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    feedback = "CSV export failed: " + e.message
                }
            }
        }
    }

    if (showCsvDialog) {
        CsvExportDialog(
            resolvedSessions = resolvedSessions,
            availableTasks = availableTasksForCsv,
            today = today,
            onDismiss = { showCsvDialog = false },
            onConfirmExport = { opts ->
                showCsvDialog = false
                pendingCsvOptions = opts
                val rangeTag = if (opts.dateCalendar == CsvDateCalendar.Shamsi) {
                    "${JalaliDate.fromGregorian(opts.startDate).formatIso()}_to_${JalaliDate.fromGregorian(opts.endDate).formatIso()}"
                } else {
                    "${opts.startDate}_to_${opts.endDate}"
                }
                val suffix = if (opts.selectedNormalizedTasks.size == 1) {
                    val label = availableTasksForCsv
                        .firstOrNull { it.first == opts.selectedNormalizedTasks.first() }
                        ?.second
                        ?.replace(Regex("[^A-Za-z0-9_-]+"), "_")
                        ?.take(20)
                        ?: "job"
                    "$label-$rangeTag"
                } else {
                    rangeTag
                }
                csvLauncher.launch("TTApp-$suffix.csv")
            }
        )
    }

    if (pendingRestore != null) AlertDialog(
        onDismissRequest = { pendingRestore = null },
        containerColor = p.surface,
        title = { Text("Replace local data?") },
        text = { Text("Restoring this backup permanently replaces existing tasks and history. Export a backup first if needed.") },
        confirmButton = {
            TextButton(onClick = {
                val uri = pendingRestore ?: return@TextButton
                pendingRestore = null
                scope.launch {
                    try {
                        BackupIO.restore(context, repo, uri)
                        repo.pruneShortEntries()
                        TrackerWidget.refresh(context)
                        TrackerNotification.sync(context)
                        feedback = "Backup restored"
                    } catch (e: Exception) {
                        feedback = "Restore failed: " + e.message
                    }
                }
            }) { Text("Replace data", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { pendingRestore = null }) { Text("Cancel", color = p.muted) } }
    )

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Home", tint = p.accent)
            }
            Text(
                "Insights",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = p.softWhite,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                onClick = { showCsvDialog = true },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = p.accentSurface,
                    contentColor = p.accent
                )
            ) {
                Icon(Icons.Rounded.FileDownload, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("CSV", style = MaterialTheme.typography.labelMedium)
            }
        }
        Spacer(Modifier.height(8.dp))

        val activeSummaries = when (selectedPeriod) {
            InsightPeriod.Daily -> report.dailySummaries.take(30)
            InsightPeriod.Monthly -> report.monthlySummaries.take(12)
            InsightPeriod.Yearly -> report.yearlySummaries
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = p.surface,
                    border = BorderStroke(1.dp, p.accent.copy(alpha = .45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(18.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SummaryStat("Today", formatHours(report.todayMs), highlight = true, Modifier.weight(1f))
                        SummaryStat("This month", formatHours(report.monthMs), highlight = false, Modifier.weight(1f))
                        SummaryStat("This year", formatHours(report.yearMs), highlight = false, Modifier.weight(1f))
                    }
                }
            }

            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Hours by job (normalized)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = p.softWhite
                )
            }

            if (report.taskInsights.isEmpty()) {
                item {
                    Text(
                        "No tracked jobs (1 min or longer) yet.",
                        color = p.muted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                items(report.taskInsights, key = { "task-${it.normalizedName}" }) { insight ->
                    TaskInsightCard(insight)
                }
            }

            item {
                Spacer(Modifier.height(6.dp))
                Text("Breakdown by period", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = p.softWhite)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    InsightPeriod.entries.forEach { period ->
                        FilterChip(
                            selected = selectedPeriod == period,
                            onClick = { selectedPeriod = period },
                            label = { Text(period.label) }
                        )
                    }
                }
            }

            if (activeSummaries.isEmpty()) {
                item {
                    Text("No entries in this view yet.", color = p.muted, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                items(activeSummaries, key = { "${selectedPeriod.name}-${it.key}" }) { summary ->
                    PeriodSummaryCard(summary)
                }
            }

            if (projects.isNotEmpty()) {
                val taskTotalsById = resolvedSessions.groupBy { it.task.id }
                    .mapValues { (_, list) -> list.sumOf { it.durationMs } }
                item {
                    Spacer(Modifier.height(6.dp))
                    Text("Projects", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = p.softWhite)
                }
                items(projects, key = { "project-${it.id}" }) { project ->
                    val ids = tasks.filter { it.projectId == project.id }.map { it.id }.toSet()
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(project.name, modifier = Modifier.weight(1f), color = p.softWhite)
                        Text(
                            formatHours(ids.sumOf { taskTotalsById[it] ?: 0L }),
                            color = p.accent,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            item {
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = p.subtleBorder)
                Text("Export & backup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = p.softWhite)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { showCsvDialog = true },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.FileDownload, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export CSV report")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { backup.launch("TTApp-backup-${today}.json") },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, p.subtleBorder)
                    ) {
                        Text("Backup JSON", color = p.softWhite)
                    }
                    OutlinedButton(
                        onClick = { restore.launch(arrayOf("application/json", "*/*")) },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, p.subtleBorder)
                    ) {
                        Text("Restore JSON", color = p.softWhite)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Workday cutoff: ${policy.formatCutoff()} · Supports Gregorian & Shamsi CSV.",
                    style = MaterialTheme.typography.bodySmall,
                    color = p.muted
                )
                if (feedback.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(feedback, color = p.accent)
                }
            }
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: String, highlight: Boolean, modifier: Modifier = Modifier) {
    val p = TTColors.palette
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = p.muted)
        Spacer(Modifier.height(4.dp))
        Text(
            value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = if (highlight) p.accent else p.softWhite
        )
    }
}

@Composable
private fun TaskInsightCard(insight: TaskHoursInsight) {
    val p = TTColors.palette
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = p.surface,
        border = BorderStroke(1.dp, p.subtleBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    insight.title,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    color = p.softWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    formatHours(insight.totalMs),
                    color = p.accent,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MetricCell("Daily", formatHours(insight.dailyMs), Modifier.weight(1f))
                MetricCell("Monthly", formatHours(insight.monthlyMs), Modifier.weight(1f))
                MetricCell("Yearly", formatHours(insight.yearlyMs), Modifier.weight(1f))
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = p.subtleBorder)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MetricCell("Avg / day (${insight.activeDays}d)", formatHours(insight.avgPerDayMs), Modifier.weight(1f))
                MetricCell("Avg / session (${insight.sessionCount}x)", formatHours(insight.avgPerSessionMs), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MetricCell(label: String, value: String, modifier: Modifier = Modifier) {
    val p = TTColors.palette
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = p.muted)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.softWhite)
    }
}

@Composable
private fun PeriodSummaryCard(summary: PeriodSummary) {
    val p = TTColors.palette
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = p.surface,
        border = BorderStroke(1.dp, p.subtleBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(summary.label, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = p.softWhite)
                Text(formatHours(summary.totalMs), color = p.accent, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            summary.tasks.forEach { entry ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(
                        entry.title,
                        modifier = Modifier.weight(1f),
                        color = p.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(formatHours(entry.durationMs), color = p.softWhite)
                }
            }
        }
    }
}
