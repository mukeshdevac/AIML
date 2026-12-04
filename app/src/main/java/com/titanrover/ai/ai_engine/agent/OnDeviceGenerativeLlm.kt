package com.titanrover.ai.ai_engine.agent

import android.content.Context
import android.util.Log
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.ProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

sealed class LocalLlmStatus {
    data object NotDownloaded : LocalLlmStatus()
    data class Downloading(val progressPct: Int, val downloadedMb: Int, val totalMb: Int) : LocalLlmStatus()
    data object Loading : LocalLlmStatus()
    data object Ready : LocalLlmStatus()
    data class Error(val message: String) : LocalLlmStatus()
}

/**
 * On-Device Generative LLM Engine (MediaPipe LlmInference + Qwen2.5-0.5B-Instruct q8 .task).
 * Runs 100% locally on Android with zero cloud API calls or rate limits.
 */
class OnDeviceGenerativeLlm(private val context: Context) {

    companion object {
        private const val TAG = "TitanLocalLlm"
        const val MODEL_NAME = "EON SmolLM2-135M (Custom q8)"
        const val MODEL_FILE_NAME = "eon_smollm2_135m_q8.task"
        const val MODEL_URL =
            "https://huggingface.co/litert-community/SmolLM-135M-Instruct/resolve/main/SmolLM-135M-Instruct_multi-prefill-seq_q8_ekv1280.task"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadMutex = Mutex()
    private val genMutex = Mutex()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val modelDir: File by lazy { File(context.filesDir, "llm").apply { mkdirs() } }
    private val modelFile: File by lazy { File(modelDir, MODEL_FILE_NAME) }

    private var llmInference: LlmInference? = null

    private val _status = MutableStateFlow<LocalLlmStatus>(LocalLlmStatus.Loading)
    val status: StateFlow<LocalLlmStatus> = _status.asStateFlow()

    private fun hasBundledAsset(): Boolean {
        return runCatching {
            context.assets.list("models")?.contains(MODEL_FILE_NAME) == true
        }.getOrDefault(false)
    }

    private fun stagedTmpFile(): File = File("/data/local/tmp/$MODEL_FILE_NAME")

    private fun hasStagedTmpFile(): Boolean {
        val f = stagedTmpFile()
        return f.exists() && f.length() > 50_000_000L
    }

    val isModelDownloaded: Boolean
        get() = (modelFile.exists() && modelFile.length() > 50_000_000L) || hasStagedTmpFile() || hasBundledAsset()

    val isReady: Boolean
        get() = _status.value is LocalLlmStatus.Ready && llmInference != null

    @Volatile
    var lastGenError: String? = null
        private set

    init {
        if (isModelDownloaded) {
            scope.launch { ensureLoaded() }
        } else {
            _status.value = LocalLlmStatus.NotDownloaded
        }
    }

    fun startDownload() {
        if (_status.value is LocalLlmStatus.Downloading || _status.value is LocalLlmStatus.Loading) return
        scope.launch {
            downloadModelInternal()
        }
    }

    private suspend fun downloadModelInternal() = withContext(Dispatchers.IO) {
        try {
            _status.value = LocalLlmStatus.Downloading(0, 0, 0)
            val tmpFile = File(modelDir, "$MODEL_FILE_NAME.tmp")
            if (tmpFile.exists()) tmpFile.delete()

            val req = Request.Builder().url(MODEL_URL).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    _status.value = LocalLlmStatus.Error("Download HTTP ${resp.code}")
                    return@withContext
                }
                val body = resp.body ?: run {
                    _status.value = LocalLlmStatus.Error("Empty response body")
                    return@withContext
                }
                val totalBytes = body.contentLength()
                val totalMb = if (totalBytes > 0) (totalBytes / (1024 * 1024)).toInt() else 140
                var downloaded = 0L
                val buf = ByteArray(64 * 1024)
                var lastPct = -1

                body.byteStream().use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            val pct = if (totalBytes > 0) ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 99) else 0
                            if (pct != lastPct) {
                                lastPct = pct
                                _status.value = LocalLlmStatus.Downloading(
                                    progressPct = pct,
                                    downloadedMb = (downloaded / (1024 * 1024)).toInt(),
                                    totalMb = totalMb
                                )
                            }
                        }
                    }
                }
            }

            if (modelFile.exists()) modelFile.delete()
            if (!tmpFile.renameTo(modelFile)) {
                _status.value = LocalLlmStatus.Error("Failed to save model file")
                return@withContext
            }
            ensureLoaded()
        } catch (e: Exception) {
            Log.e(TAG, "Download error", e)
            _status.value = LocalLlmStatus.Error(e.message ?: "Download failed")
        }
    }

    suspend fun ensureLoaded(): Boolean = loadMutex.withLock {
        if (llmInference != null) {
            _status.value = LocalLlmStatus.Ready
            return true
        }
        return withContext(Dispatchers.IO) {
            try {
                _status.value = LocalLlmStatus.Loading
                if (!modelFile.exists() || modelFile.length() <= 50_000_000L) {
                    val tmp = File(modelDir, "$MODEL_FILE_NAME.tmp")
                    if (tmp.exists()) tmp.delete()
                    when {
                        hasStagedTmpFile() -> {
                            stagedTmpFile().inputStream().use { input ->
                                FileOutputStream(tmp).use { output ->
                                    input.copyTo(output, bufferSize = 64 * 1024)
                                }
                            }
                        }
                        hasBundledAsset() -> {
                            context.assets.open("models/$MODEL_FILE_NAME").use { input ->
                                FileOutputStream(tmp).use { output ->
                                    input.copyTo(output, bufferSize = 64 * 1024)
                                }
                            }
                        }
                        else -> {
                            _status.value = LocalLlmStatus.NotDownloaded
                            return@withContext false
                        }
                    }
                    if (modelFile.exists()) modelFile.delete()
                    tmp.renameTo(modelFile)
                }
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelFile.absolutePath)
                    .setPreferredBackend(LlmInference.Backend.CPU)
                    .setMaxTokens(512)
                    .setMaxTopK(1)
                    .build()
                llmInference = LlmInference.createFromOptions(context, options)
                _status.value = LocalLlmStatus.Ready
                Log.i(TAG, "Loaded on-device generative LLM: $MODEL_FILE_NAME")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load on-device LLM", t)
                _status.value = LocalLlmStatus.Error(t.message ?: "Load error")
                false
            }
        }
    }

    suspend fun generate(prompt: String, stopOnBalancedJson: Boolean = true): String? = genMutex.withLock {
        lastGenError = null
        val engine = llmInference ?: run {
            if (!ensureLoaded()) {
                lastGenError = (_status.value as? LocalLlmStatus.Error)?.message ?: "Model not loaded"
                return null
            }
            llmInference ?: return null
        }
        return withContext(Dispatchers.IO) {
            for (attempt in 1..4) {
                try {
                    val t0 = System.currentTimeMillis()
                    val raw = engine.generateResponse(prompt)
                    val out = raw
                        ?.substringBefore("<|im_end|>")
                        ?.substringBefore("<|im_start|>")
                        ?.substringBefore("<|endoftext|>")
                        ?.trim()
                    if (out.isNullOrBlank()) {
                        lastGenError = "Empty response after ${System.currentTimeMillis() - t0}ms"
                    }
                    Log.i(TAG, "Generated in ${System.currentTimeMillis() - t0}ms: ${out?.take(120)}")
                    return@withContext out
                } catch (t: Throwable) {
                    val msg = t.message ?: t.javaClass.simpleName
                    if (msg.contains("still processing", ignoreCase = true) && attempt < 4) {
                        Log.w(TAG, "Previous invocation still processing, waiting (attempt $attempt)...")
                        kotlinx.coroutines.delay(700L)
                        continue
                    }
                    Log.e(TAG, "Inference error", t)
                    lastGenError = msg
                    return@withContext null
                }
            }
            null
        }
    }

    private fun hasCompleteJsonObject(text: String): Boolean {
        val start = text.indexOf('{')
        if (start < 0) return false
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until text.length) {
            val ch = text[i]
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inString) {
                escape = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '{') depth++
                else if (ch == '}') {
                    depth--
                    if (depth == 0) return true
                }
            }
        }
        return false
    }

    fun close() {
        runCatching { llmInference?.close() }
        llmInference = null
    }
}
