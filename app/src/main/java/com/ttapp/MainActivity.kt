package com.ttapp

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMerge
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.ttapp.data.*
import com.ttapp.domain.*
import com.ttapp.integration.TrackerNotification
import com.ttapp.integration.TrackerWidget
import com.ttapp.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = (application as TTApplication).repository
        setContent { TTTheme { TTApp(repository) } }
        lifecycleScope.launch { TrackerNotification.sync(this@MainActivity) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TTApp(repo: TrackerRepository) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val accessibility = LocalAccessibilityManager.current
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) scope.launch { TrackerNotification.sync(context) }
    }
    suspend fun syncSystem() {
        TrackerWidget.refresh(context)
        TrackerNotification.sync(context)
    }

    val tasks by repo.tasks.collectAsStateWithLifecycle(initialValue = emptyList())
    val savedIntervals by remember(repo) { repo.dao.intervalsFlow() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val labels by repo.dao.labels().collectAsStateWithLifecycle(initialValue = emptyList())
    val projects by repo.dao.projects().collectAsStateWithLifecycle(initialValue = emptyList())
    val assignments by repo.dao.taskLabels().collectAsStateWithLifecycle(initialValue = emptyList())
    val tracking by repo.tracking.collectAsStateWithLifecycle(initialValue = null)

    var tab by remember { mutableIntStateOf(0) }
    var newMode by remember { mutableStateOf(false) }
    var insights by remember { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var shownTime by remember { mutableStateOf<String?>(null) }
    var revealCount by remember { mutableIntStateOf(0) }
    var historyId by remember { mutableStateOf<Long?>(null) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sessionStartMs by remember { mutableStateOf<Long?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var pendingMergeTask by remember { mutableStateOf<TaskEntity?>(null) }
    var selectedHomeItems by remember { mutableStateOf(setOf<Pair<LocalDate?, Long>>()) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    var dismissedMergeKeys by remember { mutableStateOf(setOf<String>()) }

    val zone = remember { ZoneId.systemDefault() }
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
    val effectiveIntervals = remember(savedIntervals, liveInterval) {
        if (liveInterval == null) savedIntervals else savedIntervals + liveInterval
    }

    val taskId = if (newMode) null else selectedId ?: tracking?.taskId
    val selected = tasks.firstOrNull { it.task.id == taskId }?.task
    val current = tracking?.taskId == taskId && taskId != null
    val isNameLocked = selected != null

    LaunchedEffect(repo) {
        repo.pruneShortEntries()
        syncSystem()
    }
    LaunchedEffect(tracking?.sessionId) {
        sessionStartMs = tracking?.sessionId?.let { repo.dao.session(it)?.startedAt }
    }
    LaunchedEffect(selected?.id) {
        if (selected != null) {
            title = selected.title
            description = selected.description
        }
    }
    LaunchedEffect(statusMessage) {
        if (statusMessage != null) {
            delay(3500L)
            statusMessage = null
        }
    }

    suspend fun startOrToggleTask(targetTaskId: Long) {
        selectedId = targetTaskId
        newMode = false
        if (tracking?.running == true && tracking?.taskId == targetTaskId) {
            repo.pause()
        } else {
            repo.start(targetTaskId)
        }
        syncSystem()
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        shownTime = null
    }

    val mergeCandidate = pendingMergeTask
    if (mergeCandidate != null) {
        AlertDialog(
            onDismissRequest = { pendingMergeTask = null },
            title = { Text("Merge with today's task?") },
            text = {
                Text(
                    "\"${title.trim()}\" matches \"${mergeCandidate.title}\" already tracked today. " +
                        "Merge into \"${mergeCandidate.title}\" or start as a separate task?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = mergeCandidate
                    pendingMergeTask = null
                    if (busy) return@TextButton
                    busy = true
                    scope.launch {
                        try {
                            if (target.description.isBlank() && description.isNotBlank()) {
                                repo.updateTaskDescription(target.id, description)
                            }
                            startOrToggleTask(target.id)
                            statusMessage = "Merged into \"${target.title}\""
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Merge & Start") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingMergeTask = null
                    if (busy) return@TextButton
                    busy = true
                    scope.launch {
                        try {
                            val id = repo.create(title, description)
                            startOrToggleTask(id)
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Start separate") }
            }
        )
    }

    if (confirmDeleteSelected) {
        val count = selectedHomeItems.size
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text("Remove selected?") },
            text = {
                Text(
                    "Remove $count selected ${if (count == 1) "item" else "items"} from Home?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val toDelete = selectedHomeItems.toList()
                    val activeTaskBeforeDelete = taskId
                    confirmDeleteSelected = false
                    selectedHomeItems = emptySet()
                    scope.launch {
                        repo.deleteHomeItems(toDelete, zone)
                        if (activeTaskBeforeDelete != null && repo.dao.task(activeTaskBeforeDelete) == null) {
                            selectedId = null
                            title = ""
                            description = ""
                            shownTime = null
                        }
                        syncSystem()
                    }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelected = false }) { Text("Cancel") }
            }
        )
    }

    Scaffold(containerColor = Carbon, bottomBar = {
        NavigationBar(containerColor = Graphite) {
            NavigationBarItem(
                selected = tab == 0,
                onClick = { tab = 0; historyId = null; insights = false; selectedHomeItems = emptySet() },
                icon = { Icon(Icons.Rounded.Timer, "Stopwatch") },
                label = { Text("Stopwatch") }
            )
            NavigationBarItem(
                selected = tab == 1,
                onClick = { tab = 1; historyId = null; insights = false; selectedHomeItems = emptySet() },
                icon = { Icon(Icons.Rounded.Home, "Home") },
                label = { Text("Home") }
            )
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
            if (insights) {
                InsightsScreen(repo, onBack = { insights = false })
            } else if (historyId != null) {
                HistoryScreen(repo, historyId!!, onBack = { historyId = null })
            } else if (tab == 0) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    Text("STOPWATCH", style = MaterialTheme.typography.labelLarge, color = Cyan)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        if (tracking?.running == true && current) "Tracking quietly"
                        else if (current) "Paused"
                        else if (newMode) "New task"
                        else "Ready whenever you are",
                        style = MaterialTheme.typography.titleMedium,
                        color = Muted
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = title,
                        onValueChange = { if (!isNameLocked) title = it },
                        readOnly = isNameLocked,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = {
                            Text(if (isNameLocked) "Task name (locked)" else "What are you working on?")
                        },
                        trailingIcon = if (isNameLocked) {
                            { Icon(Icons.Rounded.Lock, "Task name locked", tint = Muted) }
                        } else null,
                        supportingText = if (isNameLocked) {
                            { Text("Name is locked. Tap \"New task\" to start a different task.", color = Muted) }
                        } else null
                    )
                    if (!isNameLocked) {
                        val suggestions = remember(tasks, savedIntervals, title, repo.minSessionDurationMs) {
                            buildTaskSuggestions(
                                tasks = tasks.map { it.task },
                                intervals = savedIntervals,
                                query = title,
                                minSessionDurationMs = repo.minSessionDurationMs
                            ).take(5)
                        }
                        val exactSingleMatch = suggestions.size == 1 &&
                            suggestions.first().title.equals(title.trim(), ignoreCase = true)
                        if (suggestions.isNotEmpty() && !exactSingleMatch) {
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Graphite,
                                border = BorderStroke(1.dp, Cyan.copy(alpha = .35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    Text(
                                        "Most used suggestions",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Cyan
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    suggestions.forEachIndexed { index, suggestion ->
                                        if (index > 0) {
                                            HorizontalDivider(color = Cyan.copy(alpha = .15f))
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { title = suggestion.title }
                                                .padding(vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                suggestion.title,
                                                modifier = Modifier.weight(1f),
                                                color = SoftWhite,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                "${suggestion.usageCount}x",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Muted
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 3,
                        label = { Text("Description (optional)") }
                    )
                    if (current && tracking?.running == true) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Started " + DateFormat.getTimeInstance(DateFormat.SHORT)
                                .format(Date(sessionStartMs ?: tracking!!.startWallMs)),
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted
                        )
                    }
                    if (statusMessage != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(statusMessage!!, style = MaterialTheme.typography.bodySmall, color = Cyan)
                    }
                    Spacer(Modifier.height(24.dp))
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (shownTime != null) {
                            Text(
                                shownTime!!,
                                style = MaterialTheme.typography.displayLarge,
                                fontWeight = FontWeight.Light,
                                color = Cyan
                            )
                        } else {
                            Icon(
                                Icons.Rounded.HourglassEmpty,
                                null,
                                tint = Muted,
                                modifier = Modifier.size(46.dp)
                            )
                            Spacer(Modifier.height(10.dp))
                            Text("Your time is being saved, not watched.", color = Muted)
                        }
                        Spacer(Modifier.height(16.dp))
                        OutlinedButton(
                            onClick = {
                                revealCount++
                                val sequence = revealCount
                                scope.launch {
                                    shownTime = TimeMath.format(repo.checkTime().sessionMs)
                                    delay(
                                        accessibility?.calculateRecommendedTimeoutMillis(
                                            originalTimeoutMillis = 3000, containsText = true
                                        ) ?: 3000L
                                    )
                                    if (revealCount == sequence) shownTime = null
                                }
                            },
                            enabled = tracking?.taskId != null && current,
                            border = BorderStroke(1.dp, Cyan)
                        ) {
                            Icon(Icons.Rounded.Visibility, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Check Time")
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        if (busy) return@Button
                        busy = true
                        scope.launch {
                            try {
                                if (taskId != null && selected != null) {
                                    repo.updateTaskDescription(taskId, description)
                                    startOrToggleTask(taskId)
                                } else {
                                    val today = repo.currentDate(zone)
                                    val sameDayMatch = findSameDayMatchForNewTask(
                                        newTitle = title,
                                        tasks = tasks.map { it.task },
                                        intervals = effectiveIntervals,
                                        today = today,
                                        zone = zone,
                                        activeTaskId = if (tracking?.running == true) tracking?.taskId else null,
                                        activeSessionId = tracking?.sessionId,
                                        minSessionDurationMs = repo.minSessionDurationMs
                                    )
                                    if (sameDayMatch != null) {
                                        pendingMergeTask = sameDayMatch
                                    } else {
                                        val normalized = normalizeTaskName(title)
                                        val existingPrior = tasks.map { it.task }
                                            .firstOrNull { normalizeTaskName(it.title) == normalized }
                                        val id = if (existingPrior != null) {
                                            if (existingPrior.description.isBlank() && description.isNotBlank()) {
                                                repo.updateTaskDescription(existingPrior.id, description)
                                            }
                                            existingPrior.id
                                        } else {
                                            repo.create(title, description)
                                        }
                                        startOrToggleTask(id)
                                    }
                                }
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = title.isNotBlank() && !busy,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Icon(
                        if (current && tracking?.running == true) Icons.Rounded.Pause
                        else Icons.Rounded.PlayArrow,
                        null
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (current && tracking?.running == true) "Pause"
                        else if (current) "Resume"
                        else "Start"
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val kept = repo.stop()
                            syncSystem()
                            selectedId = null
                            newMode = false
                            title = ""
                            description = ""
                            shownTime = null
                            if (!kept) {
                                statusMessage = "Session under 1 min was removed."
                            }
                        }
                    },
                    enabled = current,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Icon(Icons.Rounded.Stop, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Stop session")
                }
                TextButton(
                    onClick = {
                        selectedId = null
                        newMode = true
                        title = ""
                        description = ""
                        shownTime = null
                        statusMessage = null
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Icon(Icons.Rounded.Add, null, tint = Cyan, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New task", color = Cyan)
                }
            } else {
                val inSelectionMode = selectedHomeItems.isNotEmpty()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (inSelectionMode) {
                        IconButton(onClick = { selectedHomeItems = emptySet() }) {
                            Icon(Icons.Rounded.Close, "Cancel selection")
                        }
                        Text(
                            "${selectedHomeItems.size} selected",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { confirmDeleteSelected = true }) {
                            Icon(
                                Icons.Rounded.Delete,
                                "Delete selected",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    } else {
                        Text(
                            "Your activities",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { insights = true }) {
                            Icon(Icons.Rounded.BarChart, "Insights", tint = Cyan)
                        }
                        IconButton(onClick = {
                            selectedId = null
                            newMode = true
                            title = ""
                            description = ""
                            shownTime = null
                            tab = 0
                        }) { Icon(Icons.Rounded.Add, "New task", tint = Cyan) }
                    }
                }
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    label = { Text("Search title and description") }
                )
                Spacer(Modifier.height(16.dp))

                val sessionsByTask = remember(effectiveIntervals, liveInterval, zone, repo.minSessionDurationMs) {
                    val valid = filterValidSessionIntervals(
                        intervals = effectiveIntervals,
                        activeSessionId = liveInterval?.sessionId,
                        minSessionDurationMs = repo.minSessionDurationMs
                    )
                    valid.groupBy { it.taskId }.mapValues { (_, rows) ->
                        rows.groupBy { it.sessionId }.flatMap { (sessionId, sessionRows) ->
                            val isRunningSession = liveInterval?.sessionId == sessionId
                            dailyWork(sessionRows, zone)
                                .filter { (_, work) ->
                                    isRunningSession || work.duration >= repo.minSessionDurationMs
                                }
                                .map { (date, work) -> date to (sessionId to work) }
                        }.groupBy({ it.first }, { it.second })
                    }
                }
                val mergeCandidatesByDay = remember(
                    tasks, effectiveIntervals, zone, liveInterval?.sessionId, repo.minSessionDurationMs
                ) {
                    findSameDayMergeCandidates(
                        tasks = tasks.map { it.task },
                        intervals = effectiveIntervals,
                        zone = zone,
                        activeSessionId = liveInterval?.sessionId,
                        minSessionDurationMs = repo.minSessionDurationMs
                    )
                }
                val matching = tasks.filter { item ->
                    val tagIds = assignments.filter { it.taskId == item.task.id }.map { it.labelId }.toSet()
                    item.task.title.contains(query, ignoreCase = true) ||
                        item.task.description.contains(query, ignoreCase = true) ||
                        projects.any { it.id == item.task.projectId && it.name.contains(query, ignoreCase = true) } ||
                        labels.any { it.id in tagIds && it.name.contains(query, ignoreCase = true) }
                }
                val dates = matching.flatMap { sessionsByTask[it.task.id].orEmpty().keys }.distinct().sortedDescending()
                val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)

                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    dates.forEach { day ->
                        val rows = matching.filter { item ->
                            day in sessionsByTask[item.task.id].orEmpty()
                        }
                        if (rows.isNotEmpty()) {
                            item(key = "header-$day") {
                                Text(day.format(dateFormat), style = MaterialTheme.typography.titleMedium)
                            }
                            val dayMergeCandidates = mergeCandidatesByDay[day].orEmpty()
                                .filter { "${it.day}-${it.normalizedName}" !in dismissedMergeKeys }
                            items(dayMergeCandidates, key = { "merge-${it.day}-${it.normalizedName}" }) { candidate ->
                                val dismissKey = "${candidate.day}-${candidate.normalizedName}"
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = Raised,
                                    border = BorderStroke(1.dp, Cyan.copy(alpha = .55f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.AutoMirrored.Rounded.CallMerge,
                                                "Merge suggestion",
                                                tint = Cyan,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                "Matching tasks on this day: " +
                                                    candidate.allTasks.joinToString(" & ") { "\"${it.title}\"" },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = SoftWhite,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End
                                        ) {
                                            TextButton(onClick = {
                                                dismissedMergeKeys = dismissedMergeKeys + dismissKey
                                            }) { Text("Dismiss", color = Muted) }
                                            Spacer(Modifier.width(6.dp))
                                            Button(onClick = {
                                                scope.launch {
                                                    val duplicateIds = candidate.duplicateTasks.map { it.id }
                                                    repo.mergeTasks(candidate.primaryTask.id, duplicateIds)
                                                    if (selectedId in duplicateIds) {
                                                        selectedId = candidate.primaryTask.id
                                                    }
                                                    selectedHomeItems = selectedHomeItems.filterNot {
                                                        it.second in duplicateIds
                                                    }.toSet()
                                                    syncSystem()
                                                }
                                            }) { Text("Merge") }
                                        }
                                    }
                                }
                            }
                            items(rows, key = { "$day-${it.task.id}" }) { item ->
                                val sessions = sessionsByTask[item.task.id]?.get(day).orEmpty()
                                val selectionKey: Pair<LocalDate?, Long> = day to item.task.id
                                val isSelected = selectionKey in selectedHomeItems
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = if (isSelected) Cyan.copy(alpha = 0.16f) else Graphite,
                                    border = BorderStroke(
                                        width = if (isSelected) 2.dp else 1.dp,
                                        color = if (isSelected) Cyan else Cyan.copy(alpha = .75f)
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .combinedClickable(
                                            onClick = {
                                                if (inSelectionMode) {
                                                    selectedHomeItems = if (isSelected) {
                                                        selectedHomeItems - selectionKey
                                                    } else {
                                                        selectedHomeItems + selectionKey
                                                    }
                                                } else {
                                                    selectedId = item.task.id
                                                    newMode = false
                                                    tab = 0
                                                }
                                            },
                                            onLongClick = {
                                                selectedHomeItems = if (isSelected) {
                                                    selectedHomeItems - selectionKey
                                                } else {
                                                    selectedHomeItems + selectionKey
                                                }
                                            }
                                        )
                                ) {
                                    Column(Modifier.padding(16.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (inSelectionMode) {
                                                Icon(
                                                    imageVector = if (isSelected) Icons.Rounded.CheckCircle
                                                    else Icons.Rounded.RadioButtonUnchecked,
                                                    contentDescription = if (isSelected) "Selected" else "Not selected",
                                                    tint = if (isSelected) Cyan else Muted,
                                                    modifier = Modifier.padding(end = 10.dp)
                                                )
                                            }
                                            Text(
                                                item.task.title,
                                                modifier = Modifier.weight(1f),
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            if (!inSelectionMode) {
                                                IconButton(onClick = { historyId = item.task.id }) {
                                                    Icon(Icons.Rounded.History, "Session history", tint = Muted)
                                                }
                                            }
                                        }
                                        if (item.task.description.isNotBlank()) {
                                            Text(item.task.description, color = Muted)
                                        }
                                        val format = DateFormat.getTimeInstance(DateFormat.SHORT)
                                        val sortedSessions = sessions.sortedBy { it.second.firstStart }
                                        sortedSessions.forEach { (sessionId, work) ->
                                            HorizontalDivider(color = Cyan.copy(alpha = .2f))
                                            val running = liveInterval?.sessionId == sessionId && day == repo.currentDate(zone)
                                            val end = if (running) "running" else format.format(Date(work.lastEnd))
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    format.format(Date(work.firstStart)) + " to " + end,
                                                    modifier = Modifier.weight(1f),
                                                    color = Muted
                                                )
                                                Text(TimeMath.format(work.duration), color = Cyan)
                                            }
                                        }
                                        if (sortedSessions.size > 1) {
                                            HorizontalDivider(color = Cyan.copy(alpha = .45f))
                                            Row(
                                                Modifier.fillMaxWidth().padding(top = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "Total (${sortedSessions.size} times)",
                                                    modifier = Modifier.weight(1f),
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = SoftWhite
                                                )
                                                Text(
                                                    TimeMath.format(sortedSessions.sumOf { it.second.duration }),
                                                    fontWeight = FontWeight.Bold,
                                                    color = Cyan
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
