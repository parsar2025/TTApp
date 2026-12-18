package com.ttapp

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ttapp.data.*
import com.ttapp.domain.*
import com.ttapp.ui.*
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val HIST_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val HIST_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

@Composable
fun HistoryScreen(
    repo: TrackerRepository,
    taskId: Long,
    onBack: () -> Unit,
    onMutated: suspend () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val allTasks by repo.dao.tasks().collectAsState(initial = emptyList())
    val allSessions by repo.sessions.collectAsState(initial = emptyList())
    val allIntervals by repo.intervals.collectAsState(initial = emptyList())
    val activeTrackers by repo.activeTrackers.collectAsState(initial = emptyList())
    val policy by repo.workdayPolicy.collectAsState(initial = WorkdayPolicy())

    val currentTask = remember(allTasks, taskId) { allTasks.firstOrNull { it.id == taskId } }
    val targetNorm = remember(currentTask) { currentTask?.let { normalizeTaskName(it.title) } ?: "" }

    val matchingTaskIds = remember(allTasks, targetNorm, taskId) {
        if (targetNorm.isBlank()) setOf(taskId)
        else allTasks.filter { normalizeTaskName(it.title) == targetNorm }.map { it.id }.toSet()
    }

    val liveDurations = remember(activeTrackers) {
        activeTrackers.filter { it.running }.associate { it.sessionId to repo.elapsed(it) }
    }

    val resolvedSessions = remember(
        allTasks, allSessions, allIntervals, activeTrackers, liveDurations, zone, policy, matchingTaskIds
    ) {
        resolveValidSessions(
            tasks = allTasks,
            sessions = allSessions.filter { it.taskId in matchingTaskIds },
            intervals = allIntervals,
            activeTrackers = activeTrackers,
            liveDurationsBySession = liveDurations,
            zone = zone,
            policy = policy,
            minSessionDurationMs = 0L
        ).sortedWith(
            compareByDescending<ResolvedSession> { it.workDay }
                .thenByDescending { it.firstStartMs }
                .thenByDescending { it.session.id }
        )
    }

    var editingSession by remember { mutableStateOf<ResolvedSession?>(null) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember(currentTask?.title) { mutableStateOf(currentTask?.title ?: "") }

    if (showRenameDialog && currentTask != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = Graphite,
            title = { Text("Rename task / job", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Task / Job title") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameText.isNotBlank(),
                    shape = RoundedCornerShape(12.dp),
                    onClick = {
                        val next = renameText.trim()
                        showRenameDialog = false
                        scope.launch {
                            for (tid in matchingTaskIds) {
                                repo.renameTask(tid, next)
                            }
                            onMutated()
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel", color = Muted) }
            }
        )
    }

    editingSession?.let { entry ->
        EditSessionDialog(
            entry = entry,
            policy = policy,
            zone = zone,
            onDismiss = { editingSession = null },
            onRenameTask = { newTitle ->
                scope.launch {
                    for (tid in matchingTaskIds) {
                        repo.renameTask(tid, newTitle)
                    }
                    onMutated()
                }
            },
            onSave = { notes, overrideDay, newStart, newEnd, manualDur, hasRange ->
                editingSession = null
                scope.launch {
                    repo.updateSessionDetails(
                        sessionId = entry.session.id,
                        notes = notes,
                        workDayOverride = overrideDay,
                        newStartMs = newStart,
                        newEndMs = newEnd,
                        manualDurationMs = manualDur,
                        hasTimeRange = hasRange
                    )
                    onMutated()
                }
            },
            onDelete = {
                editingSession = null
                scope.launch {
                    repo.deleteSession(entry.session.id)
                    onMutated()
                }
            }
        )
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Cyan)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    currentTask?.title ?: "Session history",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = SoftWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${resolvedSessions.size} ${if (resolvedSessions.size == 1) "session" else "sessions"} · ${formatHours(resolvedSessions.sumOf { it.durationMs })}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Cyan
                )
            }
            if (currentTask != null) {
                IconButton(onClick = {
                    renameText = currentTask.title
                    showRenameDialog = true
                }) {
                    Icon(Icons.Rounded.Edit, "Rename job", tint = Cyan)
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            items(resolvedSessions, key = { it.session.id }) { entry ->
                val timeLabel = if (entry.session.hasTimeRange) {
                    val startStr = Instant.ofEpochMilli(entry.firstStartMs).atZone(zone).toLocalTime().format(HIST_TIME_FMT)
                    val endStr = if (entry.isRunning) "running"
                    else Instant.ofEpochMilli(entry.lastEndMs).atZone(zone).toLocalTime().format(HIST_TIME_FMT)
                    "$startStr to $endStr"
                } else {
                    "Manual duration"
                }
                val shamsi = JalaliDate.fromGregorian(entry.workDay).formatNumeric()
                val desc = entry.session.notes

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Graphite,
                    border = BorderStroke(1.dp, SubtleBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingSession = entry }
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${entry.workDay.format(HIST_DATE_FMT)} · $shamsi",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = SoftWhite,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                TimeMath.format(entry.durationMs),
                                color = Cyan,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.Rounded.Edit, "Edit session", tint = Muted, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            buildString {
                                append(timeLabel)
                                if (entry.session.isManual && entry.session.hasTimeRange) append(" · Manual")
                                if (entry.session.workDayOverride != null) append(" · Custom day")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted
                        )
                        if (desc.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                desc,
                                style = MaterialTheme.typography.bodyMedium,
                                color = SoftWhite.copy(alpha = 0.9f)
                            )
                        } else {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Tap to add description",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
            }

            item {
                OrganizationPanel(repo, taskId)
            }
        }
    }
}
