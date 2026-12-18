package com.ttapp

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMerge
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.ttapp.data.*
import com.ttapp.domain.*
import com.ttapp.integration.TrackerNotification
import com.ttapp.integration.TrackerWidget
import com.ttapp.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val HOME_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

private const val UI_PREFS_NAME = "ttapp_ui_prefs"
private const val KEY_THEME_ID = "theme_id"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uiPrefs = getSharedPreferences(UI_PREFS_NAME, MODE_PRIVATE)
        val cachedThemeId = uiPrefs.getString(KEY_THEME_ID, TTThemeId.CYAN.id)
            ?.ifBlank { TTThemeId.CYAN.id } ?: TTThemeId.CYAN.id
        window.decorView.setBackgroundColor(paletteFor(TTThemeId.fromId(cachedThemeId)).background.toArgb())

        val repository = (application as TTApplication).repository
        setContent {
            val themeRaw by repository.appThemeId.collectAsStateWithLifecycle(initialValue = cachedThemeId)
            val currentTheme = TTThemeId.fromId(themeRaw)
            LaunchedEffect(currentTheme) {
                if (uiPrefs.getString(KEY_THEME_ID, null) != currentTheme.id) {
                    uiPrefs.edit().putString(KEY_THEME_ID, currentTheme.id).apply()
                }
                window.decorView.setBackgroundColor(paletteFor(currentTheme).background.toArgb())
            }
            TTTheme(themeId = currentTheme) {
                TTApp(repository, currentTheme = currentTheme)
            }
        }
        lifecycleScope.launch { TrackerNotification.sync(this@MainActivity) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TTApp(repo: TrackerRepository, currentTheme: TTThemeId = TTThemeId.CYAN) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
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
    val allSessions by repo.sessions.collectAsStateWithLifecycle(initialValue = emptyList())
    val savedIntervals by repo.intervals.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeTrackers by repo.activeTrackers.collectAsStateWithLifecycle(initialValue = emptyList())
    // Keep top-bar chip order stable (creation order by id) so tapping a chip highlights it without jumping positions.
    val orderedActiveTrackers = remember(activeTrackers) { activeTrackers.sortedBy { it.id } }
    val policy by repo.workdayPolicy.collectAsStateWithLifecycle(initialValue = WorkdayPolicy())
    val labels by repo.dao.labels().collectAsStateWithLifecycle(initialValue = emptyList())
    val projects by repo.dao.projects().collectAsStateWithLifecycle(initialValue = emptyList())
    val assignments by repo.dao.taskLabels().collectAsStateWithLifecycle(initialValue = emptyList())

    val zone = remember { ZoneId.systemDefault() }
    val allTaskEntities = remember(tasks) { tasks.map { it.task } }
    val tasksById = remember(allTaskEntities) { allTaskEntities.associateBy { it.id } }
    val sessionsById = remember(allSessions) { allSessions.associateBy { it.id } }

    var tab by remember { mutableIntStateOf(0) }
    var newMode by remember { mutableStateOf(false) }
    var insights by remember { mutableStateOf(false) }
    var aiCoach by remember { mutableStateOf(false) }
    var historyId by remember { mutableStateOf<Long?>(null) }

    // Focused active tracker id on Stopwatch (null when starting a brand-new / non-active task)
    var focusedTrackerId by remember { mutableStateOf<Long?>(null) }
    var draftTaskId by remember { mutableStateOf<Long?>(null) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var descriptionSaveState by remember { mutableStateOf("") }
    var shownTime by remember { mutableStateOf<String?>(null) }
    var revealCount by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var slideDirection by remember { mutableIntStateOf(1) }

    // Modals & Home multi-selection
    var showLogTimeDialog by remember { mutableStateOf(false) }
    var logTimeInitialTitle by remember { mutableStateOf("") }
    var editingSession by remember { mutableStateOf<ResolvedSession?>(null) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showUnifyDialog by remember { mutableStateOf(false) }
    var selectedHomeGroupKeys by remember { mutableStateOf(setOf<String>()) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }

    // Keep focusedTrackerId aligned with activeTrackers list unless in newMode or draftTaskId
    val focusedTracker: ActiveTrackerEntity? = remember(activeTrackers, focusedTrackerId, newMode, draftTaskId) {
        when {
            newMode || draftTaskId != null -> null
            focusedTrackerId != null -> activeTrackers.firstOrNull { it.id == focusedTrackerId }
                ?: activeTrackers.firstOrNull()
            else -> activeTrackers.firstOrNull()
        }
    }
    val focusedSession: WorkSessionEntity? = focusedTracker?.let { sessionsById[it.sessionId] }
    val focusedTask: TaskEntity? = when {
        focusedTracker != null -> tasksById[focusedTracker.taskId]
        draftTaskId != null -> tasksById[draftTaskId!!]
        else -> null
    }
    val isNameLocked = focusedTracker != null

    val suggestions = remember(allTaskEntities, savedIntervals, title, repo.minSessionDurationMs) {
        buildTaskSuggestions(
            tasks = allTaskEntities,
            intervals = savedIntervals,
            query = if (isNameLocked) "" else title,
            minSessionDurationMs = repo.minSessionDurationMs
        )
    }

    val liveDurations = remember(activeTrackers, savedIntervals) {
        activeTrackers.filter { it.running }.associate { it.sessionId to repo.elapsed(it) }
    }

    val resolvedSessions = remember(
        allTaskEntities, allSessions, savedIntervals, activeTrackers, liveDurations, zone, policy, repo.minSessionDurationMs
    ) {
        resolveValidSessions(
            tasks = allTaskEntities,
            sessions = allSessions,
            intervals = savedIntervals,
            activeTrackers = activeTrackers,
            liveDurationsBySession = liveDurations,
            zone = zone,
            policy = policy,
            minSessionDurationMs = repo.minSessionDurationMs
        )
    }

    val duplicateGroups = remember(allTaskEntities, allSessions) {
        findDuplicateTaskGroups(allTaskEntities, allSessions)
    }

    // Immediate description flush helper so notes NEVER get lost
    suspend fun flushCurrentDescription() {
        val sid = focusedTracker?.sessionId ?: return
        val existing = sessionsById[sid]?.notes ?: ""
        val trimmed = description.trim()
        if (existing != trimmed) {
            repo.setSessionNotes(sid, trimmed)
            descriptionSaveState = "Saved"
        }
    }

    LaunchedEffect(repo) {
        repo.pruneShortEntries()
        syncSystem()
    }

    // Sync title & description when focused tracker or draft task changes
    LaunchedEffect(focusedTracker?.id, draftTaskId, newMode) {
        when {
            focusedTracker != null -> {
                title = tasksById[focusedTracker.taskId]?.title ?: ""
                description = sessionsById[focusedTracker.sessionId]?.notes ?: ""
                descriptionSaveState = ""
                shownTime = null
            }
            draftTaskId != null -> {
                title = tasksById[draftTaskId!!]?.title ?: ""
                description = ""
                descriptionSaveState = ""
                shownTime = null
            }
            newMode -> {
                descriptionSaveState = ""
                shownTime = null
            }
            else -> {
                title = ""
                description = ""
                descriptionSaveState = ""
                shownTime = null
            }
        }
    }

    // Debounced auto-save whenever user types a description for an active session
    LaunchedEffect(description, focusedTracker?.sessionId) {
        val sid = focusedTracker?.sessionId ?: return@LaunchedEffect
        val existing = sessionsById[sid]?.notes ?: ""
        if (description.trim() == existing) return@LaunchedEffect
        descriptionSaveState = "Saving…"
        delay(300L)
        repo.setSessionNotes(sid, description)
        descriptionSaveState = "Saved"
    }

    // Flush description when app moves to background
    DisposableEffect(lifecycleOwner, focusedTracker?.sessionId, description) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                val sid = focusedTracker?.sessionId
                val textSnapshot = description
                if (sid != null) {
                    scope.launch { repo.setSessionNotes(sid, textSnapshot) }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(statusMessage) {
        if (statusMessage != null) {
            delay(3200L)
            statusMessage = null
        }
    }

    fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun switchToTracker(tracker: ActiveTrackerEntity, direction: Int? = null) {
        val currentIdx = orderedActiveTrackers.indexOfFirst { it.id == focusedTracker?.id }
        val targetIdx = orderedActiveTrackers.indexOfFirst { it.id == tracker.id }
        val resolvedDirection = direction ?: when {
            currentIdx >= 0 && targetIdx >= 0 && targetIdx < currentIdx -> -1
            else -> 1
        }
        scope.launch {
            flushCurrentDescription()
            slideDirection = resolvedDirection
            newMode = false
            draftTaskId = null
            focusedTrackerId = tracker.id
            repo.focusTracker(tracker.id)
            syncSystem()
        }
    }

    fun cycleTracker(delta: Int) {
        if (orderedActiveTrackers.size < 2) return
        val currentIdx = orderedActiveTrackers.indexOfFirst { it.id == focusedTracker?.id }.coerceAtLeast(0)
        val nextIdx = (currentIdx + delta + orderedActiveTrackers.size) % orderedActiveTrackers.size
        switchToTracker(orderedActiveTrackers[nextIdx], direction = if (delta >= 0) 1 else -1)
    }

    // Modals
    if (showLogTimeDialog) {
        LogTimeDialog(
            suggestions = buildTaskSuggestions(allTaskEntities, savedIntervals, "", repo.minSessionDurationMs),
            defaultWorkDay = repo.currentWorkday(zone, policy),
            policy = policy,
            zone = zone,
            initialTitle = logTimeInitialTitle,
            onDismiss = { showLogTimeDialog = false },
            onSaveRange = { logTitle, logNotes, startMs, endMs, overrideDay ->
                showLogTimeDialog = false
                scope.launch {
                    repo.logManualRange(logTitle, logNotes, startMs, endMs, overrideDay)
                    statusMessage = "Logged \"$logTitle\""
                    syncSystem()
                }
            },
            onSaveDuration = { logTitle, logNotes, workDay, durationMs ->
                showLogTimeDialog = false
                scope.launch {
                    repo.logManualDuration(logTitle, logNotes, workDay, durationMs, zone)
                    statusMessage = "Logged ${TimeMath.format(durationMs)} for \"$logTitle\""
                    syncSystem()
                }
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
                    val norm = normalizeTaskName(entry.task.title)
                    val matchingIds = allTaskEntities
                        .filter { normalizeTaskName(it.title) == norm }
                        .map { it.id }
                        .ifEmpty { listOf(entry.task.id) }
                    for (tid in matchingIds) {
                        repo.renameTask(tid, newTitle)
                    }
                    if (focusedTracker?.taskId in matchingIds) {
                        title = newTitle
                    }
                    syncSystem()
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
                    if (focusedTracker?.sessionId == entry.session.id) {
                        description = notes
                    }
                    syncSystem()
                }
            },
            onDelete = {
                editingSession = null
                scope.launch {
                    repo.deleteSession(entry.session.id)
                    syncSystem()
                }
            }
        )
    }

    if (showSettingsDialog) {
        SettingsDialog(
            currentTheme = currentTheme,
            policy = policy,
            duplicateGroupCount = duplicateGroups.size,
            onDismiss = { showSettingsDialog = false },
            onSelectTheme = { theme ->
                scope.launch {
                    repo.setAppTheme(theme.id)
                    syncSystem()
                }
            },
            onUpdateCutoff = { h, m ->
                scope.launch { repo.setWorkdayCutoff(h, m) }
            },
            onOpenUnifyDuplicates = {
                showSettingsDialog = false
                showUnifyDialog = true
            }
        )
    }

    if (showUnifyDialog) {
        UnifyDuplicatesDialog(
            duplicateGroups = duplicateGroups,
            onDismiss = { showUnifyDialog = false },
            onConfirmMerge = { selectedNorms ->
                showUnifyDialog = false
                scope.launch {
                    val merged = repo.mergeSelectedDuplicateGroups(selectedNorms)
                    statusMessage = "Unified $merged duplicate task ${if (merged == 1) "entry" else "entries"}"
                    syncSystem()
                }
            }
        )
    }

    // Build Home day groups once so deletion & display share exact same keys
    val filteredResolvedForHome = remember(resolvedSessions, query, assignments, projects, labels) {
        val q = query.trim()
        if (q.isBlank()) resolvedSessions
        else resolvedSessions.filter { entry ->
            val tagIds = assignments.filter { it.taskId == entry.task.id }.map { it.labelId }.toSet()
            entry.task.title.contains(q, ignoreCase = true) ||
                entry.session.notes.contains(q, ignoreCase = true) ||
                entry.task.description.contains(q, ignoreCase = true) ||
                projects.any { it.id == entry.task.projectId && it.name.contains(q, ignoreCase = true) } ||
                labels.any { it.id in tagIds && it.name.contains(q, ignoreCase = true) }
        }
    }

    val homeDayGroups = remember(filteredResolvedForHome, allTaskEntities, allSessions) {
        buildHomeDayGroups(filteredResolvedForHome, allTaskEntities, allSessions)
    }

    if (confirmDeleteSelected) {
        val count = selectedHomeGroupKeys.size
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            containerColor = Graphite,
            title = { Text("Remove selected?") },
            text = { Text("Remove $count selected ${if (count == 1) "card" else "cards"} and their sessions from Home?") },
            confirmButton = {
                TextButton(onClick = {
                    val keysToDelete = selectedHomeGroupKeys
                    val sessionIds = homeDayGroups.flatMap { dayGroup ->
                        dayGroup.taskGroups
                            .filter { "${it.day}-${it.normalizedName}" in keysToDelete }
                            .flatMap { tg -> tg.sessions.map { it.session.id } }
                    }
                    confirmDeleteSelected = false
                    selectedHomeGroupKeys = emptySet()
                    scope.launch {
                        repo.deleteSessions(sessionIds)
                        syncSystem()
                    }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelected = false }) { Text("Cancel", color = Muted) }
            }
        )
    }

    val navItemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = Cyan,
        selectedTextColor = Cyan,
        indicatorColor = TealSurface,
        unselectedIconColor = Muted,
        unselectedTextColor = Muted
    )

    Scaffold(
        containerColor = Carbon,
        bottomBar = {
            NavigationBar(
                containerColor = Graphite,
                tonalElevation = 0.dp
            ) {
                NavigationBarItem(
                    selected = tab == 0 && !insights && !aiCoach && historyId == null,
                    onClick = {
                        scope.launch { flushCurrentDescription() }
                        tab = 0; historyId = null; insights = false; aiCoach = false; selectedHomeGroupKeys = emptySet()
                    },
                    icon = { Icon(Icons.Rounded.Timer, "Time Tracker") },
                    label = {
                        Text(
                            if (activeTrackers.isNotEmpty()) "Tracker (${activeTrackers.size})"
                            else "Time Tracker"
                        )
                    },
                    colors = navItemColors
                )
                NavigationBarItem(
                    selected = tab == 1 && !insights && !aiCoach && historyId == null,
                    onClick = {
                        scope.launch { flushCurrentDescription() }
                        tab = 1; historyId = null; insights = false; aiCoach = false; selectedHomeGroupKeys = emptySet()
                    },
                    icon = { Icon(Icons.Rounded.Home, "Home") },
                    label = { Text("Home") },
                    colors = navItemColors
                )
            }
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            if (aiCoach) {
                AiCoachScreen(
                    repo = repo,
                    onBack = { aiCoach = false },
                    onStartRecommendedTask = { recommendedTitle ->
                        aiCoach = false
                        scope.launch {
                            val newTrackerId = repo.startByTitle(recommendedTitle, "")
                            newMode = false
                            draftTaskId = null
                            focusedTrackerId = newTrackerId
                            tab = 0
                            syncSystem()
                            requestNotifPermissionIfNeeded()
                        }
                    }
                )
            } else if (insights) {
                InsightsScreen(repo, onBack = { insights = false })
            } else if (historyId != null) {
                HistoryScreen(
                    repo = repo,
                    taskId = historyId!!,
                    onBack = { historyId = null },
                    onMutated = { syncSystem() }
                )
            } else if (tab == 0) {
                // =============================================================
                // NO-SCROLL STOPWATCH SCREEN (Simultaneous Multi-Timer Capable)
                // =============================================================
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "TIME TRACKER",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = Cyan,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            logTimeInitialTitle = title.trim()
                            showLogTimeDialog = true
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Raised,
                            contentColor = SoftWhite
                        )
                    ) {
                        Icon(Icons.Rounded.EditCalendar, null, modifier = Modifier.size(15.dp), tint = Cyan)
                        Spacer(Modifier.width(4.dp))
                        Text("Log", style = MaterialTheme.typography.labelMedium)
                    }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                flushCurrentDescription()
                                newMode = true
                                draftTaskId = null
                                focusedTrackerId = null
                                title = ""
                                description = ""
                                shownTime = null
                                statusMessage = null
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = TealSurface,
                            contentColor = Cyan
                        )
                    ) {
                        Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("New task", style = MaterialTheme.typography.labelMedium)
                    }
                }

                // Active simultaneous timers strip + swipe-to-flip switcher
                if (orderedActiveTrackers.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (orderedActiveTrackers.size > 1) {
                            IconButton(
                                onClick = { cycleTracker(-1) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Rounded.ChevronLeft, "Previous timer", tint = Cyan, modifier = Modifier.size(20.dp))
                            }
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            orderedActiveTrackers.forEach { tr ->
                                val trTitle = tasksById[tr.taskId]?.title ?: "Task"
                                val isFocused = focusedTracker?.id == tr.id
                                FilterChip(
                                    selected = isFocused,
                                    onClick = { switchToTracker(tr) },
                                    leadingIcon = {
                                        Box(
                                            Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(if (tr.running) Cyan else Amber)
                                        )
                                    },
                                    label = {
                                        Text(
                                            trTitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = TealSurface,
                                        selectedLabelColor = SoftWhite,
                                        containerColor = Graphite,
                                        labelColor = Muted
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = isFocused,
                                        selectedBorderColor = Cyan,
                                        borderColor = SubtleBorder
                                    )
                                )
                            }
                        }
                        if (orderedActiveTrackers.size > 1) {
                            IconButton(
                                onClick = { cycleTracker(1) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Rounded.ChevronRight, "Next timer", tint = Cyan, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Main stopwatch body with horizontal swipe-to-flip between simultaneous timers
                var dragAccum by remember { mutableFloatStateOf(0f) }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .pointerInput(activeTrackers.size, focusedTracker?.id) {
                            if (activeTrackers.size > 1) {
                                detectHorizontalDragGestures(
                                    onDragStart = { dragAccum = 0f },
                                    onHorizontalDrag = { _, dragAmount -> dragAccum += dragAmount },
                                    onDragEnd = {
                                        if (dragAccum > 80f) cycleTracker(-1)
                                        else if (dragAccum < -80f) cycleTracker(1)
                                    }
                                )
                            }
                        },
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AnimatedContent(
                        targetState = focusedTracker?.id ?: -1L,
                        transitionSpec = {
                            if (slideDirection >= 0) {
                                (slideInHorizontally { it / 4 } + fadeIn()) togetherWith
                                    (slideOutHorizontally { -it / 4 } + fadeOut())
                            } else {
                                (slideInHorizontally { -it / 4 } + fadeIn()) togetherWith
                                    (slideOutHorizontally { it / 4 } + fadeOut())
                            }
                        },
                        label = "active-timer-flip"
                    ) { targetTrackerId ->
                        val isTargetLocked = targetTrackerId != -1L
                        val isTargetCurrent = targetTrackerId == (focusedTracker?.id ?: -1L)
                        val targetTracker = if (isTargetLocked) activeTrackers.firstOrNull { it.id == targetTrackerId } else null
                        val displayedTitle = if (isTargetCurrent) title else targetTracker?.let { tasksById[it.taskId]?.title } ?: title
                        val displayedDesc = if (isTargetCurrent) description else targetTracker?.let { sessionsById[it.sessionId]?.notes } ?: description

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = displayedTitle,
                                onValueChange = { if (!isTargetLocked && isTargetCurrent) { title = it; draftTaskId = null } },
                                readOnly = isTargetLocked,
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = {
                                    Text(if (isTargetLocked) "Task / Job (active)" else "What are you working on?")
                                },
                                trailingIcon = if (isTargetLocked) {
                                    { Icon(Icons.Rounded.Lock, "Task name locked", tint = Muted, modifier = Modifier.size(18.dp)) }
                                } else null
                            )

                            // Compact single-row horizontal suggestions (preserves most-used without forcing scroll!)
                            if (!isTargetLocked) {
                                val topSuggestions = suggestions.take(6)
                                val exactSingleMatch = topSuggestions.size == 1 &&
                                    topSuggestions.first().title.equals(title.trim(), ignoreCase = true)
                                if (topSuggestions.isNotEmpty() && !exactSingleMatch) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "Most used:",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Cyan
                                        )
                                        topSuggestions.forEach { s ->
                                            AssistChip(
                                                onClick = { title = s.title; draftTaskId = null },
                                                label = {
                                                    Text(
                                                        "${s.title} · ${s.usageCount}x",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                },
                                                colors = AssistChipDefaults.assistChipColors(
                                                    containerColor = Graphite,
                                                    labelColor = SoftWhite
                                                ),
                                                border = BorderStroke(1.dp, Cyan.copy(alpha = 0.35f))
                                            )
                                        }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = displayedDesc,
                                onValueChange = { if (isTargetCurrent) description = it },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 2,
                                maxLines = 2,
                                label = {
                                    Text(
                                        if (isTargetCurrent && descriptionSaveState.isNotEmpty())
                                            "Session description · $descriptionSaveState"
                                        else "Session description (optional)"
                                    )
                                }
                            )
                        }
                    }

                    // Compact Status + On-Demand Check Time card (fits comfortably without scroll)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Graphite,
                        border = BorderStroke(
                            1.dp,
                            if (focusedTracker?.running == true) Cyan.copy(alpha = 0.55f) else SubtleBorder
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                if (shownTime != null) {
                                    Text(
                                        shownTime!!,
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Cyan
                                    )
                                    Text(
                                        if (focusedTracker?.running == true) "Session elapsed" else "Paused session",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted
                                    )
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        focusedTracker?.running == true -> Cyan
                                                        focusedTracker != null -> Amber
                                                        else -> Muted
                                                    }
                                                )
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            when {
                                                focusedTracker?.running == true -> "Tracking quietly"
                                                focusedTracker != null -> "Paused"
                                                newMode -> "New simultaneous timer"
                                                else -> "Ready whenever you are"
                                            },
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = SoftWhite
                                        )
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    val subLine = when {
                                        focusedTracker?.running == true -> {
                                            val startMs = focusedSession?.startedAt ?: focusedTracker.startWallMs
                                            "Started " + Instant.ofEpochMilli(startMs).atZone(zone)
                                                .toLocalTime().format(HOME_TIME_FMT)
                                        }
                                        focusedTracker != null -> "Tap Resume to continue or Stop to save"
                                        activeTrackers.isNotEmpty() -> "${activeTrackers.size} active in background · won't be stopped"
                                        else -> "Time is saved quietly, not watched."
                                    }
                                    Text(subLine, style = MaterialTheme.typography.bodySmall, color = Muted)
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            OutlinedButton(
                                onClick = {
                                    val tid = focusedTracker?.id ?: return@OutlinedButton
                                    revealCount++
                                    val sequence = revealCount
                                    scope.launch {
                                        shownTime = TimeMath.format(repo.checkTime(tid).sessionMs)
                                        delay(
                                            accessibility?.calculateRecommendedTimeoutMillis(
                                                originalTimeoutMillis = 3000, containsText = true
                                            ) ?: 3000L
                                        )
                                        if (revealCount == sequence) shownTime = null
                                    }
                                },
                                enabled = focusedTracker != null,
                                border = BorderStroke(1.dp, if (focusedTracker != null) Cyan else SubtleBorder),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Icon(Icons.Rounded.Visibility, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Check", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    if (statusMessage != null) {
                        Text(
                            statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = Cyan,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }

                // ONE single horizontal action row at the bottom (side by side, zero scrolling!)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            if (busy) return@Button
                            busy = true
                            scope.launch {
                                try {
                                    val tr = focusedTracker
                                    if (tr != null) {
                                        repo.setSessionNotes(tr.sessionId, description)
                                        if (tr.running) {
                                            repo.pause(tr.id)
                                        } else {
                                            repo.resume(tr.id)
                                        }
                                        syncSystem()
                                        requestNotifPermissionIfNeeded()
                                        shownTime = null
                                    } else {
                                        val draftId = draftTaskId
                                        val newTrackerId = if (draftId != null) {
                                            repo.start(
                                                taskId = draftId,
                                                sessionNotes = description,
                                                forceNewSession = false
                                            )
                                        } else {
                                            repo.startByTitle(title, description)
                                        }
                                        newMode = false
                                        draftTaskId = null
                                        focusedTrackerId = newTrackerId
                                        syncSystem()
                                        requestNotifPermissionIfNeeded()
                                        shownTime = null
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = (focusedTracker != null || title.isNotBlank()) && !busy,
                        modifier = Modifier
                            .weight(1.35f)
                            .height(50.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            if (focusedTracker?.running == true) Icons.Rounded.Pause
                            else Icons.Rounded.PlayArrow,
                            null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                focusedTracker?.running == true -> "Pause"
                                focusedTracker != null -> "Resume"
                                else -> "Start"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            val tr = focusedTracker ?: return@OutlinedButton
                            if (busy) return@OutlinedButton
                            busy = true
                            scope.launch {
                                try {
                                    val kept = repo.stop(tr.id, finalNotes = description)
                                    syncSystem()
                                    focusedTrackerId = null
                                    draftTaskId = null
                                    newMode = false
                                    shownTime = null
                                    if (!kept) {
                                        statusMessage = "Session under 1 min was removed."
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = focusedTracker != null && !busy,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (focusedTracker != null) Cyan.copy(alpha = 0.7f) else SubtleBorder
                        )
                    ) {
                        Icon(Icons.Rounded.Stop, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Stop")
                    }
                }
            } else {
                // =============================================================
                // HOME TAB (Strict Descending Order, Per-Session Descriptions,
                // No Midnight Slicing, Tap Session to Edit / Move Workday)
                // =============================================================
                val inSelectionMode = selectedHomeGroupKeys.isNotEmpty()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (inSelectionMode) {
                        IconButton(onClick = { selectedHomeGroupKeys = emptySet() }) {
                            Icon(Icons.Rounded.Close, "Cancel selection")
                        }
                        Text(
                            "${selectedHomeGroupKeys.size} selected",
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
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = {
                            logTimeInitialTitle = ""
                            showLogTimeDialog = true
                        }) {
                            Icon(Icons.Rounded.EditCalendar, "Log time", tint = Cyan)
                        }
                        IconButton(onClick = { aiCoach = true }) {
                            Icon(Icons.Rounded.AutoAwesome, "Local AI Coach", tint = Cyan)
                        }
                        IconButton(onClick = { insights = true }) {
                            Icon(Icons.Rounded.BarChart, "Insights", tint = Cyan)
                        }
                        IconButton(onClick = { showSettingsDialog = true }) {
                            Icon(Icons.Rounded.Settings, "Settings", tint = Muted)
                        }
                        IconButton(onClick = {
                            newMode = true
                            draftTaskId = null
                            focusedTrackerId = null
                            title = ""
                            description = ""
                            shownTime = null
                            tab = 0
                        }) {
                            Icon(Icons.Rounded.Add, "New task", tint = Cyan)
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Muted) },
                    label = { Text("Search tasks and session descriptions") }
                )

                if (duplicateGroups.isNotEmpty() && !inSelectionMode) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = TealSurface,
                        border = BorderStroke(1.dp, Cyan.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.CallMerge, null, tint = Cyan, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "${duplicateGroups.size} duplicate task ${if (duplicateGroups.size == 1) "name" else "names"} in DB",
                                style = MaterialTheme.typography.bodySmall,
                                color = SoftWhite,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { showUnifyDialog = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Review & Unify", color = Cyan, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                val dateFormat = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG) }

                if (homeDayGroups.isEmpty()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (query.isNotBlank()) "No matching activities."
                            else "No activities tracked yet. Start a timer or tap Log.",
                            color = Muted
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 12.dp)
                    ) {
                        homeDayGroups.forEach { dayGroup ->
                            item(key = "header-${dayGroup.day}") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        dayGroup.day.format(dateFormat),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SoftWhite,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        formatHours(dayGroup.totalDurationMs),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = Cyan
                                    )
                                }
                            }

                            items(
                                items = dayGroup.taskGroups,
                                key = { "${it.day}-${it.normalizedName}" }
                            ) { group ->
                                val groupKey = "${group.day}-${group.normalizedName}"
                                val isSelected = groupKey in selectedHomeGroupKeys
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (isSelected) TealSurface else Graphite,
                                    border = BorderStroke(
                                        width = if (isSelected) 2.dp else 1.dp,
                                        color = when {
                                            isSelected -> Cyan
                                            group.hasRunningSession -> Cyan.copy(alpha = 0.85f)
                                            else -> SubtleBorder
                                        }
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .combinedClickable(
                                            onClick = {
                                                if (inSelectionMode) {
                                                    selectedHomeGroupKeys = if (isSelected) {
                                                        selectedHomeGroupKeys - groupKey
                                                    } else {
                                                        selectedHomeGroupKeys + groupKey
                                                    }
                                                } else {
                                                    // Open in Stopwatch: if already active, focus it; else load as ready task
                                                    val active = activeTrackers.firstOrNull { it.taskId in group.allTaskIds }
                                                    if (active != null) {
                                                        focusedTrackerId = active.id
                                                        draftTaskId = null
                                                        newMode = false
                                                    } else {
                                                        focusedTrackerId = null
                                                        draftTaskId = group.primaryTaskId
                                                        newMode = false
                                                    }
                                                    tab = 0
                                                }
                                            },
                                            onLongClick = {
                                                selectedHomeGroupKeys = if (isSelected) {
                                                    selectedHomeGroupKeys - groupKey
                                                } else {
                                                    selectedHomeGroupKeys + groupKey
                                                }
                                            }
                                        )
                                ) {
                                    Column(Modifier.padding(14.dp)) {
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
                                            if (group.hasRunningSession) {
                                                Box(
                                                    Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(Cyan)
                                                )
                                                Spacer(Modifier.width(8.dp))
                                            }
                                            Text(
                                                group.displayTitle,
                                                modifier = Modifier.weight(1f),
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (!inSelectionMode) {
                                                IconButton(
                                                    onClick = { historyId = group.primaryTaskId },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Rounded.History,
                                                        "Session history",
                                                        tint = Muted,
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                }
                                            }
                                        }

                                        group.sessions.forEach { entry ->
                                            HorizontalDivider(
                                                modifier = Modifier.padding(vertical = 6.dp),
                                                color = SubtleBorder
                                            )
                                            val timeText = if (entry.session.hasTimeRange) {
                                                val sStr = Instant.ofEpochMilli(entry.firstStartMs)
                                                    .atZone(zone).toLocalTime().format(HOME_TIME_FMT)
                                                val eStr = when {
                                                    entry.isRunning -> "running"
                                                    entry.isPausedActive -> "paused"
                                                    else -> Instant.ofEpochMilli(entry.lastEndMs)
                                                        .atZone(zone).toLocalTime().format(HOME_TIME_FMT)
                                                }
                                                "$sStr to $eStr"
                                            } else {
                                                "Manual"
                                            }
                                            val badges = buildList {
                                                if (entry.session.isManual && entry.session.hasTimeRange) add("Manual")
                                                if (entry.session.workDayOverride != null && entry.session.hasTimeRange) add("Moved")
                                            }.joinToString(" · ")
                                            val sessionDesc = entry.session.notes

                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable(enabled = !inSelectionMode) {
                                                        editingSession = entry
                                                    }
                                                    .padding(vertical = 2.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        if (badges.isNotEmpty()) "$timeText · $badges" else timeText,
                                                        modifier = Modifier.weight(1f),
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = if (entry.isRunning) Cyan else Muted
                                                    )
                                                    Text(
                                                        TimeMath.format(entry.durationMs),
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.Medium,
                                                        color = Cyan
                                                    )
                                                    if (!inSelectionMode) {
                                                        Spacer(Modifier.width(6.dp))
                                                        Icon(
                                                            Icons.Rounded.Edit,
                                                            "Edit session",
                                                            tint = Muted.copy(alpha = 0.7f),
                                                            modifier = Modifier.size(15.dp)
                                                        )
                                                    }
                                                }
                                                if (sessionDesc.isNotBlank()) {
                                                    Spacer(Modifier.height(2.dp))
                                                    Text(
                                                        sessionDesc,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = SoftWhite.copy(alpha = 0.85f),
                                                        maxLines = 3,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }

                                        if (group.sessions.size > 1) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
                                                color = Cyan.copy(alpha = 0.4f)
                                            )
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "Total (${group.sessions.size} sessions)",
                                                    modifier = Modifier.weight(1f),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = SoftWhite
                                                )
                                                Text(
                                                    TimeMath.format(group.totalDurationMs),
                                                    style = MaterialTheme.typography.bodyMedium,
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
