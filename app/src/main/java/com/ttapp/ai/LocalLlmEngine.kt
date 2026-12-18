package com.ttapp.ai

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

enum class AnalysisBriefMode(val key: String, val label: String, val instruction: String) {
    DAILY_BRIEF(
        key = "daily_brief",
        label = "Daily Brief",
        instruction = "Output exactly 3 concise bullet points in this exact format:\n" +
            "- **Next Best Focus:** Pick the #1 task from BEST NEXT TASK RIGHT NOW, state its sprint duration, and explain why it fits the current time block.\n" +
            "- **Focus Strategy:** Give one concrete tactic based on the user's median focus block and peak focus window.\n" +
            "- **Routine Alert:** Mention the top neglected routine (always keeping its real usual time block—never suggest an evening/night task for morning) or the late-night percentage."
    ),
    FOCUS_AUDIT(
        key = "focus_audit",
        label = "Focus Audit",
        instruction = "Output exactly 3 concise bullet points in this exact format:\n" +
            "- **Peak Window:** State the user's exact peak focus window and which top job fits it best.\n" +
            "- **Block Length:** Evaluate the median focus block and suggest a concrete uninterrupted sprint duration.\n" +
            "- **Interruptions:** Address the highest pause/interval rate task with one practical deep-work habit (never invent app features)."
    ),
    HABIT_REVIEW(
        key = "habit_review",
        label = "Habit Review",
        instruction = "Output exactly 3 concise bullet points in this exact format:\n" +
            "- **Strongest Habit:** Name the most consistent job with its real session count, median duration, and usual time block.\n" +
            "- **Blind Spot:** Call out a neglected routine or late-night imbalance using exact numbers from the data.\n" +
            "- **Schedule Adjustment:** Suggest one realistic tweak that respects each task's usual time block and workflow transitions."
    )
}

data class LocalModelInfo(
    val file: File,
    val name: String,
    val sizeMb: Long
)

data class CachedBrief(
    val text: String,
    val backendLabel: String,
    val modelName: String
)

/**
 * 100% on-device LLM analysis engine backed by Google LiteRT-LM (.litertlm).
 * Supports GPU acceleration on Snapdragon/Adreno with automatic CPU fallback
 * if GPU init fails or returns empty output.
 */
object LocalLlmEngine {
    const val DEFAULT_MODEL_FILENAME = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm"
    private const val TAG = "TTAppAI"
    private const val MIN_VALID_BYTES = 50L * 1024L * 1024L // 50 MB sanity floor
    private const val PREFS_NAME = "ttapp_ai_briefs"
    private const val LEGACY_EMPTY_MARKER = "Not enough pattern signal yet"

    private val lock = Mutex()
    private var engine: Engine? = null
    private var loadedPath: String? = null
    private var activeBackendLabel: String = "CPU"
    private var forceCpuFallback: Boolean = false

