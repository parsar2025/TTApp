package com.ttapp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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

    val recentDescriptions = remember(sessions) {
        sessions
            .sortedByDescending { it.endedAt ?: it.startedAt }
            .map { it.notes.trim() }
            .filter { it.isNotBlank() }
            .take(5)
    }

    var modelInfo by remember { mutableStateOf(LocalLlmEngine.findInstalledModel(context)) }
    var question by remember { mutableStateOf("") }
    var llmResponse by remember { mutableStateOf<String?>(null) }
    var llmBusy by remember { mutableStateOf(false) }
    var llmStatus by remember { mutableStateOf("") }

    val modelPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            llmBusy = true
            llmStatus = "Importing local model…"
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

    fun askLocalCoach(promptText: String) {
        if (promptText.isBlank() || llmBusy) return
        llmBusy = true
        llmStatus = "Thinking on-device…"
        llmResponse = null
        scope.launch {
            try {
                val grounded = PatternEngine.buildLlmContext(report, recentDescriptions)
                val answer = LocalLlmEngine.generateAdvice(context, grounded, promptText)
                llmResponse = answer
                llmStatus = "100% offline · ${modelInfo?.name ?: "Local LLM"}"
            } catch (e: Exception) {
                llmStatus = "Local AI error: ${e.message}"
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
                    "Local AI Coach",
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
            // 1. Snapshot Summary Card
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

            // 2. What To Do Next (Ranked ML Recommendations)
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

            // 3. Learned Personal Insights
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

            // 4. Common Task Transitions (Markov chain)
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

            // 5. On-Device LLM Coach (MediaPipe / Qwen2.5-0.5B)
            item {
                Spacer(Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Graphite,
                    border = BorderStroke(1.dp, Cyan.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.AutoAwesome, null, tint = Cyan, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "On-Device AI Assistant",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SoftWhite
                                )
                                Text(
                                    modelInfo?.let { "Ready · ${it.name} (${it.sizeMb} MB)" }
                                        ?: "No .task model loaded yet",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (modelInfo != null) Cyan else Amber
                                )
                            }
                            OutlinedButton(
                                onClick = { modelPicker.launch(arrayOf("*/*")) },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                border = BorderStroke(1.dp, SubtleBorder)
                            ) {
                                Text(if (modelInfo == null) "Import .task" else "Change", style = MaterialTheme.typography.labelSmall, color = SoftWhite)
                            }
                        }

                        if (modelInfo == null) {
                            Text(
                                "Push qwen2.5-0.5b-instruct.task via ADB or tap \"Import .task\" to run private Q&A coaching completely offline on your phone.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted
                            )
                        } else {
                            val quickPrompts = listOf(
                                "What should I focus on next?",
                                "How can I improve my focus?",
                                "Summarize my habits & blind spots"
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                quickPrompts.forEach { qp ->
                                    AssistChip(
                                        onClick = {
                                            question = qp
                                            askLocalCoach(qp)
                                        },
                                        enabled = !llmBusy,
                                        label = { Text(qp, style = MaterialTheme.typography.labelSmall) },
                                        border = BorderStroke(1.dp, Cyan.copy(alpha = 0.35f))
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = question,
                                    onValueChange = { question = it },
                                    placeholder = { Text("Ask your local coach…", color = Muted) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { askLocalCoach(question) },
                                    enabled = question.isNotBlank() && !llmBusy
                                ) {
                                    if (llmBusy) {
                                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Cyan)
                                    } else {
                                        Icon(Icons.AutoMirrored.Rounded.Send, "Ask", tint = Cyan)
                                    }
                                }
                            }
                        }

                        if (llmStatus.isNotBlank()) {
                            Text(llmStatus, style = MaterialTheme.typography.labelSmall, color = Muted)
                        }

                        AnimatedVisibility(visible = !llmResponse.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Raised,
                                border = BorderStroke(1.dp, SubtleBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    llmResponse.orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = SoftWhite,
                                    modifier = Modifier.padding(12.dp)
                                )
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
