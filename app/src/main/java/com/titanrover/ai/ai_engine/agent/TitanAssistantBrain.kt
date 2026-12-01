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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    GROQ("Groq (Ultra-Fast)", "https://api.groq.com/openai/v1/chat/completions", "openai/gpt-oss-20b"),
    GEMINI("Gemini 2.0 Flash", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-2.0-flash"),
    OPENAI("OpenAI GPT-4o-mini", "https://api.openai.com/v1/chat/completions", "gpt-4o-mini")
}

data class CloudLlmConfig(
    val providerLabel: String = CloudLlmPreset.GROQ.label,
    val endpoint: String = CloudLlmPreset.GROQ.endpoint,
    val apiKey: String = "",
    val model: String = CloudLlmPreset.GROQ.defaultModel,
    val lastLatencyMs: Long = 0L,
    val lastError: String? = null
) {
    val isConfigured: Boolean get() = apiKey.isNotBlank() && endpoint.isNotBlank()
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
        run {
            val rawSavedKey = prefs.getString("apiKey", "") ?: ""
            val useGroqDefault = rawSavedKey.isBlank() || rawSavedKey.startsWith("AQ.")
            val savedKey = if (useGroqDefault) {
                ""
            } else rawSavedKey
            val isGroqKey = savedKey.startsWith("gsk_")
            val rawEndpoint = prefs.getString("endpoint", CloudLlmPreset.GROQ.endpoint) ?: CloudLlmPreset.GROQ.endpoint
            val rawModel = prefs.getString("model", CloudLlmPreset.GROQ.defaultModel) ?: CloudLlmPreset.GROQ.defaultModel
            val savedProvider = if (useGroqDefault || isGroqKey) CloudLlmPreset.GROQ.label
            else prefs.getString("provider", CloudLlmPreset.GROQ.label) ?: CloudLlmPreset.GROQ.label
            val savedEndpoint = if (useGroqDefault || (isGroqKey && !rawEndpoint.contains("groq.com"))) CloudLlmPreset.GROQ.endpoint
            else rawEndpoint
            val savedModel = if (useGroqDefault || (isGroqKey && (rawModel.contains("gemini") || rawModel.contains("gpt-4") || rawModel == "llama-3.1-8b-instant"))) {
                CloudLlmPreset.GROQ.defaultModel
            } else rawModel.ifBlank { CloudLlmPreset.GROQ.defaultModel }
            prefs.edit()
                .putString("provider", savedProvider)
                .putString("endpoint", savedEndpoint)
                .putString("apiKey", savedKey)
                .putString("model", savedModel)
                .apply()
            CloudLlmConfig(
                providerLabel = savedProvider,
                endpoint = savedEndpoint,
                apiKey = savedKey,
                model = savedModel
            )
        }
    )
    val cloudConfig: StateFlow<CloudLlmConfig> = _cloudConfig.asStateFlow()

    private val _messages = MutableStateFlow(
        listOf(
            AssistantMessage(
                role = AssistantRole.ASSISTANT,
                text = "Hi! I'm Titan, connected to Groq Fast Cloud AI (openai/gpt-oss-20b). Ask me anything, check my camera, or give me a navigation mission!"
            )
        )
    )
    val messages: StateFlow<List<AssistantMessage>> = _messages.asStateFlow()

    private val chatHistory = ArrayList<Pair<String, String>>()

    private val _ttsEnabled = MutableStateFlow(true)
    val ttsEnabled: StateFlow<Boolean> = _ttsEnabled.asStateFlow()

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

    fun sendUserMessage(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        appendMessage(AssistantMessage(role = AssistantRole.USER, text = prompt))

        scope.launch {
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

        // 2. Try Fast Cloud LLM if API key is configured
        val cfg = _cloudConfig.value
        if (cfg.isConfigured) {
            val cloudHandled = callFastCloudLlm(cfg, prompt, ov, tel.sensors.s3Cm, tel.sensors.s1, tel.sensors.s2, tel.batteryVolts, ph.imu.azimuthDeg)
            if (cloudHandled) return
        }

        // 3. Offline / Unconfigured Hardware & Navigation Fallback
        val looksLikeNavigation = low.contains("until") || low.contains("untill") ||
            low.contains("name board") || low.contains("sign") || low.contains("text") ||
            low.contains("then") || low.contains("find ") ||
            ((low.contains("go ") || low.contains("drive ") || low.contains("move ")) &&
                (low.contains("right") || low.contains("left") || low.contains("wait")))
        if (looksLikeNavigation) {
            startNavigationWithLogs(prompt, ov, tel.sensors.s3Cm, ph.imu.azimuthDeg)
            return
        }

        val targetQuery = extractVisionQueryTarget(low)
        if (targetQuery != null) {
            checkCameraForTarget(targetQuery)
            return
        }

        if (low.contains("what do you see") || low.contains("see anything") ||
            low.contains("around you") || low.contains("describe") || low.contains("camera")
        ) {
            val ocr = ov.detectedText.ifBlank { "no text signs" }
            val objs = ov.detectedObjects.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "no objects"
            val face = ov.recognizedPerson ?: "no known person"
            respond(
                "I see objects: $objs. OCR text: \"$ocr\". Person: $face. Ultrasonic: ${"%.1f".format(tel.sensors.s3Cm)} cm.",
                tool = "👁️ Camera & Sensors"
            )
            return
        }

        if (low.contains("beep") || low.contains("horn")) {
            bridge.sendBuzzer(980, 220)
            respond("Beep!", tool = "🔧 Titan PCB Buzzer")
            return
        }

        if (low.contains("led") || low.contains("light")) {
            applyLedColor(low)
            respond("Updated Titan PCB LED.", tool = "🔧 Titan PCB LED")
            return
        }

        val hint = if (!cfg.isConfigured) {
            "Tap 'Cloud Setup' and paste a free Groq / Gemini / OpenAI API key for fast conversational AI! Right now ultrasonic is ${"%.1f".format(tel.sensors.s3Cm)} cm."
        } else {
            "Cloud request failed (${cfg.lastError ?: "offline"}). Ultrasonic is ${"%.1f".format(tel.sensors.s3Cm)} cm."
        }
        respond(hint)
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
                You are Titan, an embodied AI robot assistant with full access to the entire TitanRoverAI Android app, camera, all mobile sensors, and Titan PCB hardware.
                Live Camera & AI Vision (Active: $activeProj):
                - YOLO26 Objects: ${ov.detectedObjects}
                - Multi-Lens Depth Map: ${ov.depthObjects.joinToString(", ") { "#${it.anchorId} ${it.label}${it.appearanceTag?.let { a -> "($a)" } ?: ""}@${"%.2f".format(it.distanceMeters)}m (az=${it.worldAzimuthDeg.toInt()}°)" }.ifEmpty { "none" }} (Fixated: ${ov.fixatedObjectLabel ?: "none"}, Zoom: ${"%.1f".format(ov.activeZoomRatio)}x)
                - Camera OCR Text: "${ov.detectedText.take(150)}"
                - Person: ${ov.recognizedPerson ?: "none"}, Expression: ${ov.faceFeatureLabel ?: "none"}, Hand Gesture: ${ov.gestureLabel ?: "none"}
                All Mobile Sensors:
                - IMU: pitch=${"%.1f".format(ph.imu.pitchDeg)}°, roll=${"%.1f".format(ph.imu.rollDeg)}°, compass=${ph.imu.azimuthDeg.toInt()}°, accel=(${"%.2f".format(ph.imu.accelX)},${"%.2f".format(ph.imu.accelY)},${"%.2f".format(ph.imu.accelZ)}), gyro=(${"%.2f".format(ph.imu.gyroX)},${"%.2f".format(ph.imu.gyroY)},${"%.2f".format(ph.imu.gyroZ)})
                - GPS: fix=${ph.gps.hasFix}, lat=${ph.gps.latitude}, lon=${ph.gps.longitude}, alt=${"%.1f".format(ph.gps.altitudeM)}m, speed=${"%.2f".format(ph.gps.speedMps)}m/s
                - Mic: ${"%.1f".format(ph.micDb)} dBFS | Phone Battery: ${ph.battery.levelPct}% (${"%.1f".format(ph.battery.tempC)}°C, charging=${ph.battery.isCharging})
                Titan PCB & App State:
                - USB: $usbState, E-Stop: $estop, Rover Battery: ${"%.2f".format(batteryVolts)}V, Ultrasonic: ${"%.1f".format(s3Cm)}cm, Bumpers: L=$s1 R=$s2, Servos: pan=${tel.servos.pan} tilt=${tel.servos.tilt}
                - Network: ${net.quality} | Recording Log: $isRecording | Last Voice: "$lastVoice"
                - Trained Faces: $facesTrained | Trained Voices: $voicesTrained | Blockly Programs: $blocklyNames
                You can call any tool via function calling, or answer naturally using any of the live app/sensor data above.
            """.trimIndent()

            val msgs = JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", sysPrompt))
                for ((u, a) in chatHistory.takeLast(4)) {
                    put(JSONObject().put("role", "user").put("content", u))
                    put(JSONObject().put("role", "assistant").put("content", a))
                }
                put(JSONObject().put("role", "user").put("content", prompt))
            }

            val isVertexKey = cfg.apiKey.startsWith("AQ.")
            val content = if (isVertexKey) {
                val modelId = if (cfg.model.contains("gemini")) cfg.model else "gemini-2.5-flash"
                val url = "https://aiplatform.googleapis.com/v1/publishers/google/models/$modelId:generateContent?key=${cfg.apiKey}"
                val vBody = JSONObject().apply {
                    put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysPrompt))))
                    put(
                        "contents",
                        JSONArray().apply {
                            for ((u, a) in chatHistory.takeLast(4)) {
                                put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", u))))
                                put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", a))))
                            }
                            put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt))))
                        }
                    )
                }.toString()
                val req = Request.Builder()
                    .url(url)
                    .post(vBody.toRequestBody("application/json".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        _cloudConfig.value = cfg.copy(lastError = "Vertex HTTP ${resp.code}")
                        return@withContext false
                    }
                    val raw = resp.body?.string().orEmpty()
                    JSONObject(raw)
                        .getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")
                        .trim()
                }
            } else {
                val body = JSONObject().apply {
                    put("model", cfg.model)
                    put("temperature", 0.2)
                    put("max_tokens", 450)
                    put("tool_choice", "auto")
                    put("tools", buildOpenAiTools())
                    put("messages", msgs)
                }.toString()

                val req = Request.Builder()
                    .url(cfg.endpoint)
                    .addHeader("Authorization", "Bearer ${cfg.apiKey}")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body?.string()?.take(140).orEmpty()
                        _cloudConfig.value = cfg.copy(lastError = "HTTP ${resp.code}: $errBody")
                        return@withContext false
                    }
                    val raw = resp.body?.string().orEmpty()
                    val msgObj = JSONObject(raw)
                        .getJSONArray("choices")
                        .getJSONObject(0)
                        .getJSONObject("message")

                    val nativeReasoning = msgObj.optString("reasoning").takeIf { it.isNotBlank() }
                    val toolCalls = msgObj.optJSONArray("tool_calls")
                    if (toolCalls != null && toolCalls.length() > 0) {
                        val fn = toolCalls.getJSONObject(0).getJSONObject("function")
                        val fnName = fn.getString("name")
                        val fnArgs = runCatching { JSONObject(fn.optString("arguments", "{}")) }.getOrNull() ?: JSONObject()
                        JSONObject().apply {
                            if (nativeReasoning != null) put("thought", nativeReasoning)
                            put("action", fnName)
                            put("target", fnArgs.optString("target", fnArgs.optString("direction", fnArgs.optString("color", ""))))
                            put("command", fnArgs.optString("command", prompt))
                            put("reply", "Executing $fnName...")
                        }.toString()
                    } else {
                        val text = msgObj.optString("content", "").trim()
                        if (nativeReasoning != null && !text.trimStart().startsWith("{")) {
                            JSONObject().apply {
                                put("thought", nativeReasoning)
                                put("reply", text)
                                put("action", "none")
                            }.toString()
                        } else {
                            text
                        }
                    }
                }
            }

                val latency = System.currentTimeMillis() - t0
                _cloudConfig.value = cfg.copy(lastLatencyMs = latency, lastError = null)

                val parsed = runCatching {
                    val s = content.indexOf('{')
                    val e = content.lastIndexOf('}')
                    if (s >= 0 && e > s) JSONObject(content.substring(s, e + 1)) else null
                }.getOrNull()

                val thought = parsed?.optString("thought")?.takeIf { it.isNotBlank() }
                if (thought != null) {
                    appendMessage(AssistantMessage(role = AssistantRole.TOOL, text = thought, toolBadge = "🧠 THOUGHT (${latency}ms)"))
                }

                val reply = parsed?.optString("reply")?.takeIf { it.isNotBlank() } ?: content
                val action = parsed?.optString("action", "none")?.lowercase() ?: "none"
                val target = parsed?.optString("target", "") ?: ""
                val cmd = parsed?.optString("command", prompt)?.takeIf { it.isNotBlank() } ?: prompt

                chatHistory.add(prompt to reply)
                if (chatHistory.size > 6) chatHistory.removeAt(0)

                when (action) {
                    "check_camera" -> {
                        val q = target.ifBlank { extractVisionQueryTarget(prompt.lowercase()) ?: prompt }
                        checkCameraForTarget(q)
                    }
                    "navigate" -> startNavigationWithLogs(cmd, ov, s3Cm, headingDeg)
                    "drive" -> {
                        when (target.lowercase()) {
                            "back", "reverse" -> bridge.sendDrive(DriveCommand.arcade(-38, 0))
                            "left" -> bridge.sendDrive(DriveCommand.arcade(0, -48))
                            "right" -> bridge.sendDrive(DriveCommand.arcade(0, 48))
                            else -> bridge.sendDrive(DriveCommand.arcade(42, 0))
                        }
                        delay(750)
                        bridge.sendDrive(DriveCommand.STOP)
                        respond(reply, tool = "🔧 Drive: $target")
                    }
                    "servo" -> {
                        val pan = when (target.lowercase()) {
                            "left" -> -45f
                            "right" -> 45f
                            else -> 0f
                        }
                        bridge.sendServo(ServoCommand(pan = pan, tilt = 5f))
                        respond(reply, tool = "🔧 Servo: $target")
                    }
                    "led" -> {
                        applyLedColor(target.lowercase())
                        respond(reply, tool = "🔧 LED: $target")
                    }
                    "beep" -> {
                        bridge.sendBuzzer(980, 220)
                        respond(reply, tool = "🔧 Buzzer")
                    }
                    "stop" -> {
                        missionAgent.stopMission()
                        bridge.sendDrive(DriveCommand.STOP)
                        respond(reply, tool = "🔧 Motor STOP")
                    }
                    "switch_vision" -> {
                        val res = onAppAction("switch_vision", target)
                        respond(res, tool = "👁️ Vision Mode: $target")
                    }
                    "run_blockly" -> {
                        val res = onAppAction("run_blockly", target)
                        respond(res, tool = "🧩 Blockly: $target")
                    }
                    "record_log" -> {
                        val res = onAppAction("record_log", target)
                        respond(res, tool = "⏺️ Logger: $target")
                    }
                    "send_repl" -> {
                        val res = onAppAction("send_repl", cmd)
                        respond(res, tool = "💻 MicroPython: $cmd")
                    }
                    else -> respond(reply)
                }
                true
        } catch (e: Exception) {
            _cloudConfig.value = cfg.copy(lastError = e.message ?: "Network error")
            false
        }
    }

    private fun buildOpenAiTools(): JSONArray {
        fun tool(name: String, desc: String, paramName: String? = null, paramDesc: String = ""): JSONObject {
            val props = JSONObject()
            val req = JSONArray()
            if (paramName != null) {
                props.put(paramName, JSONObject().put("type", "string").put("description", paramDesc))
                req.put(paramName)
            }
            return JSONObject().put("type", "function").put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", desc)
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put("properties", props)
                            .put("required", req)
                    )
            )
        }
        return JSONArray().apply {
            put(tool("check_camera", "Scan camera YOLO26 + OCR and pan Titan PCB servo to find an object, sign, or person", "target", "Object or text to search for"))
            put(tool("navigate", "Start autonomous multi-step robot driving mission", "command", "Navigation instruction"))
            put(tool("drive", "Move robot briefly", "direction", "forward, back, left, or right"))
            put(tool("servo", "Pan Titan PCB camera servo", "direction", "left, right, or center"))
            put(tool("led", "Set Titan PCB RGB LED color", "color", "green, cyan, red, gold, or off"))
            put(tool("beep", "Sound Titan PCB buzzer"))
            put(tool("stop", "Emergency stop all robot motors"))
            put(tool("switch_vision", "Switch camera AI mode", "target", "agent, object, finger, face, trained_face, or off"))
            put(tool("run_blockly", "Run a saved Blockly program by name", "target", "Program name"))
            put(tool("record_log", "Start or stop telemetry session recording", "target", "start or stop"))
            put(tool("send_repl", "Execute MicroPython code on Titan PCB ESP32-S3", "command", "Python code snippet"))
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
        tts?.stop()
        tts?.shutdown()
    }
}