    fun modelsDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "models").apply { mkdirs() }
    }

    fun findInstalledModel(context: Context): LocalModelInfo? {
        val dir = modelsDir(context)
        val candidates = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) && it.length() >= MIN_VALID_BYTES }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        val chosen = candidates.firstOrNull() ?: return null
        return LocalModelInfo(
            file = chosen,
            name = chosen.name,
            sizeMb = chosen.length() / (1024L * 1024L)
        )
    }

    fun getCachedBrief(context: Context, day: LocalDate, mode: AnalysisBriefMode): CachedBrief? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prefix = "${day}_${mode.key}"
        val text = prefs.getString("${prefix}_text", null)?.takeIf {
            it.isNotBlank() && !it.startsWith(LEGACY_EMPTY_MARKER)
        } ?: return null
        val backend = prefs.getString("${prefix}_backend", "On-Device") ?: "On-Device"
        val model = prefs.getString("${prefix}_model", "Local LLM") ?: "Local LLM"
        return CachedBrief(text = text, backendLabel = backend, modelName = model)
    }

    private fun saveCachedBrief(context: Context, day: LocalDate, mode: AnalysisBriefMode, brief: CachedBrief) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prefix = "${day}_${mode.key}"
        prefs.edit()
            .putString("${prefix}_text", brief.text)
            .putString("${prefix}_backend", brief.backendLabel)
            .putString("${prefix}_model", brief.modelName)
            .apply()
    }

    suspend fun importModel(context: Context, sourceUri: Uri, fileName: String = DEFAULT_MODEL_FILENAME): LocalModelInfo =
        withContext(Dispatchers.IO) {
            val safeName = fileName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .ifBlank { DEFAULT_MODEL_FILENAME }
                .let { if (it.endsWith(".litertlm", true)) it else "$it.litertlm" }
            val dest = File(modelsDir(context), safeName)
            val tmp = File(modelsDir(context), "$safeName.tmp")
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output, bufferSize = 256 * 1024) }
            } ?: error("Could not read selected model file")
            if (tmp.length() < MIN_VALID_BYTES) {
                tmp.delete()
                error("Selected file is too small to be a valid .litertlm model")
            }
            if (dest.exists()) dest.delete()
            check(tmp.renameTo(dest)) { "Could not save model file" }
            forceCpuFallback = false
            unload()
            LocalModelInfo(dest, dest.name, dest.length() / (1024L * 1024L))
        }

    suspend fun unload() = withContext(Dispatchers.IO) {
        lock.withLock {
            closeCurrentLocked()
        }
    }

    private fun closeCurrentLocked() {
        val existing = engine
        engine = null
        loadedPath = null
        if (existing != null) {
            try {
                existing.close()
            } catch (_: Exception) {
                // Never propagate close errors
            }
        }
    }

    private fun initEngineLocked(context: Context, model: LocalModelInfo, preferGpu: Boolean): Engine {
        closeCurrentLocked()
        Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
        val cacheDir = context.cacheDir.absolutePath

        if (preferGpu) {
            val gpuAttempt = runCatching {
                val cfg = EngineConfig(
                    modelPath = model.file.absolutePath,
                    backend = Backend.GPU(),
                    maxNumTokens = 2048,
                    cacheDir = cacheDir
                )
                val e = Engine(cfg)
                e.initialize()
                e
            }
            val gpuEngine = gpuAttempt.getOrNull()
            if (gpuEngine != null) {
                activeBackendLabel = "GPU"
                engine = gpuEngine
                loadedPath = model.file.absolutePath
                return gpuEngine
            } else {
                Log.w(TAG, "GPU init failed, falling back to CPU", gpuAttempt.exceptionOrNull())
            }
        }

        val cpuCfg = EngineConfig(
            modelPath = model.file.absolutePath,
            backend = Backend.CPU(),
            maxNumTokens = 2048,
            cacheDir = cacheDir
        )
        val cpuEngine = Engine(cpuCfg)
        cpuEngine.initialize()
        activeBackendLabel = "CPU"
        engine = cpuEngine
        loadedPath = model.file.absolutePath
        return cpuEngine
    }

    private fun ensureEngineLocked(context: Context, model: LocalModelInfo): Engine {
        val current = engine
        if (current != null && loadedPath == model.file.absolutePath) {
            return current
        }
        return initEngineLocked(context, model, preferGpu = !forceCpuFallback)
    }

    private fun runPromptOnce(eng: Engine, mode: AnalysisBriefMode, groundedStats: String): String {
        val systemPrompt =
            "You are TTApp's private on-device behavioral analyst. " +
                "STRICT RULES: " +
                "1) Never chat, greet, or ask questions. " +
                "2) Use ONLY task names, numbers, and time blocks present in the provided data. " +
                "3) NEVER contradict a task's usual time block (for example, never suggest an Evening or Late Night task for Morning). " +
                "4) NEVER invent app features, menus, or external tools, and never mistake a session note for an app name. " +
                "5) Use clean markdown bold with no extra spaces inside asterisks like **Label:**."

        val convConfig = ConversationConfig(
            systemInstruction = Contents.of(systemPrompt),
            samplerConfig = SamplerConfig(topK = 20, topP = 0.85, temperature = 0.2),
            extraContext = mapOf("enable_thinking" to false),
            maxOutputToken = 360,
            thinkingConfig = ThinkingConfig(enableThinking = false)
        )

        val userPrompt = buildString {
            appendLine(groundedStats.trim())
            appendLine()
            appendLine(mode.instruction)
        }

        val message = eng.createConversation(convConfig).use { conversation ->
            conversation.sendMessage(userPrompt)
        }

        val rawContent = message.toString()
        val channelFallback = if (rawContent.isBlank()) {
            message.channels.values.firstOrNull { it.isNotBlank() }.orEmpty()
        } else ""

        Log.d(
            TAG,
            "backend=$activeBackendLabel mode=${mode.key} contentLen=${rawContent.length} channels=${message.channels.keys}"
        )

        return normalizeBriefMarkdown(rawContent.ifBlank { channelFallback })
    }

    internal fun normalizeBriefMarkdown(raw: String): String {
        val boldPairRegex = Regex("\\*\\*([^*\\n]+?)\\*\\*")
        return raw
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE), "")
            // Normalize numbered or asterisk bullets into clean "- " lines, then trim sloppy "** x **" bold spans safely per-pair.
            .lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n") { line ->
                val bulletNormalized = when {
                    line.startsWith("* ") -> "- " + line.removePrefix("* ").trimStart()
                    line.startsWith("• ") -> "- " + line.removePrefix("• ").trimStart()
                    Regex("^\\d+[.)]\\s+").containsMatchIn(line) ->
                        "- " + line.replaceFirst(Regex("^\\d+[.)]\\s+"), "")
                    else -> line
                }
                boldPairRegex.replace(bulletNormalized) { m ->
                    val inner = m.groupValues[1].trim()
                    if (inner.isEmpty()) "" else "**$inner**"
                }
            }
            .trim()
    }

    suspend fun generateBrief(
        context: Context,
        day: LocalDate,
        mode: AnalysisBriefMode,
        groundedStats: String
    ): CachedBrief = withContext(Dispatchers.IO) {
        val model = findInstalledModel(context)
            ?: error("No .litertlm model found. Push or import $DEFAULT_MODEL_FILENAME first.")

        lock.withLock {
            val eng = ensureEngineLocked(context, model)
            var cleaned = runPromptOnce(eng, mode, groundedStats)

            // If GPU returned empty/EOS (e.g. driver quirk with dynamic INT4 ops), automatically retry on CPU.
            if (cleaned.isBlank() && activeBackendLabel == "GPU") {
                Log.w(TAG, "GPU returned empty output for ${model.name}; switching to CPU backend and retrying.")
                forceCpuFallback = true
                val cpuEng = initEngineLocked(context, model, preferGpu = false)
                cleaned = runPromptOnce(cpuEng, mode, groundedStats)
            }

            if (cleaned.isBlank()) {
                error("Model produced an empty response on $activeBackendLabel. Try swapping to Qwen3-0.6B.litertlm (INT8).")
            }

            val brief = CachedBrief(
                text = cleaned,
                backendLabel = activeBackendLabel,
                modelName = model.name
            )
            saveCachedBrief(context, day, mode, brief)
            brief
        }
    }
}
