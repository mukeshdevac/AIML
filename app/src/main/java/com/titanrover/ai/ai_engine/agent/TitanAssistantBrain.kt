package com.titanrover.ai.ai_engine.agent

import android.content.Context
import android.speech.tts.TextToSpeech
import com.titanrover.ai.TitanRoverApp
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.usb_bridge.UsbBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class AssistantState(val label: String) {
    IDLE("Ready"),
    LISTENING("Listening..."),
    THINKING("Thinking..."),
    SPEAKING("Speaking"),
    DRIVING("Navigating"),
    ALERT("Obstacle Alert")
}

enum class AssistantRole { USER, ASSISTANT, TOOL }

data class AssistantMessage(
    val id: Long = System.nanoTime(),
    val role: AssistantRole,
    val text: String,
    val toolBadge: String? = null
)

enum class CloudLlmPreset(
    val label: String,
    val endpoint: String,
    val defaultModel: String
) {
    ON_DEVICE("EON On-Device AI (Offline)", "local://titan-nano", "eon-smollm2-135m"),
    GROQ("Groq (Ultra-Fast)", "https://api.groq.com/openai/v1/chat/completions", "openai/gpt-oss-20b"),
    GEMINI("Gemini 2.0 Flash", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-2.0-flash"),
    OPENAI("OpenAI GPT-4o-mini", "https://api.openai.com/v1/chat/completions", "gpt-4o-mini")
}

data class CloudLlmConfig(
    val providerLabel: String = CloudLlmPreset.ON_DEVICE.label,
    val endpoint: String = CloudLlmPreset.ON_DEVICE.endpoint,
    val apiKey: String = "",
    val model: String = CloudLlmPreset.ON_DEVICE.defaultModel,
    val lastLatencyMs: Long = 0L,
    val lastError: String? = null
) {
    val isLocalMode: Boolean get() = endpoint.startsWith("local://")
    val isConfigured: Boolean get() = isLocalMode || (apiKey.isNotBlank() && endpoint.isNotBlank())
}

/**
 * Fast Cloud LLM Embodied Robot Assistant (Groq / Gemini / OpenAI).
 * Injects live Camera (YOLO26 + OCR + Face) and Titan PCB (ultrasonic, bumpers, IMU, battery)
 * into every turn and executes structured tool-calls (`check_camera`, `navigate`, `drive`, `servo`, `beep`, `led`, `stop`).
 */
class TitanAssistantBrain(
    private val app: TitanRoverApp,
    private val bridge: UsbBridge,
    private val missionAgent: RobotMissionAgent,
    private val overlayProvider: () -> VisionOverlayState,
    private val phoneSensorsProvider: () -> PhoneSensorFrame,
    private val onAppAction: (String, String) -> String = { _, _ -> "ok" }
) {
    private val prefs = app.getSharedPreferences("titan_cloud_llm", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(AssistantState.IDLE)
    val state: StateFlow<AssistantState> = _state.asStateFlow()

    private val _cloudConfig = MutableStateFlow(
        CloudLlmConfig(
            providerLabel = CloudLlmPreset.ON_DEVICE.label,
            endpoint = CloudLlmPreset.ON_DEVICE.endpoint,
            apiKey = "",
            model = CloudLlmPreset.ON_DEVICE.defaultModel
        )
    )
    val cloudConfig: StateFlow<CloudLlmConfig> = _cloudConfig.asStateFlow()

    private val _messages = MutableStateFlow(
        listOf(
            AssistantMessage(
                role = AssistantRole.ASSISTANT,
                text = "Hi! I'm Titan On-Device AI (100% Offline). I have full control over all AI models (OCR, YOLO26, Face, Gesture, Color/Line, QR) and Titan PCB motors!"
            )
        )
    )
    val messages: StateFlow<List<AssistantMessage>> = _messages.asStateFlow()

    private val chatHistory = ArrayList<Pair<String, String>>()
    private var activeAgentJob: Job? = null

    @Volatile
    private var missionCancelled = false

    private val _ttsEnabled = MutableStateFlow(true)
    val ttsEnabled: StateFlow<Boolean> = _ttsEnabled.asStateFlow()

    private val localLlm = OnDeviceGenerativeLlm(app.applicationContext)
    val localLlmStatus: StateFlow<LocalLlmStatus> = localLlm.status

    fun downloadLocalLlm() {
        localLlm.startDownload()
    }

    private var tts: TextToSpeech? = null
    private var ttsReady = false

    init {
        tts = TextToSpeech(app.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                ttsReady = true
            }
        }
        scope.launch {
            missionAgent.isRunning.collect { driving ->
                if (driving) {
                    _state.value = AssistantState.DRIVING
                } else if (_state.value == AssistantState.DRIVING) {
                    _state.value = AssistantState.IDLE
                }
            }
        }
    }

    fun selectPreset(preset: CloudLlmPreset) {
        updateCloudConfig(preset.label, preset.endpoint, _cloudConfig.value.apiKey, preset.defaultModel)
    }

    fun updateCloudConfig(providerLabel: String, endpoint: String, apiKey: String, model: String) {
        val next = _cloudConfig.value.copy(
            providerLabel = providerLabel.trim().ifEmpty { "Custom Cloud LLM" },
            endpoint = endpoint.trim(),
            apiKey = apiKey.trim(),
            model = model.trim().ifEmpty { CloudLlmPreset.GROQ.defaultModel },
            lastError = null
        )
        _cloudConfig.value = next
        prefs.edit()
            .putString("provider", next.providerLabel)
            .putString("endpoint", next.endpoint)
            .putString("apiKey", next.apiKey)
            .putString("model", next.model)
            .apply()
    }

    fun setListening(listening: Boolean) {
        if (listening) {
            _state.value = AssistantState.LISTENING
        } else if (_state.value == AssistantState.LISTENING) {
            _state.value = if (missionAgent.isRunning.value) AssistantState.DRIVING else AssistantState.IDLE
        }
    }

    fun setTtsEnabled(enabled: Boolean) {
        _ttsEnabled.value = enabled
        if (!enabled) tts?.stop()
    }

    fun clearChat() {
        chatHistory.clear()
        _messages.value = listOf(
            AssistantMessage(
                role = AssistantRole.ASSISTANT,
                text = "Chat cleared. Ready for your next command!"
            )
        )
    }

    fun stopAgent() {
        missionCancelled = true
        activeAgentJob?.cancel()
        activeAgentJob = null
        missionAgent.stopMission()
        bridge.sendDrive(DriveCommand.STOP)
        if (_state.value != AssistantState.IDLE) {
            _state.value = AssistantState.IDLE
        }
    }

    fun sendUserMessage(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        appendMessage(AssistantMessage(role = AssistantRole.USER, text = prompt))

        val low = prompt.lowercase()
        if (low in setOf("stop", "halt", "freeze", "cancel", "abort", "wait") ||
            low.startsWith("stop ") || low.contains("emergency stop")
        ) {
            stopAgent()
            respond("Stopping all tasks and motors.", tool = "🔧 TOOL: Motor STOP")
            return
        }

        missionCancelled = true
        activeAgentJob?.cancel()
        missionCancelled = false
        activeAgentJob = scope.launch {
            _state.value = AssistantState.THINKING
            processMessage(prompt)
        }
    }

    private suspend fun processMessage(prompt: String) {
        val low = prompt.lowercase()
        val ov = overlayProvider()
        val tel = bridge.telemetry.value
        val ph = phoneSensorsProvider()

        // 1. Immediate Safety Stop
        if (low in setOf("stop", "halt", "freeze", "cancel", "abort", "wait") ||
            low.startsWith("stop ") || low.contains("emergency stop")
        ) {
            missionAgent.stopMission()
            bridge.sendDrive(DriveCommand.STOP)
            respond("Stopping all motors and holding position.", tool = "🔧 TOOL: Motor STOP")
            return
        }

        // 2. ONLY On-Device Generative LLM (SmolLM-135M-Instruct)
        if (!runOnDeviceGenerativeLlm(prompt)) {
            val err = localLlm.lastGenError
            if (err != null) {
                respond("On-Device LLM error: $err")
            } else {
                respond("On-Device LLM is still initializing. Please try again in a moment.")
            }
        }
    }

    private suspend fun callFastCloudLlm(
        cfg: CloudLlmConfig,
        prompt: String,
        ov: VisionOverlayState,
        s3Cm: Float,
        s1: Int,
        s2: Int,
        batteryVolts: Float,
        headingDeg: Float
    ): Boolean = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        try {
            val ph = phoneSensorsProvider()
            val tel = bridge.telemetry.value
            val usbState = bridge.connectionState.value
            val estop = bridge.estopEngaged.value
            val net = app.networkMonitor.status.value
            val facesTrained = app.teachableFaceStore.snapshot.value.classes.map { it.name }
            val voicesTrained = app.teachableVoiceStore.snapshot.value.classes.map { it.name }
            val blocklyNames = app.blocklyLibraryStore.savedPrograms.value.map { it.name }
            val isRecording = app.sessionLogger.state.value.isRecording
            val activeProj = app.projectRunner.activeProject.value?.name ?: "None"
            val lastVoice = app.voiceCommandService.lastCommand.value

            val sysPrompt = """
                You are Titan, an autonomous task-by-task embodied Robot Agent (like Antigravity) with ULTIMATE CONTROL over ALL AI models, ALL mobile sensors, and ALL Titan Rover PCB hardware.
                Live Camera & All AI Models (Active: $activeProj):
                - YOLO26 & Custom Objects: ${ov.detectedObjects}
                - Multi-Lens Depth Map: ${ov.depthObjects.joinToString(", ") { "#${it.anchorId} ${it.label}${it.appearanceTag?.let { a -> "($a)" } ?: ""}@${"%.2f".format(it.distanceMeters)}m (az=${it.worldAzimuthDeg.toInt()}°)" }.ifEmpty { "none" }} (Fixated: ${ov.fixatedObjectLabel ?: "none"}, Zoom: ${"%.1f".format(ov.activeZoomRatio)}x)
                - Camera OCR Text: "${ov.detectedText.take(150)}"
                - Person / Face ID: ${ov.recognizedPerson ?: "none"} | Face Expression: ${ov.faceFeatureLabel ?: "none"}
                - Hand Gesture: ${ov.gestureLabel ?: "none"}
                - Color & Line Tracker: color=${ov.detectedColor ?: "none"} (${ov.colorPosition ?: "-"}), line=${ov.linePosition ?: "none"} (err=${ov.lineErrorPct}%)
                - QR / Barcode / Tag: "${ov.detectedQrText.take(80)}"
                All Mobile Sensors:
                - IMU: pitch=${"%.1f".format(ph.imu.pitchDeg)}°, roll=${"%.1f".format(ph.imu.rollDeg)}°, compass=${ph.imu.azimuthDeg.toInt()}°, accel=(${"%.2f".format(ph.imu.accelX)},${"%.2f".format(ph.imu.accelY)},${"%.2f".format(ph.imu.accelZ)})
                - GPS: fix=${ph.gps.hasFix}, lat=${ph.gps.latitude}, lon=${ph.gps.longitude} | Mic: ${"%.1f".format(ph.micDb)} dBFS | Phone Bat: ${ph.battery.levelPct}%
                Titan PCB & App State:
                - USB: $usbState, E-Stop: $estop, Rover Battery: ${"%.2f".format(batteryVolts)}V, Ultrasonic: ${"%.1f".format(s3Cm)}cm, Bumpers: L=$s1 R=$s2, Servos: pan=${tel.servos.pan} tilt=${tel.servos.tilt}
                - Network: ${net.quality} | Recording Log: $isRecording | Last Voice: "$lastVoice"
                - Trained Faces: $facesTrained | Trained Voices: $voicesTrained | Blockly Programs: $blocklyNames

                MISSION EXECUTION RULES (CRITICAL):
                1. Execute multi-step missions TASK BY TASK using tool calls, observing each tool result before deciding the next task.
                2. You have ULTIMATE CONTROL over ALL AI models: use `ai_scan` (objects, OCR, face, gesture, color, line, qr, depth), `ocr_scan`, `switch_vision` (e.g. "all", "ocr", "object", "finger", "face", "color", "qr"), `voice_control`, and `read_sensors`.
                3. Use `drive` / `set_motors` / `servo` / `led` / `beep` / `send_repl` / `run_blockly` to send direct hardware commands just like Blockly blocks.
                4. Never claim you moved or scanned without actually calling the tool first. When all tasks in the mission are complete, reply concisely with what happened.
            """.trimIndent()

            val turnMessages = JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", sysPrompt))
                for ((u, a) in chatHistory.takeLast(4)) {
                    put(JSONObject().put("role", "user").put("content", u))
                    put(JSONObject().put("role", "assistant").put("content", a))
                }
                put(JSONObject().put("role", "user").put("content", prompt))
            }

            val maxAgentSteps = 40
            val isVertexKey = cfg.apiKey.startsWith("AQ.")
            val isGroq = cfg.endpoint.contains("groq.com", ignoreCase = true)
            val groqModels = listOf(cfg.model, "llama-3.3-70b-versatile", "llama-3.1-8b-instant", "qwen/qwen3-32b", "openai/gpt-oss-20b").distinct()
            var groqModelIdx = 0
            var activeModel = cfg.model
            var executedAnyTool = false

            for (stepIdx in 1..maxAgentSteps) {
                if (!isActive || missionCancelled) {
                    bridge.sendDrive(DriveCommand.STOP)
                    return@withContext true
                }

                if (isVertexKey) {
                    val modelId = if (cfg.model.contains("gemini")) cfg.model else "gemini-2.5-flash"
                    val url = "https://aiplatform.googleapis.com/v1/publishers/google/models/$modelId:generateContent?key=${cfg.apiKey}"
                    val vContents = JSONArray()
                    for (i in 1 until turnMessages.length()) {
                        val m = turnMessages.getJSONObject(i)
                        val r = if (m.getString("role") == "assistant") "model" else "user"
                        vContents.put(JSONObject().put("role", r).put("parts", JSONArray().put(JSONObject().put("text", m.optString("content", "")))))
                    }
                    val vBody = JSONObject().apply {
                        put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysPrompt + "\nRespond with JSON: {\"thought\":\"...\",\"action\":\"drive|ocr_scan|check_camera|servo|led|beep|wait_ms|stop|none\",\"args\":{...},\"reply\":\"...\"}"))))
                        put("contents", vContents)
                    }.toString()
                    val req = Request.Builder().url(url).post(vBody.toRequestBody("application/json".toMediaType())).build()
                    val content = httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            _cloudConfig.value = cfg.copy(lastError = "Vertex HTTP ${resp.code}")
                            return@withContext false
                        }
                        val raw = resp.body?.string().orEmpty()
                        JSONObject(raw).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text").trim()
                    }
                    val latency = System.currentTimeMillis() - t0
                    _cloudConfig.value = cfg.copy(lastLatencyMs = latency, lastError = null)
                    val parsed = runCatching {
                        val s = content.indexOf('{')
                        val e = content.lastIndexOf('}')
                        if (s >= 0 && e > s) JSONObject(content.substring(s, e + 1)) else null
                    }.getOrNull()
                    val action = parsed?.optString("action", "none")?.lowercase() ?: "none"
                    if (action == "none" || action == "finish" || parsed == null) {
                        val reply = parsed?.optString("reply")?.takeIf { it.isNotBlank() } ?: content
                        chatHistory.add(prompt to reply)
                        if (chatHistory.size > 6) chatHistory.removeAt(0)
                        respond(reply)
                        return@withContext true
                    }
                    val thought = parsed.optString("thought").takeIf { it.isNotBlank() }
                    if (thought != null) {
                        appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = thought, toolBadge = "🧠 TASK $stepIdx PLAN"))
                    }
                    val fnArgs = parsed.optJSONObject("args") ?: parsed
                    val obs = executeAgentTool(stepIdx, action, fnArgs, prompt)
                    executedAnyTool = true
                    turnMessages.put(JSONObject().put("role", "assistant").put("content", content))
                    turnMessages.put(JSONObject().put("role", "user").put("content", "TOOL_OBSERVATION ($action): $obs\nProceed to the next task or give final reply with action=\"none\"."))
                    continue
                }

                var msgObj: JSONObject? = null
                var lastErrCode = 0
                var lastErrBody = ""
                val maxAttempts = if (isGroq) groqModels.size else 1
                for (attempt in 0 until maxAttempts) {
                    val body = JSONObject().apply {
                        put("model", activeModel)
                        put("temperature", 0.2)
                        put("max_tokens", 500)
                        put("tool_choice", "auto")
                        put("tools", buildOpenAiTools())
                        put("messages", compactTurnMessages(turnMessages))
                    }.toString()

                    val req = Request.Builder()
                        .url(cfg.endpoint)
                        .addHeader("Authorization", "Bearer ${cfg.apiKey}")
                        .post(body.toRequestBody("application/json".toMediaType()))
                        .build()

                    val (ok, parsedMsg, errCode, errStr) = httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            val eb = resp.body?.string()?.take(240).orEmpty()
                            Quad(false, null, resp.code, eb)
                        } else {
                            val raw = resp.body?.string().orEmpty()
                            android.util.Log.i("TitanAgent", "Step $stepIdx ($activeModel) raw=${raw.take(300)}")
                            val m = JSONObject(raw)
                                .getJSONArray("choices")
                                .getJSONObject(0)
                                .getJSONObject("message")
                            Quad(true, m, 200, "")
                        }
                    }

                    if (ok && parsedMsg != null) {
                        msgObj = parsedMsg
                        break
                    }
                    lastErrCode = errCode
                    lastErrBody = errStr
                    android.util.Log.e("TitanAgent", "Step $stepIdx ($activeModel) HTTP $errCode: $errStr")

                    if (isGroq && (errCode == 429 || errCode == 400 || errCode == 404) && groqModelIdx + 1 < groqModels.size) {
                        groqModelIdx++
                        activeModel = groqModels[groqModelIdx]
                        appendMessage(
                            AssistantMessage(
                                role = AssistantRole.TOOL,
                                text = "Rate/model limit on previous model (HTTP $errCode) — switching to $activeModel...",
                                toolBadge = "🔄 AUTO FALLBACK"
                            )
                        )
                        delay(350L)
                        continue
                    }
                    break
                }

                if (msgObj == null) {
                    _cloudConfig.value = cfg.copy(lastError = "HTTP $lastErrCode: $lastErrBody")
                    if (executedAnyTool) {
                        bridge.sendDrive(DriveCommand.STOP)
                        respond("Stopped after task ${stepIdx - 1}: Cloud HTTP $lastErrCode ($lastErrBody)", tool = "❌ TASK $stepIdx ERROR")
                        return@withContext true
                    }
                    return@withContext false
                }

                val latency = System.currentTimeMillis() - t0
                _cloudConfig.value = cfg.copy(lastLatencyMs = latency, lastError = null)

                val nativeReasoning = msgObj.optString("reasoning").takeIf { it.isNotBlank() }
                if (nativeReasoning != null) {
                    appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = nativeReasoning.take(260), toolBadge = "🧠 TASK $stepIdx THOUGHT (${latency}ms)"))
                }

                val toolCalls = msgObj.optJSONArray("tool_calls")
                if (toolCalls != null && toolCalls.length() > 0) {
                    val cleanAssistantMsg = JSONObject()
                        .put("role", "assistant")
                        .put("tool_calls", toolCalls)
                    val rawContent = msgObj.opt("content")
                    if (rawContent != null && rawContent != JSONObject.NULL && rawContent.toString().isNotBlank()) {
                        cleanAssistantMsg.put("content", rawContent)
                    } else {
                        cleanAssistantMsg.put("content", JSONObject.NULL)
                    }
                    turnMessages.put(cleanAssistantMsg)
                    for (tcIdx in 0 until toolCalls.length()) {
                        if (!isActive || missionCancelled) {
                            bridge.sendDrive(DriveCommand.STOP)
                            return@withContext true
                        }
                        val tc = toolCalls.getJSONObject(tcIdx)
                        val tcId = tc.optString("id", "call_${stepIdx}_$tcIdx")
                        val fn = tc.getJSONObject("function")
                        val fnName = fn.getString("name")
                        val fnArgs = runCatching { JSONObject(fn.optString("arguments", "{}")) }.getOrNull() ?: JSONObject()

                        android.util.Log.i("TitanAgent", "Step $stepIdx exec $fnName($fnArgs)")
                        val toolObs = executeAgentTool(stepIdx, fnName, fnArgs, prompt)
                        android.util.Log.i("TitanAgent", "Step $stepIdx obs=$toolObs")
                        executedAnyTool = true
                        turnMessages.put(
                            JSONObject()
                                .put("role", "tool")
                                .put("tool_call_id", tcId)
                                .put("content", toolObs)
                        )
                    }
                    continue
                }

                // Fallback: if model returned JSON tool call inside text content
                val textContent = msgObj.optString("content", "").trim()
                val parsedJson = runCatching {
                    val s = textContent.indexOf('{')
                    val e = textContent.lastIndexOf('}')
                    if (s >= 0 && e > s) JSONObject(textContent.substring(s, e + 1)) else null
                }.getOrNull()
                val jsonAction = parsedJson?.optString("action", "none")?.lowercase() ?: "none"
                if (parsedJson != null && jsonAction != "none" && jsonAction != "finish" && stepIdx < maxAgentSteps) {
                    val toolObs = executeAgentTool(stepIdx, jsonAction, parsedJson, prompt)
                    executedAnyTool = true
                    turnMessages.put(JSONObject().put("role", "assistant").put("content", textContent))
                    turnMessages.put(JSONObject().put("role", "user").put("content", "TOOL_OBSERVATION ($jsonAction): $toolObs\nContinue the mission or reply with final summary."))
                    continue
                }

                val reply = parsedJson?.optString("reply")?.takeIf { it.isNotBlank() } ?: textContent.ifBlank {
                    if (executedAnyTool) "Mission tasks complete." else "Ready."
                }
                chatHistory.add(prompt to reply)
                if (chatHistory.size > 6) chatHistory.removeAt(0)
                respond(reply)
                return@withContext true
            }

            bridge.sendDrive(DriveCommand.STOP)
            respond("Mission reached max step limit ($maxAgentSteps tasks) and stopped motors safely.")
            true
        } catch (e: Exception) {
            android.util.Log.e("TitanAgent", "Agent loop exception", e)
            bridge.sendDrive(DriveCommand.STOP)
            _cloudConfig.value = cfg.copy(lastError = e.message ?: "Network error")
            false
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun compactTurnMessages(msgs: JSONArray): JSONArray {
        if (msgs.length() <= 14) return msgs
        val out = JSONArray()
        // Always keep system message (0) and original user prompt (last non-tool/non-assistant before loop, or index 1)
        out.put(msgs.getJSONObject(0))
        var startIdx = (msgs.length() - 10).coerceAtLeast(1)
        // Ensure we don't start on an orphaned "tool" message
        while (startIdx < msgs.length() && msgs.getJSONObject(startIdx).optString("role") == "tool") {
            startIdx++
        }
        if (startIdx > 1) {
            // Find the original user mission message so context is never lost
            for (i in 1 until startIdx) {
                if (msgs.getJSONObject(i).optString("role") == "user") {
                    // keep latest user prompt before startIdx
                    if (i == startIdx - 1 || msgs.getJSONObject(i + 1).optString("role") == "assistant") {
                        out.put(msgs.getJSONObject(i))
                        break
                    }
                }
            }
        }
        for (i in startIdx until msgs.length()) {
            out.put(msgs.getJSONObject(i))
        }
        return out
    }

    private suspend fun executeAgentTool(
        stepNum: Int,
        fnName: String,
        args: JSONObject,
        originalPrompt: String
    ): String {
        return when (fnName) {
            "drive" -> {
                val dir = args.optString("direction", args.optString("target", "forward")).lowercase().trim()
                val speed = args.optInt("speed", 48).coerceIn(0, 100)
                val durationMs = args.optLong("duration_ms", 1000L).coerceIn(100L, 20000L)
                _state.value = AssistantState.DRIVING
                appendMessage(
                    AssistantMessage(
                        role = AssistantRole.TOOL,
                        text = "Direct drive '$dir' at speed $speed for ${durationMs}ms",
                        toolBadge = "⚡ TASK $stepNum: DRIVE"
                    )
                )
                driveForDuration(dir, speed, durationMs)
                _state.value = AssistantState.THINKING
                val tel = bridge.telemetry.value
                val ov = overlayProvider()
                JSONObject()
                    .put("status", if (missionCancelled) "cancelled" else "completed")
                    .put("direction", dir)
                    .put("duration_ms", durationMs)
                    .put("ultrasonic_cm", tel.sensors.s3Cm.toDouble())
                    .put("ocr_text", ov.detectedText.take(120))
                    .toString()
            }
            "set_motors" -> {
                val m1 = args.optInt("m1", 0).coerceIn(-100, 100)
                val m2 = args.optInt("m2", 0).coerceIn(-100, 100)
                val m3 = args.optInt("m3", 0).coerceIn(-100, 100)
                val m4 = args.optInt("m4", 0).coerceIn(-100, 100)
                val durationMs = args.optLong("duration_ms", 1000L).coerceIn(100L, 20000L)
                _state.value = AssistantState.DRIVING
                appendMessage(
                    AssistantMessage(
                        role = AssistantRole.TOOL,
                        text = "Direct motors [$m1,$m2,$m3,$m4] for ${durationMs}ms",
                        toolBadge = "⚡ TASK $stepNum: MOTORS"
                    )
                )
                val endAt = System.currentTimeMillis() + durationMs
                val cmd = DriveCommand(m1 = m1, m2 = m2, m3 = m3, m4 = m4)
                while (!missionCancelled && System.currentTimeMillis() < endAt) {
                    bridge.sendDrive(cmd)
                    delay(120L)
                }
                bridge.sendDrive(DriveCommand.STOP)
                _state.value = AssistantState.THINKING
                JSONObject().put("status", "completed").put("duration_ms", durationMs).toString()
            }
            "ai_scan" -> {
                val mode = args.optString("mode", "all").lowercase().trim()
                val target = args.optString("target", "").trim()
                val panSearch = args.optBoolean("pan_search", false)
                onAppAction("switch_vision", if (mode == "all") "all" else mode)
                appendMessage(
                    AssistantMessage(
                        role = AssistantRole.TOOL,
                        text = "Scanning AI ($mode)${if (target.isNotEmpty()) " for '$target'" else ""}...",
                        toolBadge = "🧠 TASK $stepNum: AI SCAN"
                    )
                )
                delay(350L)
                fun isMatch(ov: VisionOverlayState): Boolean {
                    if (target.isEmpty()) return false
                    return ov.detectedObjects.any { it.contains(target, ignoreCase = true) } ||
                        ov.detectedText.contains(target, ignoreCase = true) ||
                        (ov.recognizedPerson?.contains(target, ignoreCase = true) == true) ||
                        (ov.faceFeatureLabel?.contains(target, ignoreCase = true) == true) ||
                        (ov.gestureLabel?.contains(target, ignoreCase = true) == true) ||
                        (ov.detectedColor?.contains(target, ignoreCase = true) == true) ||
                        ov.detectedQrText.contains(target, ignoreCase = true)
                }
                var ov = overlayProvider()
                var matched = isMatch(ov)
                if (panSearch && target.isNotEmpty() && !matched) {
                    for (pan in listOf(-30f, 30f, 0f)) {
                        if (missionCancelled) break
                        bridge.sendServo(ServoCommand(pan = pan, tilt = 5f))
                        delay(350L)
                        ov = overlayProvider()
                        if (isMatch(ov)) {
                            matched = true
                            break
                        }
                    }
                }
                val tel = bridge.telemetry.value
                val ph = phoneSensorsProvider()
                val summaryParts = buildList {
                    if (ov.detectedObjects.isNotEmpty()) add("obj=${ov.detectedObjects.take(4)}")
                    if (ov.detectedText.isNotBlank()) add("ocr=\"${ov.detectedText.take(50)}\"")
                    ov.recognizedPerson?.let { add("face=$it") }
                    ov.faceFeatureLabel?.let { add("expr=$it") }
                    ov.gestureLabel?.let { add("gesture=$it") }
                    ov.detectedColor?.let { add("color=$it(${ov.colorPosition ?: ""})") }
                    ov.linePosition?.let { add("line=$it(${ov.lineErrorPct}%)") }
                    if (ov.detectedQrText.isNotBlank()) add("qr=\"${ov.detectedQrText.take(30)}\"")
                }.joinToString(" | ").ifEmpty { "no detections yet" }
                appendMessage(
                    AssistantMessage(
                        role = AssistantRole.TOOL,
                        text = summaryParts,
                        toolBadge = if (matched) "✅ AI MATCHED: $target" else "🧠 AI OBSERVATION"
                    )
                )
                JSONObject()
                    .put("mode", mode)
                    .put("target", target)
                    .put("matched", matched)
                    .put("objects", JSONArray(ov.detectedObjects))
                    .put("ocr_text", ov.detectedText.take(200))
                    .put("face_person", ov.recognizedPerson ?: "")
                    .put("face_expression", ov.faceFeatureLabel ?: "")
                    .put("hand_gesture", ov.gestureLabel ?: "")
                    .put("color", ov.detectedColor ?: "")
                    .put("color_pos", ov.colorPosition ?: "")
                    .put("line_pos", ov.linePosition ?: "")
                    .put("line_error_pct", ov.lineErrorPct)
                    .put("qr_text", ov.detectedQrText.take(120))
                    .put("depth_objects", JSONArray(ov.depthObjects.map { "${it.label}@${"%.2f".format(it.distanceMeters)}m" }))
                    .put("voice_last_command", app.voiceCommandService.lastCommand.value)
                    .put("ultrasonic_cm", tel.sensors.s3Cm.toDouble())
                    .put("imu_heading_deg", ph.imu.azimuthDeg.toDouble())
                    .toString()
            }
            "read_sensors" -> {
                val tel = bridge.telemetry.value
                val ph = phoneSensorsProvider()
                val res = JSONObject()
                    .put("ultrasonic_cm", tel.sensors.s3Cm.toDouble())
                    .put("bumper_left", tel.sensors.s1)
                    .put("bumper_right", tel.sensors.s2)
                    .put("rover_battery_v", tel.batteryVolts.toDouble())
                    .put("servo_pan", tel.servos.pan.toDouble())
                    .put("servo_tilt", tel.servos.tilt.toDouble())
                    .put("i2c_devices", JSONArray(tel.i2cDevs))
                    .put("imu_pitch_deg", ph.imu.pitchDeg.toDouble())
                    .put("imu_roll_deg", ph.imu.rollDeg.toDouble())
                    .put("imu_heading_deg", ph.imu.azimuthDeg.toDouble())
                    .put("mic_db", ph.micDb.toDouble())
                    .put("gps_fix", ph.gps.hasFix)
                    .put("gps_lat", ph.gps.latitude)
                    .put("gps_lon", ph.gps.longitude)
                    .put("phone_battery_pct", ph.battery.levelPct)
                    .put("voice_last_command", app.voiceCommandService.lastCommand.value)
                    .toString()
                appendMessage(
                    AssistantMessage(
                        role = AssistantRole.TOOL,
                        text = "s3=${"%.1f".format(tel.sensors.s3Cm)}cm, heading=${ph.imu.azimuthDeg.toInt()}°, pitch=${ph.imu.pitchDeg.toInt()}°, mic=${"%.0f".format(ph.micDb)}dB",
                        toolBadge = "📡 TASK $stepNum: SENSORS"
                    )
                )
                res
            }
            "voice_control" -> {
                val act = args.optString("action", args.optString("target", "read")).lowercase().trim()
                val res = onAppAction("voice_control", act)
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = res, toolBadge = "🎤 TASK $stepNum: VOICE AI"))
                JSONObject().put("status", res).put("last_voice", app.voiceCommandService.lastCommand.value).toString()
            }
            "ocr_scan" -> {
                val matchText = args.optString("match_text", args.optString("target", "")).trim()
                val panSearch = args.optBoolean("pan_search", false)
                onAppAction("switch_vision", "ocr")
                appendMessage(
                    AssistantMessage(
                        role = AssistantRole.TOOL,
                        text = if (matchText.isNotEmpty()) "Scanning OCR for '$matchText'..." else "Reading live camera OCR...",
                        toolBadge = "👁️ TASK $stepNum: OCR SCAN"
                    )
                )
                delay(350L)
                var ov = overlayProvider()
                var ocr = ov.detectedText.trim()
                var matched = matchText.isNotEmpty() && ocr.contains(matchText, ignoreCase = true)
                if (panSearch && matchText.isNotEmpty() && !matched) {
                    for (pan in listOf(-30f, 30f, 0f)) {
                        if (missionCancelled) break
                        bridge.sendServo(ServoCommand(pan = pan, tilt = 5f))
                        delay(350L)
                        ov = overlayProvider()
                        ocr = ov.detectedText.trim()
                        if (ocr.contains(matchText, ignoreCase = true)) {
                            matched = true
                            break
                        }
                    }
                }
                val tel = bridge.telemetry.value
                val obsText = if (ocr.isBlank()) "(no text detected)" else ocr.take(160)
                appendMessage(
                    AssistantMessage(
                        role = AssistantRole.TOOL,
                        text = "OCR=\"$obsText\"${if (matchText.isNotEmpty()) " | match('$matchText')=$matched" else ""}",
                        toolBadge = if (matched) "✅ OCR MATCHED" else "👁️ OCR RESULT"
                    )
                )
                JSONObject()
                    .put("ocr_text", ocr.take(200))
                    .put("match_query", matchText)
                    .put("matched", matched)
                    .put("objects", JSONArray(ov.detectedObjects))
                    .put("ultrasonic_cm", tel.sensors.s3Cm.toDouble())
                    .toString()
            }
            "check_camera" -> {
                val q = args.optString("target", extractVisionQueryTarget(originalPrompt.lowercase()) ?: "").trim()
                delay(280L)
                val ov = overlayProvider()
                val tel = bridge.telemetry.value
                val matchedObj = q.isNotEmpty() && (
                    ov.detectedObjects.any { it.contains(q, ignoreCase = true) } ||
                        ov.detectedText.contains(q, ignoreCase = true) ||
                        (ov.recognizedPerson?.contains(q, ignoreCase = true) == true)
                    )
                appendMessage(
                    AssistantMessage(
                        role = AssistantRole.TOOL,
                        text = "Camera: objects=${ov.detectedObjects}, ocr=\"${ov.detectedText.take(60)}\", person=${ov.recognizedPerson ?: "none"}",
                        toolBadge = "👁️ TASK $stepNum: CAMERA"
                    )
                )
                JSONObject()
                    .put("objects", JSONArray(ov.detectedObjects))
                    .put("ocr_text", ov.detectedText.take(200))
                    .put("person", ov.recognizedPerson ?: "")
                    .put("matched_target", matchedObj)
                    .put("ultrasonic_cm", tel.sensors.s3Cm.toDouble())
                    .toString()
            }
            "wait_ms" -> {
                val ms = args.optLong("ms", args.optLong("duration_ms", 1000L)).coerceIn(50L, 15000L)
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = "Waiting ${ms}ms...", toolBadge = "⏱️ TASK $stepNum: WAIT"))
                delay(ms)
                JSONObject().put("status", "waited").put("ms", ms).toString()
            }
            "servo" -> {
                val dir = args.optString("direction", args.optString("target", "")).lowercase()
                val pan = if (args.has("pan")) args.optDouble("pan", 0.0).toFloat() else when (dir) {
                    "left" -> -45f
                    "right" -> 45f
                    else -> 0f
                }
                val tilt = args.optDouble("tilt", 5.0).toFloat()
                bridge.sendServo(ServoCommand(pan = pan.coerceIn(-90f, 90f), tilt = tilt.coerceIn(-45f, 45f)))
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = "Servo pan=${pan.toInt()}° tilt=${tilt.toInt()}°", toolBadge = "🔧 TASK $stepNum: SERVO"))
                JSONObject().put("status", "ok").put("pan", pan).put("tilt", tilt).toString()
            }
            "led" -> {
                val color = args.optString("color", args.optString("target", "cyan")).lowercase()
                applyLedColor(color)
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = "LED -> $color", toolBadge = "💡 TASK $stepNum: LED"))
                JSONObject().put("status", "ok").put("color", color).toString()
            }
            "beep" -> {
                val freq = args.optInt("freq", 980)
                val ms = args.optInt("ms", 220)
                bridge.sendBuzzer(freq, ms)
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = "Buzzer ${freq}Hz (${ms}ms)", toolBadge = "🔊 TASK $stepNum: BEEP"))
                JSONObject().put("status", "ok").toString()
            }
            "stop" -> {
                missionAgent.stopMission()
                bridge.sendDrive(DriveCommand.STOP)
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = "Motors stopped", toolBadge = "🛑 TASK $stepNum: STOP"))
                JSONObject().put("status", "stopped").toString()
            }
            "navigate" -> {
                val cmd = args.optString("command", originalPrompt)
                val ov = overlayProvider()
                val tel = bridge.telemetry.value
                val ph = phoneSensorsProvider()
                startNavigationWithLogs(cmd, ov, tel.sensors.s3Cm, ph.imu.azimuthDeg)
                JSONObject().put("status", "navigation_started").put("command", cmd).toString()
            }
            "switch_vision" -> {
                val t = args.optString("target", "agent")
                val res = onAppAction("switch_vision", t)
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = res, toolBadge = "👁️ TASK $stepNum: VISION"))
                JSONObject().put("status", res).toString()
            }
            "run_blockly" -> {
                val t = args.optString("target", "")
                val res = onAppAction("run_blockly", t)
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = res, toolBadge = "🧩 TASK $stepNum: BLOCKLY"))
                JSONObject().put("status", res).toString()
            }
            "record_log" -> {
                val t = args.optString("target", "start")
                val res = onAppAction("record_log", t)
                JSONObject().put("status", res).toString()
            }
            "send_repl" -> {
                val c = args.optString("command", "")
                val res = onAppAction("send_repl", c)
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = "REPL: $c", toolBadge = "💻 TASK $stepNum: REPL"))
                JSONObject().put("status", res).toString()
            }
            "patrol_and_watch" -> runPatrolAndWatch(stepNum, args)
            "follow_target" -> runFollowTarget(stepNum, args)
            else -> JSONObject().put("status", "unknown_tool").toString()
        }
    }

    private suspend fun driveForDuration(direction: String, speed: Int, durationMs: Long) {
        val s = speed.coerceIn(0, 100)
        val cmd = when (direction) {
            "back", "reverse", "rev", "backward" -> DriveCommand.arcade(-s, 0)
            "left" -> DriveCommand.arcade(0, -s)
            "right" -> DriveCommand.arcade(0, s)
            "stop" -> DriveCommand.STOP
            else -> DriveCommand.arcade(s, 0)
        }
        if (cmd == DriveCommand.STOP) {
            bridge.sendDrive(DriveCommand.STOP)
            return
        }
        val endAt = System.currentTimeMillis() + durationMs
        while (!missionCancelled && System.currentTimeMillis() < endAt) {
            bridge.sendDrive(cmd)
            delay(120L)
        }
        bridge.sendDrive(DriveCommand.STOP)
    }

    private fun isVisionTargetMatch(
        ov: VisionOverlayState,
        ocrTarget: String,
        objTarget: String,
        faceTarget: String,
        gestureTarget: String
    ): String? {
        if (ocrTarget.isNotEmpty() && ov.detectedText.contains(ocrTarget, ignoreCase = true)) {
            return "ocr:$ocrTarget"
        }
        if (faceTarget.isNotEmpty() && ov.recognizedPerson?.contains(faceTarget, ignoreCase = true) == true) {
            return "face:${ov.recognizedPerson}"
        }
        if (objTarget.isNotEmpty() && ov.detectedObjects.any { it.contains(objTarget, ignoreCase = true) }) {
            return "object:$objTarget"
        }
        if (gestureTarget.isNotEmpty() && matchesGesture(ov.gestureLabel, gestureTarget)) {
            return "gesture:${ov.gestureLabel}"
        }
        return null
    }

    private fun matchesGesture(gestureLabel: String?, query: String): Boolean {
        val g = gestureLabel?.lowercase()?.trim() ?: return false
        val q = query.lowercase().trim()
        if (q.isEmpty()) return false
        if (g.contains(q)) return true
        val wantsFive = q.contains("5") || q.contains("five") || q.contains("palm")
        return wantsFive && (g.contains("5") || g.contains("five") || g.contains("open_palm") || g.contains("palm"))
    }

    private suspend fun runPatrolAndWatch(stepNum: Int, args: JSONObject): String {
        val ocrTarget = args.optString("ocr_target", args.optString("text", "")).trim()
        val objTarget = args.optString("object_target", args.optString("target", "")).trim()
        val faceTarget = args.optString("face_target", "").trim()
        val gestureTarget = args.optString("gesture_target", "").trim()
        val speed = args.optInt("speed", 44).coerceIn(0, 90)
        val panSweep = args.optBoolean("pan_sweep", true)
        val timeoutMs = (args.optLong("timeout_sec", 1800L).coerceIn(5L, 3600L)) * 1000L
        val watchCaps = buildList {
            if (ocrTarget.isNotEmpty()) add("ocr")
            if (objTarget.isNotEmpty()) add("object")
            if (faceTarget.isNotEmpty()) add("face")
            if (gestureTarget.isNotEmpty()) add("gesture")
        }.joinToString(",").ifEmpty { "all" }
        onAppAction("switch_vision", watchCaps)

        _state.value = AssistantState.DRIVING
        onAppAction("switch_vision", if (faceTarget.isNotEmpty()) "face,gesture" else "object,gesture")
        val targetDesc = listOfNotNull(
            ocrTarget.takeIf { it.isNotEmpty() }?.let { "OCR='$it'" },
            faceTarget.takeIf { it.isNotEmpty() }?.let { "Face='$it'" },
            objTarget.takeIf { it.isNotEmpty() }?.let { "Obj='$it'" },
            gestureTarget.takeIf { it.isNotEmpty() }?.let { "Gesture='$it'" }
        ).joinToString(", ").ifEmpty { "any target" }
        appendMessage(
            AssistantMessage(
                role = AssistantRole.TOOL,
                text = "Patrolling & scanning for $targetDesc (up to ${timeoutMs / 1000}s)...",
                toolBadge = "🛰️ TASK $stepNum: PATROL"
            )
        )

        val startAt = System.currentTimeMillis()
        val endAt = startAt + timeoutMs
        val panAngles = floatArrayOf(0f, -35f, 0f, 35f)
        var panIdx = 0
        var lastPanAt = 0L
        var matchedReason: String? = null

        while (!missionCancelled && System.currentTimeMillis() < endAt) {
            val ov = overlayProvider()
            matchedReason = isVisionTargetMatch(ov, ocrTarget, objTarget, faceTarget, gestureTarget)
            if (matchedReason != null) break

            val now = System.currentTimeMillis()
            if (panSweep && now - lastPanAt >= 1100L) {
                panIdx = (panIdx + 1) % panAngles.size
                bridge.sendServo(ServoCommand(pan = panAngles[panIdx], tilt = 4f))
                lastPanAt = now
            }

            val s3 = bridge.telemetry.value.sensors.s3Cm
            if (speed == 0) {
                bridge.sendDrive(DriveCommand.STOP)
            } else if (s3 in 1f..28f) {
                bridge.sendDrive(DriveCommand.STOP)
                delay(120L)
                bridge.sendDrive(DriveCommand.arcade(0, 48))
                delay(420L)
                bridge.sendDrive(DriveCommand.STOP)
            } else {
                bridge.sendDrive(DriveCommand.arcade(speed, 0))
            }
            delay(85L)
        }

        bridge.sendDrive(DriveCommand.STOP)
        bridge.sendServo(ServoCommand(pan = 0f, tilt = 0f))
        _state.value = AssistantState.THINKING

        val ov = overlayProvider()
        val status = when {
            matchedReason != null -> "matched"
            missionCancelled -> "cancelled"
            else -> "timeout"
        }
        appendMessage(
            AssistantMessage(
                role = AssistantRole.TOOL,
                text = if (matchedReason != null) "Found $matchedReason!" else "Patrol ended ($status).",
                toolBadge = if (matchedReason != null) "✅ PATROL MATCH" else "🛰️ PATROL $status"
            )
        )
        return JSONObject()
            .put("status", status)
            .put("matched", matchedReason ?: "")
            .put("ocr_text", ov.detectedText.take(120))
            .put("face_person", ov.recognizedPerson ?: "")
            .put("objects", JSONArray(ov.detectedObjects.take(5)))
            .put("elapsed_sec", (System.currentTimeMillis() - startAt) / 1000L)
            .toString()
    }

    private suspend fun runFollowTarget(stepNum: Int, args: JSONObject): String {
        val faceTarget = args.optString("face", args.optString("person", "")).trim()
        val objTarget = args.optString("object", if (faceTarget.isEmpty()) "person" else "").trim()
        val untilGesture = args.optString("until_gesture", "5_fingers").trim()
        val followSpeed = args.optInt("speed", 48).coerceIn(20, 90)
        val timeoutMs = (args.optLong("timeout_sec", 1800L).coerceIn(5L, 3600L)) * 1000L

        _state.value = AssistantState.DRIVING
        onAppAction("switch_vision", if (faceTarget.isNotEmpty()) "face,gesture" else "object,gesture")
        appendMessage(
            AssistantMessage(
                role = AssistantRole.TOOL,
                text = "Target lock: ${faceTarget.ifEmpty { objTarget }} (stop on '$untilGesture')...",
                toolBadge = "🎯 TASK $stepNum: FOLLOW LOCK"
            )
        )

        val startAt = System.currentTimeMillis()
        val endAt = startAt + timeoutMs
        var currentPan = 0f
        var lostSinceMs = 0L
        var searchIdx = 0
        var lastSearchStepMs = 0L
        val searchPans = floatArrayOf(-40f, 0f, 40f, 0f)
        var exitStatus = "timeout"

        while (!missionCancelled && System.currentTimeMillis() < endAt) {
            val ov = overlayProvider()
            if (untilGesture.isNotEmpty() && matchesGesture(ov.gestureLabel, untilGesture)) {
                exitStatus = "stop_gesture_detected"
                break
            }

            val faceMatches = faceTarget.isNotEmpty() &&
                ov.recognizedPerson?.contains(faceTarget, ignoreCase = true) == true
            val targetBox = when {
                faceMatches -> ov.boxes.firstOrNull {
                    it.label.contains(faceTarget, ignoreCase = true) ||
                        it.label.contains("face", ignoreCase = true) ||
                        it.label.contains("person", ignoreCase = true)
                } ?: ov.boxes.maxByOrNull { it.area }
                faceTarget.isEmpty() && objTarget.isNotEmpty() -> ov.boxes.firstOrNull {
                    it.label.contains(objTarget, ignoreCase = true)
                }
                else -> null
            }

            val now = System.currentTimeMillis()
            if (targetBox != null || faceMatches) {
                lostSinceMs = 0L
                val cx = targetBox?.centerX ?: 0.5f
                val errX = cx - 0.5f // +ve => target is right of center
                if (kotlin.math.abs(errX) > 0.05f) {
                    currentPan = (currentPan + errX * 22f).coerceIn(-65f, 65f)
                    bridge.sendServo(ServoCommand(pan = currentPan, tilt = 4f))
                }
                val s3 = bridge.telemetry.value.sensors.s3Cm
                val area = targetBox?.area ?: 0.10f
                val turn = (errX * 95f + currentPan * 0.45f).toInt().coerceIn(-55, 55)
                val throttle = when {
                    s3 in 1f..45f || area > 0.30f -> 0
                    area < 0.14f -> followSpeed
                    else -> (followSpeed * 0.65f).toInt()
                }
                bridge.sendDrive(DriveCommand.arcade(throttle, turn))
            } else {
                if (lostSinceMs == 0L) lostSinceMs = now
                if (now - lostSinceMs < 700L) {
                    bridge.sendDrive(DriveCommand.STOP)
                } else if (now - lastSearchStepMs >= 900L) {
                    searchIdx = (searchIdx + 1) % searchPans.size
                    currentPan = searchPans[searchIdx]
                    bridge.sendServo(ServoCommand(pan = currentPan, tilt = 5f))
                    // Rotate gently every full pan sweep to look around 360 deg
                    if (searchIdx == 0) {
                        bridge.sendDrive(DriveCommand.arcade(0, 42))
                        delay(320L)
                    }
                    bridge.sendDrive(DriveCommand.STOP)
                    lastSearchStepMs = now
                }
            }
            delay(75L)
        }

        if (missionCancelled) exitStatus = "cancelled"
        bridge.sendDrive(DriveCommand.STOP)
        bridge.sendServo(ServoCommand(pan = 0f, tilt = 0f))
        _state.value = AssistantState.THINKING

        appendMessage(
            AssistantMessage(
                role = AssistantRole.TOOL,
                text = "Follow ended: $exitStatus",
                toolBadge = if (exitStatus == "stop_gesture_detected") "🖐️ STOP GESTURE" else "🎯 FOLLOW $exitStatus"
            )
        )
        return JSONObject()
            .put("status", exitStatus)
            .put("target", faceTarget.ifEmpty { objTarget })
            .put("gesture", overlayProvider().gestureLabel ?: "")
            .put("elapsed_sec", (System.currentTimeMillis() - startAt) / 1000L)
            .toString()
    }

    private suspend fun runOnDeviceGenerativeLlm(prompt: String): Boolean {
        if (!localLlm.ensureLoaded()) return false
        val t0 = System.currentTimeMillis()
        val ov = overlayProvider()
        val tel = bridge.telemetry.value
        val ph = phoneSensorsProvider()

        val systemPrompt = """
            system
            EON robot JSON controller. Actions: drive, set_motors, navigate, patrol_and_watch, follow_target, ai_scan, ocr_scan, switch_vision, voice_control, send_repl, servo, led, beep, read_sensors, stop, finish. State: obj=${ov.detectedObjects.take(2)}, face=${ov.recognizedPerson ?: "none"}, gesture=${ov.gestureLabel ?: "none"}, ocr="${ov.detectedText.take(30)}", s3=${"%.0f".format(tel.sensors.s3Cm)}cm.<|im_end|>
        """.trimIndent()

        var executedAny = false
        val maxSteps = 120
        val maxDurationMs = 30 * 60_000L
        val recentSteps = ArrayDeque<String>(3)
        var lastObservation = ""
        for (stepIdx in 1..maxSteps) {
            if (missionCancelled || (System.currentTimeMillis() - t0) >= maxDurationMs) {
                bridge.sendDrive(DriveCommand.STOP)
                return true
            }
            val stateBlock = buildString {
                append(systemPrompt).append("\n")
                append("<|im_start|>user\nGoal: ").append(prompt)
                if (recentSteps.isNotEmpty()) {
                    append("\nDone: ").append(recentSteps.joinToString(" -> "))
                }
                if (lastObservation.isNotEmpty()) {
                    append("\nLatest observation: ").append(lastObservation.take(180))
                    append("\nDecide the next task or emit action=\"finish\".")
                }
                append("<|im_end|>\n")
            }
            val prefix = "{\"action\":\""
            val fullPrompt = stateBlock + "<|im_start|>assistant\n" + prefix
            val rawTail = localLlm.generate(fullPrompt, stopOnBalancedJson = true) ?: return executedAny
            val rawOut = prefix + rawTail
            android.util.Log.i("TitanLocalLlm", "Step $stepIdx out=$rawOut")

            val parsed = runCatching {
                val s = rawOut.indexOf('{')
                val e = rawOut.indexOf('}', s.coerceAtLeast(0))
                if (s >= 0 && e > s) JSONObject(rawOut.substring(s, e + 1)) else null
            }.getOrNull()

            if (parsed == null) {
                respond(rawTail.trim().ifBlank { "Done." })
                return true
            }

            val thought = parsed.optString("thought").takeIf { it.isNotBlank() }
            if (thought != null) {
                appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = thought, toolBadge = "🧠 LOCAL LLM TASK $stepIdx"))
            }

            val action = parsed.optString("action", "finish").lowercase().trim()
            if (action == "finish" || action == "none") {
                val reply = parsed.optString("reply").takeIf { it.isNotBlank() } ?: "Mission complete."
                val elapsed = System.currentTimeMillis() - t0
                _cloudConfig.value = _cloudConfig.value.copy(lastLatencyMs = elapsed, lastError = null)
                respond(reply)
                return true
            }

            val args = parsed.optJSONObject("args") ?: parsed
            val obs = executeAgentTool(stepIdx, action, args, prompt)
            executedAny = true
            if (recentSteps.size >= 3) recentSteps.removeFirst()
            recentSteps.addLast(action)
            lastObservation = "$action => $obs"
        }

        bridge.sendDrive(DriveCommand.STOP)
        respond("On-Device Generative LLM reached max step limit ($maxSteps) and stopped safely.")
        return true
    }

    private fun buildOpenAiTools(): JSONArray {
        return JSONArray().apply {
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "drive")
                        .put("description", "Send direct motor drive command to Titan PCB for a specific duration_ms, then stop automatically.")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("direction", JSONObject().put("type", "string").put("description", "forward, back, left, right, or stop"))
                                        .put("speed", JSONObject().put("type", "integer").put("description", "Motor speed 0 to 100 (default 48)"))
                                        .put("duration_ms", JSONObject().put("type", "integer").put("description", "Duration in milliseconds (e.g. 5000 for 5 seconds)"))
                                )
                                .put("required", JSONArray().put("direction").put("duration_ms"))
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "set_motors")
                        .put("description", "Send direct 4-channel motor values m1..m4 (-100..100) for duration_ms, then stop.")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("m1", JSONObject().put("type", "integer"))
                                        .put("m2", JSONObject().put("type", "integer"))
                                        .put("m3", JSONObject().put("type", "integer"))
                                        .put("m4", JSONObject().put("type", "integer"))
                                        .put("duration_ms", JSONObject().put("type", "integer"))
                                )
                                .put("required", JSONArray().put("m1").put("m2").put("m3").put("m4").put("duration_ms"))
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "ai_scan")
                        .put("description", "Scan ALL active AI models at once (YOLO26 objects, OCR text, Face ID/Expression, Hand Gesture, Color/Line tracker, QR/Tag, Depth, Voice, Ultrasonic, IMU).")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("mode", JSONObject().put("type", "string").put("description", "all, object, ocr, face, gesture, color, line, qr, or depth"))
                                        .put("target", JSONObject().put("type", "string").put("description", "Optional object, text, gesture, color, person, or QR string to match"))
                                        .put("pan_search", JSONObject().put("type", "boolean").put("description", "Pan servo left/right if target is not matched at center"))
                                )
                                .put("required", JSONArray())
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "switch_vision")
                        .put("description", "Activate or switch AI vision models (use 'all' for every AI model simultaneously, or ocr, object, finger, face, face_features, trained_face, color, line, qr, off, or comma-separated list).")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject().put("target", JSONObject().put("type", "string")))
                                .put("required", JSONArray().put("target"))
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "read_sensors")
                        .put("description", "Read all live Titan PCB telemetry (ultrasonic, bumpers, I2C, battery, servos) and mobile sensors (IMU, GPS, mic dB, last voice).")
                        .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject()).put("required", JSONArray()))
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "voice_control")
                        .put("description", "Control Voice AI listening ('start', 'stop', or 'read' latest voice command).")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject().put("action", JSONObject().put("type", "string")))
                                .put("required", JSONArray().put("action"))
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "ocr_scan")
                        .put("description", "Read live camera OCR text and optionally check if it matches match_text.")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("match_text", JSONObject().put("type", "string").put("description", "Optional text/command to match against OCR output"))
                                        .put("pan_search", JSONObject().put("type", "boolean").put("description", "Pan servo left/right if not found in center"))
                                )
                                .put("required", JSONArray())
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "check_camera")
                        .put("description", "Inspect live YOLO26 objects, OCR text, face recognition, and ultrasonic distance.")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject().put("target", JSONObject().put("type", "string").put("description", "Optional object or text to check")))
                                .put("required", JSONArray())
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "patrol_and_watch")
                        .put("description", "Continuously drive forward, avoid obstacles, sweep camera, and watch OCR/objects/face/gesture until a target matches (up to 30 min).")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("ocr_target", JSONObject().put("type", "string"))
                                        .put("object_target", JSONObject().put("type", "string"))
                                        .put("face_target", JSONObject().put("type", "string"))
                                        .put("gesture_target", JSONObject().put("type", "string"))
                                        .put("pan_sweep", JSONObject().put("type", "boolean"))
                                        .put("timeout_sec", JSONObject().put("type", "integer"))
                                )
                                .put("required", JSONArray())
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "follow_target")
                        .put("description", "Lock onto a recognized person or object, keep them centered in camera (pan + steering), look around if lost, and follow until stop gesture (e.g. 5_fingers).")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("face", JSONObject().put("type", "string"))
                                        .put("object", JSONObject().put("type", "string"))
                                        .put("until_gesture", JSONObject().put("type", "string"))
                                        .put("timeout_sec", JSONObject().put("type", "integer"))
                                )
                                .put("required", JSONArray())
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "wait_ms")
                        .put("description", "Wait/pause for ms milliseconds before the next task.")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject().put("ms", JSONObject().put("type", "integer")))
                                .put("required", JSONArray().put("ms"))
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "servo")
                        .put("description", "Move Titan PCB camera servo (direction left/right/center or pan/tilt degrees).")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("direction", JSONObject().put("type", "string"))
                                        .put("pan", JSONObject().put("type", "number"))
                                        .put("tilt", JSONObject().put("type", "number"))
                                )
                                .put("required", JSONArray())
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "led")
                        .put("description", "Set Titan PCB RGB LED color (green, cyan, red, gold, or off).")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject().put("color", JSONObject().put("type", "string")))
                                .put("required", JSONArray().put("color"))
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "beep")
                        .put("description", "Sound Titan PCB buzzer.")
                        .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject()).put("required", JSONArray()))
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "stop")
                        .put("description", "Immediately stop all robot motors.")
                        .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject()).put("required", JSONArray()))
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "send_repl")
                        .put("description", "Execute MicroPython code directly on Titan PCB ESP32-S3.")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject().put("command", JSONObject().put("type", "string")))
                                .put("required", JSONArray().put("command"))
                        )
                )
            )
            put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", "run_blockly")
                        .put("description", "Run a saved Blockly program by name.")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject().put("target", JSONObject().put("type", "string")))
                                .put("required", JSONArray().put("target"))
                        )
                )
            )
        }
    }

    private fun startNavigationWithLogs(command: String, ov: VisionOverlayState, s3Cm: Float, headingDeg: Float) {
        val steps = missionAgent.parseMission(command)
        appendMessage(
            AssistantMessage(
                role = AssistantRole.TOOL,
                text = "Objects=${ov.detectedObjects}, OCR=\"${ov.detectedText.take(40)}\", Ultrasonic=${"%.1f".format(s3Cm)}cm, Heading=${headingDeg.toInt()}°",
                toolBadge = "👁️ SENSOR OBSERVATION"
            )
        )
        appendMessage(
            AssistantMessage(
                role = AssistantRole.TOOL,
                text = "Planned ${steps.size} step(s): " + steps.joinToString(" → ") { it.summary },
                toolBadge = "🔧 AGENT PLAN"
            )
        )
        missionAgent.startMission(command)
        respond(
            "Autonomous mission started (${steps.size} steps). Watching camera OCR, YOLO26 objects, IMU heading & ultrasonic.",
            keepDrivingState = true
        )
    }

    private fun applyLedColor(low: String) {
        when {
            low.contains("red") -> bridge.sendLed(255, 40, 80, true)
            low.contains("green") -> bridge.sendLed(0, 255, 128, true)
            low.contains("gold") || low.contains("yellow") -> bridge.sendLed(255, 214, 0, true)
            low.contains("off") -> bridge.sendLed(0, 0, 0, false)
            else -> bridge.sendLed(0, 229, 255, true)
        }
    }

    private fun extractVisionQueryTarget(low: String): String? {
        val patterns = listOf(
            Regex("""(?:did|do|can|could|would)\s+you\s+(?:see|spot|find|detect|notice)\s+(?:any|a|an|the)?\s*(.+)"""),
            Regex("""(?:is|are)\s+there\s+(?:any|a|an|the)?\s*(.+?)(?:\s+(?:in|on|ahead|front|camera|here).*)?$"""),
            Regex("""(?:check|scan|look)\s+(?:the\s+)?(?:camera\s+)?for\s+(?:any|a|an|the)?\s*(.+)""")
        )
        for (p in patterns) {
            val m = p.find(low) ?: continue
            val raw = m.groupValues[1]
                .replace(Regex("""[?.!,]+$"""), "")
                .replace(Regex("""\s+(?:in\s+front\s+of\s+you|right\s+now|there|here|on\s+camera|in\s+camera|with\s+camera)$"""), "")
                .trim()
            if (raw.isNotEmpty() && raw !in setOf("anything", "something", "nothing", "it")) {
                return raw
            }
        }
        return null
    }

    private suspend fun checkCameraForTarget(target: String) {
        val needle = target.lowercase().trim()
        val singular = needle.removeSuffix("s")
        val aliases = buildSet {
            add(needle)
            if (singular.length >= 3) add(singular)
            if (needle == "phone" || needle == "mobile") add("cell phone")
            if (needle == "human" || needle == "man" || needle == "woman") add("person")
            if (needle == "tv" || needle == "screen") add("monitor")
        }

        fun matchesOverlay(ov: VisionOverlayState): String? {
            val objMatch = ov.detectedObjects.firstOrNull { obj ->
                val o = obj.lowercase()
                aliases.any { a -> o.contains(a) || a.contains(o) }
            }
            if (objMatch != null) return "object detection ($objMatch)"

            val boxMatch = ov.boxes.firstOrNull { box ->
                val lbl = box.label.lowercase()
                aliases.any { a -> lbl.contains(a) }
            }
            if (boxMatch != null) return "camera box (${boxMatch.label})"

            val ocr = ov.detectedText.lowercase()
            if (ocr.isNotBlank() && aliases.any { a -> ocr.contains(a) }) return "OCR sign text"

            val person = ov.recognizedPerson?.lowercase()
            if (person != null && aliases.any { a -> person.contains(a) }) return "face recognition (${ov.recognizedPerson})"
            return null
        }

        appendMessage(
            AssistantMessage(
                role = AssistantRole.TOOL,
                text = "Scanning camera object detection & OCR + Titan PCB servo for '$target'...",
                toolBadge = "🔧 CAMERA + PCB SCAN"
            )
        )

        repeat(4) {
            val hit = matchesOverlay(overlayProvider())
            if (hit != null) {
                bridge.sendLed(0, 255, 128, true)
                bridge.sendBuzzer(1040, 120)
                respond("Yes! I see $target right now via $hit.", tool = "✅ FOUND: $target")
                return
            }
            delay(180)
        }

        val scanAngles = listOf(-35f to "left", 35f to "right", 0f to "center")
        for ((pan, side) in scanAngles) {
            bridge.sendServo(ServoCommand(pan = pan, tilt = 5f))
            delay(320)
            repeat(3) {
                val hit = matchesOverlay(overlayProvider())
                if (hit != null) {
                    bridge.sendLed(0, 255, 128, true)
                    bridge.sendBuzzer(1040, 120)
                    respond(
                        "Yes! I turned my camera $side (${pan.toInt()}°) and detected $target via $hit.",
                        tool = "✅ FOUND ($side): $target"
                    )
                    return
                }
                delay(180)
            }
        }

        val latest = overlayProvider()
        val seen = latest.detectedObjects.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "no objects"
        respond(
            "No, I scanned center, left, and right with my camera and didn't see any $target. Currently I see: $seen.",
            tool = "👁️ SCAN COMPLETE: Not Found"
        )
    }

    private fun respond(text: String, tool: String? = null, keepDrivingState: Boolean = false) {
        if (tool != null) {
            appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = text, toolBadge = tool))
        } else {
            appendMessage(AssistantMessage(role = AssistantRole.ASSISTANT, text = text))
        }
        if (_ttsEnabled.value && ttsReady) {
            _state.value = if (keepDrivingState) AssistantState.DRIVING else AssistantState.SPEAKING
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "titan_reply_${System.currentTimeMillis()}")
        }
        if (!keepDrivingState) {
            scope.launch {
                delay(1200)
                if (!missionAgent.isRunning.value && _state.value == AssistantState.SPEAKING) {
                    _state.value = AssistantState.IDLE
                } else if (_state.value == AssistantState.THINKING) {
                    _state.value = AssistantState.IDLE
                }
            }
        }
    }

    private fun appendMessage(msg: AssistantMessage) {
        _messages.value = (_messages.value + msg).takeLast(30)
    }

    fun shutdown() {
        localLlm.close()
        tts?.stop()
        tts?.shutdown()
    }
}
