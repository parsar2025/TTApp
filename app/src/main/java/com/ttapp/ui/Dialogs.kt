package com.ttapp.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat.is24HourFormat
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMerge
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ttapp.domain.*
import com.ttapp.integration.TrackerNotification
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val DATE_LABEL_FMT: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val TIME_24_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

private fun openDatePicker(context: Context, initial: LocalDate, onPicked: (LocalDate) -> Unit) {
    DatePickerDialog(
        context,
        { _, year, month, day -> onPicked(LocalDate.of(year, month + 1, day)) },
        initial.year,
        initial.monthValue - 1,
        initial.dayOfMonth
    ).show()
}

private fun openTimePicker(context: Context, initial: LocalTime, onPicked: (LocalTime) -> Unit) {
    TimePickerDialog(
        context,
        { _, hour, minute -> onPicked(LocalTime.of(hour, minute)) },
        initial.hour,
        initial.minute,
        is24HourFormat(context)
    ).show()
}

/** Shared polished container for all modal dialogs with consistent spacing, borders, and theme transitions. */
@Composable
private fun TTModalCard(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    headerAction: (@Composable () -> Unit)? = null,
    footer: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        // Keep the Dialog window constant-sized so inner expand/collapse transitions run at 120fps on GPU
        // without triggering native WindowManager relayouts on every animation frame.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .padding(horizontal = 16.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Graphite,
                border = BorderStroke(1.dp, SubtleBorder),
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = SoftWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!subtitle.isNullOrBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Cyan,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (headerAction != null) {
                            headerAction()
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.Close, "Close", tint = Muted, modifier = Modifier.size(20.dp))
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = content
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                        content = footer
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleSectionHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    valuePreview: String,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Raised,
        border = BorderStroke(1.dp, if (expanded) Cyan.copy(alpha = 0.55f) else SubtleBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, tint = Cyan, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = Muted)
                Text(
                    valuePreview,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = SoftWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = Muted
            )
        }
    }
}

private enum class ManualEntryMode(val label: String) {
    TimeRange("From – To"),
    Duration("Duration")
}

