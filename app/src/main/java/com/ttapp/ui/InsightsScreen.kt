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

/** Split time at midnight in local time, rather than assigning all time to start date. */
typealias DailyWork = com.ttapp.domain.DailyWork

fun perDay(intervals: List<TimeIntervalEntity>, zone: ZoneId): Map<LocalDate, Long> =
    splitDailyWork(intervals, zone).mapValues { it.value.duration }

fun dailyWork(intervals: List<TimeIntervalEntity>, zone: ZoneId): Map<LocalDate, DailyWork> =
    splitDailyWork(intervals, zone)

fun csvValue(value: String): String {
    val safe = if (value.startsWith('=') || value.startsWith('+') ||
        value.startsWith('-') || value.startsWith('@')) "'" + value else value
    return "\"" + safe.replace("\"", "\"\"") + "\""
}

suspend fun exportCsv(context: Context, repo: TrackerRepository, uri: Uri) {
    val tasks = repo.dao.allTasks().associateBy { it.id }
    val sessions = repo.dao.allSessions().associateBy { it.id }
    val rows = repo.dao.allIntervals()
    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { writer ->
        writer.write("task_id,task_title,task_description,session_id,start_ms,end_ms,duration_ms,notes\n")
        for (row in rows) {
            val task = tasks[row.taskId]
            val note = row.notes.ifBlank { sessions[row.sessionId]?.notes ?: "" }
            writer.write(listOf(row.taskId.toString(), csvValue(task?.title ?: ""),
                csvValue(task?.description ?: ""), row.sessionId.toString(),
                row.startedAt.toString(), row.endedAt.toString(),
                row.durationMs.toString(), csvValue(note)).joinToString(",") + "\n")
        }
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
    var pendingRestore by remember { mutableStateOf<Uri?>(null) }
    var feedback by remember { mutableStateOf("") }
    var selectedPeriod by remember { mutableStateOf(InsightPeriod.Daily) }
    val intervals by repo.dao.intervalsFlow().collectAsState(initial = emptyList())
    val tracking by repo.tracking.collectAsState(initial = null)
    val tasks by repo.dao.tasks().collectAsState(initial = emptyList())
    val projects by repo.dao.projects().collectAsState(initial = emptyList())
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(repo, tracking, intervals, zone) { repo.currentDate(zone) }

    // Take one snapshot on screen entry, without a repeating timer.
    val liveInterval = remember(tracking) {
        val state = tracking
        if (state?.running == true && state.taskId != null && state.sessionId != null) {
            val duration = repo.elapsed(state)
            TimeIntervalEntity(
                taskId = state.taskId,
                sessionId = state.sessionId,
                startedAt = state.startWallMs,
                endedAt = state.startWallMs + duration,
                durationMs = duration
            )
        } else null
    }
    val effectiveIntervals = if (liveInterval != null) intervals + liveInterval else intervals
    val report = remember(tasks, effectiveIntervals, zone, today, tracking?.sessionId, repo.minSessionDurationMs) {
        buildInsightsReport(
            tasks = tasks,
            intervals = effectiveIntervals,
            zone = zone,
            today = today,
            activeSessionId = tracking?.sessionId,
            minSessionDurationMs = repo.minSessionDurationMs
        )
    }
    val taskTotals = remember(report) { report.taskInsights.associate { it.taskId to it.totalMs } }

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
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { exportCsv(context, repo, uri) }
                    feedback = "CSV saved"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    feedback = "CSV export failed: " + e.message
                }
            }
        }
    }

    if (pendingRestore != null) AlertDialog(
        onDismissRequest = { pendingRestore = null },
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
            }) { Text("Replace data") }
        },
        dismissButton = { TextButton(onClick = { pendingRestore = null }) { Text("Cancel") } }
    )

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Home", tint = Cyan) }
            Text("Insights", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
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
                    color = Graphite,
                    border = BorderStroke(1.dp, Cyan.copy(alpha = .5f)),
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
                Text("Hours by task", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }

            if (report.taskInsights.isEmpty()) {
                item {
                    Text(
                        "No tracked tasks (1 min or longer) yet.",
                        color = Muted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                items(report.taskInsights, key = { "task-${it.taskId}" }) { insight ->
                    TaskInsightCard(insight)
                }
            }

            item {
                Spacer(Modifier.height(6.dp))
                Text("Breakdown by period", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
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
                    Text("No entries in this view yet.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                items(activeSummaries, key = { "${selectedPeriod.name}-${it.key}" }) { summary ->
                    PeriodSummaryCard(summary)
                }
            }

            if (projects.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(6.dp))
                    Text("Projects", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                items(projects, key = { "project-${it.id}" }) { project ->
                    val ids = tasks.filter { it.projectId == project.id }.map { it.id }.toSet()
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(project.name, modifier = Modifier.weight(1f))
                        Text(formatHours(ids.sumOf { taskTotals[it] ?: 0L }), color = Cyan, fontWeight = FontWeight.Medium)
                    }
                }
            }

            item {
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Cyan.copy(alpha = .2f))
                Text("Export & backup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                Button(onClick = { launcher.launch("TTApp-sessions.csv") }) {
                    Text("Export sessions (CSV)")
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { backup.launch("TTApp-backup.json") }) {
                        Text("Backup")
                    }
                    OutlinedButton(onClick = { restore.launch(arrayOf("application/json", "*/*")) }) {
                        Text("Restore")
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Restore replaces local data. Running sessions resume paused.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted
                )
                if (feedback.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(feedback, color = Cyan)
                }
            }
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: String, highlight: Boolean, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
        Spacer(Modifier.height(4.dp))
        Text(
            value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = if (highlight) Cyan else SoftWhite
        )
    }
}

@Composable
private fun TaskInsightCard(insight: TaskHoursInsight) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Graphite,
        border = BorderStroke(1.dp, Cyan.copy(alpha = .35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    insight.title,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    formatHours(insight.totalMs),
                    color = Cyan,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MetricCell("Daily", formatHours(insight.dailyMs), Modifier.weight(1f))
                MetricCell("Monthly", formatHours(insight.monthlyMs), Modifier.weight(1f))
                MetricCell("Yearly", formatHours(insight.yearlyMs), Modifier.weight(1f))
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Cyan.copy(alpha = .18f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MetricCell("Avg / day (${insight.activeDays}d)", formatHours(insight.avgPerDayMs), Modifier.weight(1f))
                MetricCell("Avg / session (${insight.sessionCount}x)", formatHours(insight.avgPerSessionMs), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MetricCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Muted)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = SoftWhite)
    }
}

@Composable
private fun PeriodSummaryCard(summary: PeriodSummary) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Graphite,
        border = BorderStroke(1.dp, Cyan.copy(alpha = .25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(summary.label, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Text(formatHours(summary.totalMs), color = Cyan, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            summary.tasks.forEach { entry ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(
                        entry.title,
                        modifier = Modifier.weight(1f),
                        color = Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(formatHours(entry.durationMs), color = SoftWhite)
                }
            }
        }
    }
}
