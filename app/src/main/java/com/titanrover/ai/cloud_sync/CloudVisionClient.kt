package com.titanrover.ai.cloud_sync

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class CloudApiProvider(val label: String, val defaultEndpoint: String) {
    HUGGING_FACE(
        "Hugging Face",
        "https://api-inference.huggingface.co/models/google/vit-base-patch16-224"
    ),
    GEMINI_VISION(
        "Gemini Vision",
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent"
    ),
    CUSTOM_REST(
        "Custom REST",
        "https://example.com/api/vision/keyframe"
    )
}

data class CloudApiConfig(
    val provider: CloudApiProvider = CloudApiProvider.HUGGING_FACE,
    val endpointUrl: String = CloudApiProvider.HUGGING_FACE.defaultEndpoint,
    val apiKey: String = "",
    val prompt: String = "What object or person is in front of the robot? Reply in 5 words."
)

data class CloudVisionResult(
    val timestampMs: Long,
    val summary: String,
    val success: Boolean
)

/**
 * Asynchronous cloud vision keyframe analyzer supporting Hugging Face Inference API,
 * Google Gemini Vision API, and Custom REST endpoints.
 * Runs strictly off-thread on Dispatchers.IO and degrades gracefully when offline.
 */
class CloudVisionClient(
    context: Context,
    private val networkMonitor: NetworkStateMonitor
) {
    private val prefs = context.getSharedPreferences("cloud_api_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<CloudApiConfig> = _config.asStateFlow()

    private val _lastResult = MutableStateFlow<CloudVisionResult?>(null)
    val lastResult: StateFlow<CloudVisionResult?> = _lastResult.asStateFlow()

    private val _isAnalyzing = MutableStateFlow(false)
    val isAnalyzing: StateFlow<Boolean> = _isAnalyzing.asStateFlow()

    fun updateConfig(newConfig: CloudApiConfig) {
        _config.value = newConfig
        prefs.edit()
            .putString("provider", newConfig.provider.name)
            .putString("endpoint", newConfig.endpointUrl)
            .putString("apiKey", newConfig.apiKey)
            .putString("prompt", newConfig.prompt)
            .apply()
    }

    fun analyzeKeyframe(jpegBytes: ByteArray?) {
        val cfg = _config.value
        if (jpegBytes == null) {
            _lastResult.value = CloudVisionResult(System.currentTimeMillis(), "No camera frame available", false)
            return
        }
        if (networkMonitor.status.value.quality == NetworkQuality.OFFLINE) {
            _lastResult.value = CloudVisionResult(
                System.currentTimeMillis(),
                "Offline: skipped cloud API (local AI active)",
                false
            )
            return
        }
        if (_isAnalyzing.value) return

        scope.launch {
            _isAnalyzing.value = true
            try {
                val req = buildRequest(cfg, jpegBytes)
                client.newCall(req).execute().use { resp ->
                    val rawBody = resp.body?.string().orEmpty()
                    val summary = if (resp.isSuccessful) {
                        parseResponseSummary(cfg.provider, rawBody)
                    } else {
                        "HTTP ${resp.code}: ${rawBody.take(160)}"
                    }
                    _lastResult.value = CloudVisionResult(System.currentTimeMillis(), summary, resp.isSuccessful)
                }
            } catch (e: Exception) {
                _lastResult.value = CloudVisionResult(
                    System.currentTimeMillis(),
                    "API error: ${e.message}",
                    false
                )
            } finally {
                _isAnalyzing.value = false
            }
        }
    }

    private fun buildRequest(cfg: CloudApiConfig, jpegBytes: ByteArray): Request {
        val url = cfg.endpointUrl.trim()
        val key = cfg.apiKey.trim()

        return when (cfg.provider) {
            CloudApiProvider.HUGGING_FACE -> {
                val body = jpegBytes.toRequestBody("image/jpeg".toMediaType())
                Request.Builder()
                    .url(url)
                    .apply { if (key.isNotEmpty()) addHeader("Authorization", "Bearer $key") }
                    .post(body)
                    .build()
            }
            CloudApiProvider.GEMINI_VISION -> {
                val finalUrl = if (key.isNotEmpty() && !url.contains("key=")) {
                    val sep = if (url.contains("?")) "&" else "?"
                    "$url${sep}key=$key"
                } else url
                val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                val payload = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("parts", JSONArray().apply {
                                put(JSONObject().put("text", cfg.prompt))
                                put(JSONObject().put("inline_data", JSONObject().apply {
                                    put("mime_type", "image/jpeg")
                                    put("data", b64)
                                }))
                            })
                        })
                    })
                }.toString()
                Request.Builder()
                    .url(finalUrl)
                    .post(payload.toRequestBody("application/json".toMediaType()))
                    .build()
            }
            CloudApiProvider.CUSTOM_REST -> {
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "image",
                        "keyframe.jpg",
                        jpegBytes.toRequestBody("image/jpeg".toMediaType())
                    )
                    .build()
                Request.Builder()
                    .url(url)
                    .apply { if (key.isNotEmpty()) addHeader("Authorization", "Bearer $key") }
                    .post(body)
                    .build()
            }
        }
    }

    private fun parseResponseSummary(provider: CloudApiProvider, rawBody: String): String {
        return try {
            when (provider) {
                CloudApiProvider.HUGGING_FACE -> {
                    val arr = JSONArray(rawBody)
                    val top = (0 until minOf(3, arr.length())).mapNotNull { i ->
                        val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                        val lbl = obj.optString("label")
                        val score = (obj.optDouble("score", 0.0) * 100).toInt()
                        if (lbl.isNotEmpty()) "$lbl ($score%)" else null
                    }
                    top.joinToString(", ").ifEmpty { rawBody.take(180) }
                }
                CloudApiProvider.GEMINI_VISION -> {
                    val root = JSONObject(rawBody)
                    val text = root.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text")
                    text?.trim()?.ifEmpty { rawBody.take(180) } ?: rawBody.take(180)
                }
                CloudApiProvider.CUSTOM_REST -> rawBody.take(220)
            }
        } catch (_: Exception) {
            rawBody.take(220)
        }
    }

    private fun loadConfig(): CloudApiConfig {
        val provName = prefs.getString("provider", CloudApiProvider.HUGGING_FACE.name)
        val prov = CloudApiProvider.entries.firstOrNull { it.name == provName } ?: CloudApiProvider.HUGGING_FACE
        return CloudApiConfig(
            provider = prov,
            endpointUrl = prefs.getString("endpoint", prov.defaultEndpoint) ?: prov.defaultEndpoint,
            apiKey = prefs.getString("apiKey", "") ?: "",
            prompt = prefs.getString("prompt", "What object or person is in front of the robot? Reply in 5 words.")
                ?: "What object or person is in front of the robot? Reply in 5 words."
        )
    }
}