@Composable
fun LogTimeDialog(
    suggestions: List<TaskSuggestion>,
    defaultWorkDay: LocalDate,
    policy: WorkdayPolicy,
    zone: ZoneId,
    initialTitle: String = "",
    onDismiss: () -> Unit,
    onSaveRange: (title: String, notes: String, startMs: Long, endMs: Long, workDayOverride: LocalDate?) -> Unit,
    onSaveDuration: (title: String, notes: String, workDay: LocalDate, durationMs: Long) -> Unit
) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(ManualEntryMode.TimeRange) }
    var title by remember { mutableStateOf(initialTitle) }
    var notes by remember { mutableStateOf("") }
    var workDay by remember { mutableStateOf(defaultWorkDay) }

    val nowLocal = remember { LocalTime.now(zone).withSecond(0).withNano(0) }
    var startTime by remember { mutableStateOf(nowLocal.minusHours(1)) }
    var endTime by remember { mutableStateOf(nowLocal) }
    var customWorkDay by remember { mutableStateOf(false) }

    var hoursText by remember { mutableStateOf("1") }
    var minutesText by remember { mutableStateOf("0") }

    val filteredSuggestions = remember(suggestions, title) {
        val q = title.trim()
        if (q.isBlank()) suggestions.take(6)
        else suggestions.filter {
            it.title.contains(q, ignoreCase = true) ||
                normalizeTaskName(it.title).contains(normalizeTaskName(q))
        }.take(6)
    }

    val computedStartZdt = remember(workDay, startTime, zone) { workDay.atTime(startTime).atZone(zone) }
    val crossesMidnight = endTime <= startTime
    val computedEndZdt = remember(workDay, endTime, crossesMidnight, zone) {
        val endDate = if (crossesMidnight) workDay.plusDays(1) else workDay
        endDate.atTime(endTime).atZone(zone)
    }
    val rangeDurationMs = remember(computedStartZdt, computedEndZdt) {
        TimeMath.safeDuration(
            computedStartZdt.toInstant().toEpochMilli(),
            computedEndZdt.toInstant().toEpochMilli()
        )
    }
    val durationHours = hoursText.toIntOrNull()?.coerceAtLeast(0) ?: 0
    val durationMinutes = minutesText.toIntOrNull()?.coerceAtLeast(0) ?: 0
    val manualDurationMs = (durationHours * 3_600_000L) + (durationMinutes * 60_000L)

    val canSave = title.isNotBlank() && when (mode) {
        ManualEntryMode.TimeRange -> rangeDurationMs > 0L
        ManualEntryMode.Duration -> manualDurationMs > 0L
    }

    TTModalCard(
        title = "Log Time",
        subtitle = "Add a manual session with its own description",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) }
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = canSave,
                shape = RoundedCornerShape(12.dp),
                onClick = {
                    if (mode == ManualEntryMode.TimeRange) {
                        val startMs = computedStartZdt.toInstant().toEpochMilli()
                        val endMs = computedEndZdt.toInstant().toEpochMilli()
                        val autoDay = workdayForInstant(startMs, zone, policy)
                        val override = if (customWorkDay || autoDay != workDay) workDay else null
                        onSaveRange(title.trim(), notes.trim(), startMs, endMs, override)
                    } else {
                        onSaveDuration(title.trim(), notes.trim(), workDay, manualDurationMs)
                    }
                }
            ) { Text("Save Session") }
        }
    ) {
        // Segmented mode toggle
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = Raised,
            border = BorderStroke(1.dp, SubtleBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ManualEntryMode.entries.forEach { m ->
                    val selected = mode == m
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) TealSurface else Raised,
                        border = if (selected) BorderStroke(1.dp, Cyan.copy(alpha = 0.65f)) else null,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { mode = m }
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                m.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) Cyan else Muted
                            )
                        }
                    }
                }
            }
        }

        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("Task / Job name") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        if (filteredSuggestions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                filteredSuggestions.forEach { s ->
                    AssistChip(
                        onClick = { title = s.title },
                        label = { Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        border = BorderStroke(1.dp, Cyan.copy(alpha = 0.3f))
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = Raised,
            border = BorderStroke(1.dp, SubtleBorder),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable {
                    openDatePicker(context, workDay) { picked ->
                        workDay = picked
                        customWorkDay = true
                    }
                }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.CalendarToday, null, modifier = Modifier.size(18.dp), tint = Cyan)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Workday", style = MaterialTheme.typography.labelSmall, color = Muted)
                    Text(
                        "${workDay.format(DATE_LABEL_FMT)} · ${JalaliCalendar.formatNumeric(workDay)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SoftWhite
                    )
                }
                Icon(Icons.Rounded.ChevronRight, null, tint = Muted)
            }
        }

        AnimatedContent(
            targetState = mode,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "manual-mode-switch"
        ) { activeMode ->
            if (activeMode == ManualEntryMode.TimeRange) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Raised,
                            border = BorderStroke(1.dp, SubtleBorder),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { openTimePicker(context, startTime) { startTime = it } }
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text("From", style = MaterialTheme.typography.labelSmall, color = Muted)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    startTime.format(TIME_24_FMT),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SoftWhite
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Raised,
                            border = BorderStroke(1.dp, SubtleBorder),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { openTimePicker(context, endTime) { endTime = it } }
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text("To", style = MaterialTheme.typography.labelSmall, color = Muted)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    endTime.format(TIME_24_FMT),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SoftWhite
                                )
                            }
                        }
                    }
                    Text(
                        buildString {
                            append("Total: ${TimeMath.format(rangeDurationMs)}")
                            if (crossesMidnight) append(" · Crosses midnight (stays on ${workDay.format(DATE_LABEL_FMT)})")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Cyan
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = hoursText,
                            onValueChange = { if (it.all(Char::isDigit) && it.length <= 2) hoursText = it },
                            label = { Text("Hours") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = minutesText,
                            onValueChange = { if (it.all(Char::isDigit) && it.length <= 3) minutesText = it },
                            label = { Text("Minutes") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (manualDurationMs > 0L) {
                        Text(
                            "Logged as Manual · ${TimeMath.format(manualDurationMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Cyan
                        )
                    }
                }
            }
        }

        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            label = { Text("Session description") },
            placeholder = { Text("What did you work on?", color = Muted) },
            minLines = 2,
            maxLines = 4,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun EditSessionDialog(
    entry: ResolvedSession,
    policy: WorkdayPolicy,
    zone: ZoneId,
    onDismiss: () -> Unit,
    onRenameTask: (newTitle: String) -> Unit,
    onSave: (
        notes: String,
        workDayOverride: LocalDate?,
        newStartMs: Long?,
        newEndMs: Long?,
        manualDurationMs: Long?,
        hasTimeRange: Boolean
    ) -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    var taskTitleText by remember(entry.task.id) { mutableStateOf(entry.task.title) }
    var editingTitle by remember(entry.task.id) { mutableStateOf(false) }

    var notes by remember(entry.session.id) {
        mutableStateOf(entry.session.notes)
    }
    var assignedDay by remember(entry.session.id) { mutableStateOf(entry.workDay) }
    var useManualOverride by remember(entry.session.id) { mutableStateOf(entry.session.workDayOverride != null) }
    val hasRange = entry.session.hasTimeRange

    var showWorkdayControls by remember(entry.session.id) { mutableStateOf(false) }
    var showTimeControls by remember(entry.session.id) { mutableStateOf(false) }

    val startZdtInit = remember(entry.firstStartMs, zone) {
        Instant.ofEpochMilli(entry.firstStartMs).atZone(zone)
    }
    val endZdtInit = remember(entry.lastEndMs, zone) {
        Instant.ofEpochMilli(entry.lastEndMs).atZone(zone)
    }
    var startDate by remember(entry.session.id) { mutableStateOf(startZdtInit.toLocalDate()) }
    var startTime by remember(entry.session.id) { mutableStateOf(startZdtInit.toLocalTime().withSecond(0).withNano(0)) }
    var endDate by remember(entry.session.id) { mutableStateOf(endZdtInit.toLocalDate()) }
    var endTime by remember(entry.session.id) { mutableStateOf(endZdtInit.toLocalTime().withSecond(0).withNano(0)) }
    var timeEdited by remember(entry.session.id) { mutableStateOf(false) }

    val initTotalMins = (entry.durationMs / 60_000L).toInt()
    var hoursText by remember(entry.session.id) { mutableStateOf((initTotalMins / 60).toString()) }
    var minutesText by remember(entry.session.id) { mutableStateOf((initTotalMins % 60).toString()) }
    var durationEdited by remember(entry.session.id) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    val newStartMs = remember(startDate, startTime, zone) {
        startDate.atTime(startTime).atZone(zone).toInstant().toEpochMilli()
    }
    val newEndMs = remember(endDate, endTime, zone) {
        endDate.atTime(endTime).atZone(zone).toInstant().toEpochMilli()
    }
    val editedDurationMs = ((hoursText.toIntOrNull() ?: 0) * 3_600_000L) +
        ((minutesText.toIntOrNull() ?: 0) * 60_000L)

    val titleValid = taskTitleText.isNotBlank()
    val isValid = titleValid && if (hasRange) (!timeEdited || newEndMs >= newStartMs) else (!durationEdited || editedDurationMs > 0L)

    val timePreview = if (hasRange) {
        "${startTime.format(TIME_24_FMT)} – ${if (entry.isRunning) "Running" else endTime.format(TIME_24_FMT)} (${TimeMath.format(entry.durationMs)})"
    } else {
        "Manual · ${TimeMath.format(if (durationEdited) editedDurationMs else entry.durationMs)}"
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Graphite,
            title = { Text("Delete session?", fontWeight = FontWeight.Bold) },
            text = { Text("Remove this session from \"${taskTitleText.trim()}\"?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel", color = Muted) }
            }
        )
    }

    TTModalCard(
        title = taskTitleText.ifBlank { entry.task.title },
        subtitle = if (entry.isRunning) "Active session · Live" else "Edit session details",
        onDismiss = onDismiss,
        headerAction = {
            IconButton(
                onClick = { editingTitle = !editingTitle },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Rounded.Edit,
                    "Rename task",
                    tint = if (editingTitle) Cyan else Muted,
                    modifier = Modifier.size(18.dp)
                )
            }
        },
        footer = {
            TextButton(onClick = { confirmDelete = true }) {
                Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) }
            Spacer(Modifier.width(6.dp))
            Button(
                enabled = isValid,
                shape = RoundedCornerShape(12.dp),
                onClick = {
                    if (taskTitleText.trim() != entry.task.title) {
                        onRenameTask(taskTitleText.trim())
                    }
                    onSave(
                        notes.trim(),
                        if (useManualOverride) assignedDay else null,
                        if (hasRange && timeEdited) newStartMs else null,
                        if (hasRange && timeEdited) newEndMs else null,
                        if (!hasRange && durationEdited) editedDurationMs else null,
                        hasRange
                    )
                }
            ) { Text("Save") }
        }
    ) {
        // Collapsible inline Task/Job Title editor for fixing typos
        AnimatedVisibility(
            visible = editingTitle,
            enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(150)),
            exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(110))
        ) {
            OutlinedTextField(
                value = taskTitleText,
                onValueChange = { taskTitleText = it },
                label = { Text("Rename task / job title") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Primary focus: Per-session description (always editable, even after session ends)
        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            label = { Text("Session description") },
            placeholder = { Text("Add or update what you did in this session…", color = Muted) },
            minLines = 3,
            maxLines = 5,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        // Collapsible Workday reassignment section
        CollapsibleSectionHeader(
            icon = Icons.Rounded.CalendarToday,
            label = "Assigned Workday" + if (useManualOverride) " (Manual)" else " (Auto)",
            valuePreview = "${assignedDay.format(DATE_LABEL_FMT)} · ${JalaliCalendar.formatNumeric(assignedDay)}",
            expanded = showWorkdayControls,
            onToggle = { showWorkdayControls = !showWorkdayControls }
        )

        AnimatedVisibility(
            visible = showWorkdayControls,
            enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(150)),
            exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(110))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            assignedDay = assignedDay.minusDays(1)
                            useManualOverride = true
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = TealSurface,
                            contentColor = Cyan
                        )
                    ) {
                        Text("← Prev day", style = MaterialTheme.typography.labelMedium)
                    }
                    FilledTonalButton(
                        onClick = {
                            assignedDay = assignedDay.plusDays(1)
                            useManualOverride = true
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Raised,
                            contentColor = SoftWhite
                        )
                    ) {
                        Text("Next day →", style = MaterialTheme.typography.labelMedium)
                    }
                    FilledTonalButton(
                        onClick = {
                            openDatePicker(context, assignedDay) { picked ->
                                assignedDay = picked
                                useManualOverride = true
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Raised,
                            contentColor = Cyan
                        )
                    ) {
                        Icon(Icons.Rounded.DateRange, "Pick date", modifier = Modifier.size(18.dp))
                    }
                }
                if (useManualOverride) {
                    TextButton(
                        onClick = {
                            useManualOverride = false
                            assignedDay = workdayForInstant(entry.firstStartMs, zone, policy)
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        Text(
                            "Reset to automatic cutoff (${policy.formatCutoff()})",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted
                        )
                    }
                }
            }
        }

        // Collapsible Time / Duration section (for non-running sessions)
        if (!entry.isRunning) {
            CollapsibleSectionHeader(
                icon = Icons.Rounded.Schedule,
                label = if (hasRange) "Time Range" else "Manual Duration",
                valuePreview = timePreview,
                expanded = showTimeControls,
                onToggle = { showTimeControls = !showTimeControls }
            )

            AnimatedVisibility(
                visible = showTimeControls,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                if (hasRange) {
                    Column(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Raised,
                                border = BorderStroke(1.dp, SubtleBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        openTimePicker(context, startTime) { picked ->
                                            startTime = picked
                                            timeEdited = true
                                        }
                                    }
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text("Start", style = MaterialTheme.typography.labelSmall, color = Muted)
                                    Text(
                                        startTime.format(TIME_24_FMT),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SoftWhite
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Raised,
                                border = BorderStroke(1.dp, SubtleBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        openTimePicker(context, endTime) { picked ->
                                            endTime = picked
                                            if (picked < startTime && endDate == startDate) {
                                                endDate = startDate.plusDays(1)
                                            }
                                            timeEdited = true
                                        }
                                    }
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text("End", style = MaterialTheme.typography.labelSmall, color = Muted)
                                    Text(
                                        endTime.format(TIME_24_FMT),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SoftWhite
                                    )
                                }
                            }
                        }
                        if (timeEdited && newEndMs < newStartMs) {
                            Text(
                                "End time must be after start time.",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = hoursText,
                            onValueChange = {
                                if (it.all(Char::isDigit) && it.length <= 2) {
                                    hoursText = it
                                    durationEdited = true
                                }
                            },
                            label = { Text("Hours") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = minutesText,
                            onValueChange = {
                                if (it.all(Char::isDigit) && it.length <= 3) {
                                    minutesText = it
                                    durationEdited = true
                                }
                            },
                            label = { Text("Minutes") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

/** Confirmation & selective merge dialog so tapping Unify lets the user inspect and check which duplicates to merge. */
@Composable
fun UnifyDuplicatesDialog(
    duplicateGroups: List<DuplicateTaskGroup>,
    onDismiss: () -> Unit,
    onConfirmMerge: (selectedNormalizedNames: Set<String>) -> Unit
) {
    var selected by remember(duplicateGroups) {
        mutableStateOf(duplicateGroups.map { it.normalizedName }.toSet())
    }

    TTModalCard(
        title = "Unify Duplicate Tasks",
        subtitle = "Choose which duplicate groups to merge (sessions & notes stay intact)",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) }
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = selected.isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
                onClick = { onConfirmMerge(selected) }
            ) {
                Icon(Icons.AutoMirrored.Rounded.CallMerge, null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("Unify (${selected.size})")
            }
        }
    ) {
        if (duplicateGroups.isEmpty()) {
            Text("No duplicate task entries found.", color = Muted)
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${selected.size} of ${duplicateGroups.size} selected",
                    style = MaterialTheme.typography.labelMedium,
                    color = Cyan
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { selected = duplicateGroups.map { it.normalizedName }.toSet() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) { Text("All", style = MaterialTheme.typography.labelMedium, color = Cyan) }
                    TextButton(
                        onClick = { selected = emptySet() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) { Text("None", style = MaterialTheme.typography.labelMedium, color = Muted) }
                }
            }

            duplicateGroups.forEach { group ->
                val isChecked = group.normalizedName in selected
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isChecked) TealSurface else Raised,
                    border = BorderStroke(1.dp, if (isChecked) Cyan.copy(alpha = 0.6f) else SubtleBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            selected = if (isChecked) selected - group.normalizedName
                            else selected + group.normalizedName
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isChecked,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + group.normalizedName
                                else selected - group.normalizedName
                            }
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                group.primaryTask.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = SoftWhite
                            )
                            Text(
                                "Merges ${group.duplicateTasks.size} duplicate ${if (group.duplicateTasks.size == 1) "entry" else "entries"}: " +
                                    group.allTasks.joinToString(", ") { "\"${it.title}\"" },
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsDialog(
    currentTheme: TTThemeId,
    policy: WorkdayPolicy,
    duplicateGroupCount: Int,
    onDismiss: () -> Unit,
    onSelectTheme: (TTThemeId) -> Unit,
    onUpdateCutoff: (hour: Int, minute: Int) -> Unit,
    onOpenUnifyDuplicates: () -> Unit
) {
    val context = LocalContext.current
    val liveUpdatesAllowed = remember { TrackerNotification.canPostLiveUpdates(context) }
    val presets = listOf(0, 1, 2, 3, 4)

    TTModalCard(
        title = "Settings",
        subtitle = "Theme, workday cutoff & notifications",
        onDismiss = onDismiss,
        footer = {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(12.dp)
            ) { Text("Done") }
        }
    ) {
        // Appearance / Theme picker
        Text("Appearance", style = MaterialTheme.typography.labelLarge, color = Cyan)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TTThemeId.entries.forEach { theme ->
                val isSelected = theme == currentTheme
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) TealSurface else Raised,
                    border = BorderStroke(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) theme.previewColor else SubtleBorder
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectTheme(theme) }
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(theme.previewColor),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = "Selected",
                                    tint = Carbon,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            theme.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) SoftWhite else Muted,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = SubtleBorder)

        // Workday cutoff
        Text("Workday Cutoff Time", style = MaterialTheme.typography.labelLarge, color = Cyan)
        Text(
            "Sessions started before ${policy.formatCutoff()} belong to the previous day, and sessions crossing midnight stay intact without slicing.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.forEach { h ->
                FilterChip(
                    selected = policy.cutoffHour == h && policy.cutoffMinute == 0,
                    onClick = { onUpdateCutoff(h, 0) },
                    label = { Text(String.format(Locale.US, "%02d:00", h)) }
                )
            }
        }
        OutlinedButton(
            onClick = {
                openTimePicker(context, policy.cutoffTime) { picked ->
                    onUpdateCutoff(picked.hour.coerceAtMost(12), picked.minute)
                }
            },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, SubtleBorder)
        ) {
            Icon(Icons.Rounded.Schedule, null, modifier = Modifier.size(16.dp), tint = Cyan)
            Spacer(Modifier.width(6.dp))
            Text("Custom cutoff (${policy.formatCutoff()})", color = SoftWhite)
        }

        HorizontalDivider(color = SubtleBorder)

        // AOD & Live Notifications
        Text("AOD & Live Notifications", style = MaterialTheme.typography.labelLarge, color = Cyan)
        Text(
            if (liveUpdatesAllowed) {
                "Live notifications are enabled and match your selected theme."
            } else {
                "Live notification promotion is disabled in system settings. Enable it to show TTApp on Lock Screen & AOD."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (liveUpdatesAllowed) Muted else Amber
        )
        OutlinedButton(
            onClick = { TrackerNotification.openLiveUpdateSettings(context) },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Cyan.copy(alpha = 0.6f))
        ) {
            Icon(Icons.Rounded.NotificationsActive, null, modifier = Modifier.size(16.dp), tint = Cyan)
            Spacer(Modifier.width(6.dp))
            Text("Open Live Notification settings", color = Cyan)
        }

        if (duplicateGroupCount > 0) {
            HorizontalDivider(color = SubtleBorder)
            Text("Duplicate Tasks", style = MaterialTheme.typography.labelLarge, color = Cyan)
            Text(
                "$duplicateGroupCount task ${if (duplicateGroupCount == 1) "name has" else "names have"} duplicate database entries.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted
            )
            FilledTonalButton(
                onClick = onOpenUnifyDuplicates,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = TealSurface,
                    contentColor = Cyan
                )
            ) {
                Icon(Icons.AutoMirrored.Rounded.CallMerge, null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("Review & Unify Duplicates")
            }
        }
    }
}

