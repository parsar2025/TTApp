package com.ttapp.ai

import android.content.Context
import android.net.Uri
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class LocalModelInfo(
    val file: File,
    val name: String,
    val sizeMb: Long
)

/**
 * 100% on-device LLM wrapper backed by MediaPipe Tasks GenAI (LiteRT).
 * Keeps model files outside the APK in app external storage so updates stay lightweight
 * and zero personal data ever leaves the phone.
 */
object LocalLlmEngine {
    const val DEFAULT_MODEL_FILENAME = "qwen2.5-0.5b-instruct.task"
    private const val MIN_VALID_BYTES = 50L * 1024L * 1024L // 50 MB sanity floor

    private val lock = Mutex()
    private var engine: LlmInference? = null
    private var loadedPath: String? = null

    fun modelsDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "models").apply { mkdirs() }
    }

    fun findInstalledModel(context: Context): LocalModelInfo? {
        val dir = modelsDir(context)
        val candidates = dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".task", ignoreCase = true) || it.name.endsWith(".bin", ignoreCase = true)) && it.length() >= MIN_VALID_BYTES }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        val chosen = candidates.firstOrNull() ?: return null
        return LocalModelInfo(
            file = chosen,
            name = chosen.name,
            sizeMb = chosen.length() / (1024L * 1024L)
        )
    }

    suspend fun importModel(context: Context, sourceUri: Uri, fileName: String = DEFAULT_MODEL_FILENAME): LocalModelInfo =
        withContext(Dispatchers.IO) {
            val safeName = fileName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .ifBlank { DEFAULT_MODEL_FILENAME }
                .let { if (it.endsWith(".task", true) || it.endsWith(".bin", true)) it else "$it.task" }
            val dest = File(modelsDir(context), safeName)
            val tmp = File(modelsDir(context), "$safeName.tmp")
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output, bufferSize = 256 * 1024) }
            } ?: error("Could not read selected model file")
            if (tmp.length() < MIN_VALID_BYTES) {
                tmp.delete()
                error("Selected file is too small to be a valid MediaPipe .task LLM model")
            }
            if (dest.exists()) dest.delete()
            check(tmp.renameTo(dest)) { "Could not save model file" }
            unload()
            LocalModelInfo(dest, dest.name, dest.length() / (1024L * 1024L))
        }

    suspend fun unload() = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                engine?.close()
            } catch (_: Exception) {
                // ignore close errors
            }
            engine = null
            loadedPath = null
        }
    }

    suspend fun generateAdvice(
        context: Context,
        groundedStats: String,
        userQuestion: String
    ): String = withContext(Dispatchers.IO) {
        val model = findInstalledModel(context)
            ?: error("No local .task model found. Push or import qwen2.5-0.5b-instruct.task first.")

        lock.withLock {
            if (engine == null || loadedPath != model.file.absolutePath) {
                try {
                    engine?.close()
                } catch (_: Exception) {
                }
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(model.file.absolutePath)
                    .setMaxTokens(512)
                    .setMaxTopK(40)
                    .build()
                engine = LlmInference.createFromOptions(context, options)
                loadedPath = model.file.absolutePath
            }

            val prompt = buildString {
                appendLine("<|im_start|>system")
                appendLine("You are TTApp's private on-device focus coach. Give concise, practical, encouraging advice in 3-5 short bullet points strictly grounded in the user's real stats below. Never invent tasks or numbers.")
                appendLine("<|im_end|>")
                appendLine("<|im_start|>user")
                appendLine(groundedStats.trim())
                appendLine()
                appendLine("Question: ${userQuestion.trim()}")
                appendLine("<|im_end|>")
                appendLine("<|im_start|>assistant")
            }

            val raw = engine!!.generateResponse(prompt).orEmpty()
            raw.replace("<|im_end|>", "").trim().ifBlank { "No response generated. Try asking a shorter question." }
        }
    }
}
