package com.ttapp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.ttapp.ai.*
import com.ttapp.data.TrackerRepository
import com.ttapp.domain.WorkdayPolicy
import com.ttapp.domain.normalizeTaskName
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.Locale

@Composable
fun AiCoachScreen(
    repo: TrackerRepository,
    onBack: () -> Unit,
    onStartRecommendedTask: (title: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }

    val tasks by repo.dao.tasks().collectAsState(initial = emptyList())
    val sessions by repo.sessions.collectAsState(initial = emptyList())
    val intervals by repo.intervals.collectAsState(initial = emptyList())
    val activeTrackers by repo.activeTrackers.collectAsState(initial = emptyList())
    val policy by repo.workdayPolicy.collectAsState(initial = WorkdayPolicy())
    val today = remember(repo, zone, policy) { repo.currentWorkday(zone, policy) }

    val tasksById = remember(tasks) { tasks.associateBy { it.id } }
    val activeNormalized = remember(activeTrackers, tasksById) {
        activeTrackers.mapNotNull { tr -> tasksById[tr.taskId]?.title?.let(::normalizeTaskName) }.toSet()
    }

    val report = remember(tasks, sessions, intervals, zone, policy, activeNormalized, repo.minSessionDurationMs) {
        PatternEngine.analyze(
            tasks = tasks,
            sessions = sessions,
            intervals = intervals,
            zone = zone,
            policy = policy,
            activeNormalizedTasks = activeNormalized,
            minSessionDurationMs = repo.minSessionDurationMs
        )
    }

    val recentDescriptions = remember(sessions, tasksById) {
        sessions
            .sortedByDescending { it.endedAt ?: it.startedAt }
            .mapNotNull { s ->
                val note = s.notes.trim()
                if (note.isBlank()) null
                else "${tasksById[s.taskId]?.title ?: "Task"}: $note"
            }
            .take(5)
    }

    var modelInfo by remember { mutableStateOf(LocalLlmEngine.findInstalledModel(context)) }
    var selectedMode by remember { mutableStateOf(AnalysisBriefMode.DAILY_BRIEF) }
    var cachedBrief by remember(today, selectedMode) {
        mutableStateOf(LocalLlmEngine.getCachedBrief(context, today, selectedMode))
    }
    var llmBusy by remember { mutableStateOf(false) }
    var llmStatus by remember { mutableStateOf("") }

    val modelPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            llmBusy = true
            llmStatus = "Importing local .litertlm model…"
            scope.launch {
                try {
                    val imported = LocalLlmEngine.importModel(context, uri)
                    modelInfo = imported
                    llmStatus = "Loaded ${imported.name} (${imported.sizeMb} MB)"
                } catch (e: Exception) {
                    llmStatus = "Import failed: ${e.message}"
                } finally {
                    llmBusy = false
                }
            }
        }
    }

    fun runAnalysis(mode: AnalysisBriefMode) {
        if (llmBusy) return
        llmBusy = true
        llmStatus = "Analyzing your patterns locally…"
        scope.launch {
            try {
                val nowMs = System.currentTimeMillis()
                val freshReport = PatternEngine.analyze(
                    tasks = tasks,
                    sessions = sessions,
                    intervals = intervals,
                    zone = zone,
                    nowMs = nowMs,
                    policy = policy,
                    activeNormalizedTasks = activeNormalized,
                    minSessionDurationMs = repo.minSessionDurationMs
                )
                val grounded = PatternEngine.buildLlmContext(freshReport, recentDescriptions, zone, nowMs)
                val brief = LocalLlmEngine.generateBrief(context, today, mode, grounded)
                cachedBrief = brief
                llmStatus = "Offline · ${brief.backendLabel} · ${brief.modelName}"
            } catch (e: Exception) {
                llmStatus = "Analysis error: ${e.message}"
            } finally {
                llmBusy = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Home", tint = Cyan)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "Local AI Insights",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = SoftWhite
                )
                Text(
                    "100% on-device · ${report.totalSessionsAnalyzed} sessions learned",
                    style = MaterialTheme.typography.labelSmall,
                    color = Cyan
                )
            }
            IconButton(onClick = { modelInfo = LocalLlmEngine.findInstalledModel(context) }) {
                Icon(Icons.Rounded.Refresh, "Refresh model status", tint = Muted)
            }
        }

        Spacer(Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 20.dp)
        ) {
            // 1. Learned Rhythm Snapshot
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Graphite,
                    border = BorderStroke(1.dp, Cyan.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        CoachStat("Peak window", report.peakHourLabel, highlight = true, Modifier.weight(1.2f))
                        CoachStat("Focus block", "${report.medianFocusMinutes}m", highlight = false, Modifier.weight(0.9f))
                        CoachStat("After 22:00", "${report.lateNightPercent}%", highlight = false, Modifier.weight(0.9f))
                    }
                }
            }

            // 2. 1-Tap On-Device LLM Analysis Brief (LiteRT-LM, zero chat UI)
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Graphite,
                    border = BorderStroke(1.dp, Cyan.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.AutoAwesome, null, tint = Cyan, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "On-Device AI Brief",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SoftWhite
                                )
                                Text(
                                    modelInfo?.let { "${it.name} (${it.sizeMb} MB)" }
                                        ?: "No .litertlm model installed",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (modelInfo != null) Cyan else Amber,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = { modelPicker.launch(arrayOf("*/*")) },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                border = BorderStroke(1.dp, SubtleBorder)
                            ) {
                                Text(
                                    if (modelInfo == null) "Import" else "Swap",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SoftWhite
                                )
                            }
                        }

                        if (modelInfo == null) {
                            Text(
                                "Install Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm (~328 MB) or Gemma 3 1B (.litertlm) via ADB or \"Import\" to generate private daily briefs and focus audits offline.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AnalysisBriefMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = selectedMode == mode,
                                        onClick = { selectedMode = mode },
                                        enabled = !llmBusy,
                                        label = {
                                            Text(
                                                mode.label,
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1
                                            )
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            Button(
                                onClick = { runAnalysis(selectedMode) },
                                enabled = !llmBusy,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (llmBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = Carbon
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Analyzing locally…")
                                } else {
                                    Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (cachedBrief == null) "Generate ${selectedMode.label}"
                                        else "Refresh ${selectedMode.label}"
                                    )
                                }
                            }
                        }

                        if (llmStatus.isNotBlank()) {
                            Text(llmStatus, style = MaterialTheme.typography.labelSmall, color = Muted)
                        }

                        AnimatedVisibility(visible = cachedBrief != null) {
                            cachedBrief?.let { brief ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Raised,
                                    border = BorderStroke(1.dp, SubtleBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        val accent = Cyan
                                        val textColor = SoftWhite
                                        val formatted = remember(brief.text, accent, textColor) {
                                            formatBriefMarkdown(brief.text, accent, textColor)
                                        }
                                        Text(
                                            text = formatted,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = textColor
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            "Generated offline · ${brief.backendLabel} · ${brief.modelName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Muted
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. What To Do Next (Instant Statistical ML Recommendations)
            item {
                Text(
                    "Suggested next for ${report.currentBlock.label.substringBefore(" (")}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = SoftWhite
                )
            }

            if (report.recommendations.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Graphite,
                        border = BorderStroke(1.dp, SubtleBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Track a few sessions to unlock personalized next-task recommendations.",
                            color = Muted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else {
                items(report.recommendations, key = { "rec-${it.normalizedName}" }) { rec ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Graphite,
                        border = BorderStroke(1.dp, Cyan.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        rec.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SoftWhite,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = TealSurface
                                    ) {
                                        Text(
                                            "${rec.confidencePercent}% match",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Cyan,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "${rec.reason} · ~${rec.suggestedBlockMinutes}m sprint",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            FilledTonalButton(
                                onClick = { onStartRecommendedTask(rec.title) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = TealSurface,
                                    contentColor = Cyan
                                )
                            ) {
                                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("Start", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // 4. Learned Pattern Cards
            item {
                Spacer(Modifier.height(2.dp))
                Text(
                    "Learned patterns & focus tips",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = SoftWhite
                )
            }
            items(report.insights, key = { "ins-${it.tag}-${it.title}" }) { card ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Graphite,
                    border = BorderStroke(1.dp, SubtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(card.tag.uppercase(Locale.US), style = MaterialTheme.typography.labelSmall, color = Cyan)
                        Spacer(Modifier.height(3.dp))
                        Text(card.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = SoftWhite)
                        Spacer(Modifier.height(4.dp))
                        Text(card.detail, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }

            // 5. Common Task Transitions (Markov chain)
            if (report.transitions.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Your natural workflow transitions",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = SoftWhite
                    )
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Graphite,
                        border = BorderStroke(1.dp, SubtleBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            report.transitions.forEach { t ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "${t.fromTitle}  →  ${t.toTitle}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = SoftWhite,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${t.probabilityPercent}% (${t.count}x)",
                                        style = MaterialTheme.typography.labelMedium,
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

@Composable
private fun CoachStat(label: String, value: String, highlight: Boolean, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Muted)
        Spacer(Modifier.height(3.dp))
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (highlight) Cyan else SoftWhite,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private val BOLD_SPAN_REGEX = Regex("\\*\\*(.+?)\\*\\*")

/** Parses lightweight markdown (**bold**, bullets) into a cleanly styled AnnotatedString. */
private fun formatBriefMarkdown(raw: String, accentColor: Color, bodyColor: Color): AnnotatedString {
    val lines = raw.lines().map { it.trim() }.filter { it.isNotBlank() }
    return buildAnnotatedString {
        lines.forEachIndexed { idx, originalLine ->
            if (idx > 0) append("\n\n")
            val isBullet = originalLine.startsWith("- ") || originalLine.startsWith("* ") || originalLine.startsWith("• ")
            val line = when {
                originalLine.startsWith("- ") -> originalLine.removePrefix("- ").trimStart()
                originalLine.startsWith("* ") -> originalLine.removePrefix("* ").trimStart()
                originalLine.startsWith("• ") -> originalLine.removePrefix("• ").trimStart()
                else -> originalLine
            }
            if (isBullet) {
                withStyle(SpanStyle(color = accentColor, fontWeight = FontWeight.Bold)) {
                    append("• ")
                }
            }
            var cursor = 0
            for (match in BOLD_SPAN_REGEX.findAll(line)) {
                if (match.range.first > cursor) {
                    withStyle(SpanStyle(color = bodyColor)) {
                        append(line.substring(cursor, match.range.first))
                    }
                }
                val boldText = match.groupValues[1].trim()
                val isLeadingLabel = match.range.first == 0 || boldText.endsWith(":")
                withStyle(
                    SpanStyle(
                        color = if (isLeadingLabel) accentColor else bodyColor,
                        fontWeight = FontWeight.Bold
                    )
                ) {
                    append(boldText)
                }
                cursor = match.range.last + 1
            }
            if (cursor < line.length) {
                withStyle(SpanStyle(color = bodyColor)) {
                    append(line.substring(cursor))
                }
            }
        }
    }
}