@Composable
fun CsvExportDialog(
    resolvedSessions: List<ResolvedSession>,
    availableTasks: List<Pair<String, String>>,
    today: LocalDate,
    onDismiss: () -> Unit,
    onConfirmExport: (CsvExportOptions) -> Unit
) {
    val context = LocalContext.current
    var startDate by remember { mutableStateOf(today.withDayOfMonth(1)) }
    var endDate by remember { mutableStateOf(today) }
    var selectedTasks by remember { mutableStateOf(setOf<String>()) }
    var calendarMode by remember { mutableStateOf(CsvDateCalendar.Both) }

    val previewSessions = remember(resolvedSessions, startDate, endDate, selectedTasks) {
        resolvedSessions.filter { s ->
            !s.workDay.isBefore(startDate) &&
                !s.workDay.isAfter(endDate) &&
                (selectedTasks.isEmpty() || s.normalizedTaskName in selectedTasks)
        }
    }
    val previewHours = remember(previewSessions) {
        formatHours(previewSessions.sumOf { it.durationMs })
    }
    val previewTaskCount = remember(previewSessions) {
        previewSessions.map { it.normalizedTaskName }.distinct().size
    }

    TTModalCard(
        title = "Export CSV Report",
        subtitle = "Grouped by task with descriptions & subtotals",
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = Muted) }
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = !endDate.isBefore(startDate),
                shape = RoundedCornerShape(12.dp),
                onClick = {
                    onConfirmExport(
                        CsvExportOptions(
                            startDate = startDate,
                            endDate = endDate,
                            selectedNormalizedTasks = selectedTasks,
                            dateCalendar = calendarMode
                        )
                    )
                }
            ) { Text("Export CSV") }
        }
    ) {
        Text("Calendar Format", style = MaterialTheme.typography.labelLarge, color = Cyan)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CsvDateCalendar.entries.forEach { m ->
                FilterChip(
                    selected = calendarMode == m,
                    onClick = { calendarMode = m },
                    label = { Text(m.label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Text("Date Range", style = MaterialTheme.typography.labelLarge, color = Cyan)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AssistChip(
                onClick = { startDate = today.withDayOfMonth(1); endDate = today },
                label = { Text("This month") }
            )
            AssistChip(
                onClick = {
                    val lastMonth = YearMonth.from(today).minusMonths(1)
                    startDate = lastMonth.atDay(1)
                    endDate = lastMonth.atEndOfMonth()
                },
                label = { Text("Last month") }
            )
            AssistChip(
                onClick = { startDate = today.minusDays(29); endDate = today },
                label = { Text("Last 30d") }
            )
            AssistChip(
                onClick = {
                    startDate = resolvedSessions.minOfOrNull { it.workDay } ?: today.withDayOfMonth(1)
                    endDate = resolvedSessions.maxOfOrNull { it.workDay } ?: today
                },
                label = { Text("All time") }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Raised,
                border = BorderStroke(1.dp, SubtleBorder),
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        openDatePicker(context, startDate) { picked ->
                            startDate = picked
                            if (endDate.isBefore(picked)) endDate = picked
                        }
                    }
            ) {
                Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Start", style = MaterialTheme.typography.labelSmall, color = Muted)
                    Text(
                        if (calendarMode == CsvDateCalendar.Shamsi) JalaliCalendar.formatNumeric(startDate)
                        else startDate.toString(),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = SoftWhite
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Raised,
                border = BorderStroke(1.dp, SubtleBorder),
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        openDatePicker(context, endDate) { picked ->
                            endDate = picked
                            if (startDate.isAfter(picked)) startDate = picked
                        }
                    }
            ) {
                Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("End", style = MaterialTheme.typography.labelSmall, color = Muted)
                    Text(
                        if (calendarMode == CsvDateCalendar.Shamsi) JalaliCalendar.formatNumeric(endDate)
                        else endDate.toString(),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = SoftWhite
                    )
                }
            }
        }

        Text("Filter by Task / Job", style = MaterialTheme.typography.labelLarge, color = Cyan)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = selectedTasks.isEmpty(),
                onClick = { selectedTasks = emptySet() },
                label = { Text("All jobs") }
            )
            availableTasks.forEach { (norm, label) ->
                val isPicked = norm in selectedTasks
                FilterChip(
                    selected = isPicked,
                    onClick = {
                        selectedTasks = if (isPicked) selectedTasks - norm else selectedTasks + norm
                    },
                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = TealSurface,
            border = BorderStroke(1.dp, Cyan.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    "${previewSessions.size} sessions · $previewHours across $previewTaskCount ${if (previewTaskCount == 1) "job" else "jobs"}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = SoftWhite
                )
                Text(
                    when (calendarMode) {
                        CsvDateCalendar.Gregorian -> "Gregorian dates ($startDate → $endDate)"
                        CsvDateCalendar.Shamsi -> "Shamsi dates (${JalaliCalendar.formatNumeric(startDate)} → ${JalaliCalendar.formatNumeric(endDate)})"
                        CsvDateCalendar.Both -> "Both Gregorian & Shamsi columns included"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted
                )
            }
        }
    }
}
