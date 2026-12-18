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
        instruction = "Produce exactly 3 concise bullet points labeled: " +
            "1) Next Best Focus (which job to start now and for how many minutes), " +
            "2) Focus Tip (one concrete tactic for this time block), " +
            "3) Routine Alert (any neglected job or late-night drift)."
    ),
    FOCUS_AUDIT(
        key = "focus_audit",
        label = "Focus Audit",
        instruction = "Analyze the user's focus block length, peak hours, and pause patterns. " +
            "Give exactly 3 concise, data-backed bullet points on how to deepen focus and reduce context-switching."
    ),
    HABIT_REVIEW(
        key = "habit_review",
        label = "Habit Review",
        instruction = "Review the user's top jobs, workflow transitions, and recent session notes. " +
            "Give exactly 3 concise bullet points highlighting their strongest habit, biggest blind spot, and one schedule adjustment."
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
                "Never chat, greet, or ask follow-up questions. " +
                "Output only concise, practical bullet points strictly grounded in the provided local stats. " +
                "Never invent tasks or numbers."

        val convConfig = ConversationConfig(
            systemInstruction = Contents.of(systemPrompt),
            samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.35),
            extraContext = mapOf("enable_thinking" to false),
            maxOutputToken = 384,
            thinkingConfig = ThinkingConfig(enableThinking = false)
        )

        val userPrompt = buildString {
            appendLine(groundedStats.trim())
            appendLine()
            appendLine("Task: ${mode.instruction}")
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

        return (rawContent.ifBlank { channelFallback })
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE), "")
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
