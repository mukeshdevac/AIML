package com.titanrover.ai.features.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.ai_engine.agent.AssistantMessage
import com.titanrover.ai.ai_engine.agent.AssistantRole
import com.titanrover.ai.ai_engine.agent.AssistantState
import com.titanrover.ai.ai_engine.agent.CloudLlmConfig
import com.titanrover.ai.ai_engine.agent.CloudLlmPreset
import com.titanrover.ai.ai_engine.agent.LocalLlmStatus
import com.titanrover.ai.ai_engine.agent.OnDeviceGenerativeLlm
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.TitanTelemetry

private data class MissionPreset(val label: String, val command: String)

private val PRESET_MISSIONS = listOf(
    MissionPreset("See any keyboard?", "did you see any keyboard"),
    MissionPreset("What do you see?", "what do you see right now"),
    MissionPreset(
        "Male Restroom → Meeting Hall",
        "go straight until you see male restroom name board then take right go forward until you see meeting hall text once you find meeting hall wait"
    ),
    MissionPreset("Check obstacles", "is the path clear"),
    MissionPreset("Exit Sign → Left", "go straight until you see exit sign then take left and wait"),
    MissionPreset("Beep & Cyan LED", "beep and set led cyan")
)

@Composable
fun RobotAgentScreen(
    assistantState: AssistantState,
    messages: List<AssistantMessage>,
    ttsEnabled: Boolean,
    cloudConfig: CloudLlmConfig,
    localLlmStatus: LocalLlmStatus = LocalLlmStatus.NotDownloaded,
    onDownloadLocalLlm: () -> Unit = {},
    isRunning: Boolean,
    currentStepText: String,
    thoughtLog: List<String>,
    overlayState: VisionOverlayState,
    telemetry: TitanTelemetry,
    phoneSensors: PhoneSensorFrame,
    isVoiceListening: Boolean,
    lastVoiceText: String,
    onToggleVoice: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onStopMission: () -> Unit,
    onToggleTts: () -> Unit,
    onSelectCloudPreset: (CloudLlmPreset) -> Unit,
    onUpdateCloudConfig: (String, String, String, String) -> Unit,
    onClearChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    var promptInput by remember { mutableStateOf("") }
    var showCloudSetup by remember { mutableStateOf(!cloudConfig.isConfigured) }
    var endpointDraft by remember(cloudConfig.endpoint) { mutableStateOf(cloudConfig.endpoint) }
    var keyDraft by remember(cloudConfig.apiKey) { mutableStateOf(cloudConfig.apiKey) }
    var modelDraft by remember(cloudConfig.model) { mutableStateOf(cloudConfig.model) }

    LaunchedEffect(lastVoiceText, isVoiceListening) {
        if (isVoiceListening && lastVoiceText.isNotBlank() && lastVoiceText != "—") {
            promptInput = lastVoiceText
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // ChatGPT-style Pet Dot Orb + Fast Cloud LLM Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0E1621), RoundedCornerShape(14.dp))
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AssistantOrbView(
                state = assistantState,
                micDb = phoneSensors.micDb,
                size = 76.dp,
                onClick = onToggleVoice
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Titan Offline AI",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF00E5FF)
                    )
                    Text(
                        text = assistantState.label,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .background(Color(0xFF1E3A5F), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                val latStr = if (cloudConfig.lastLatencyMs > 0L) " • ${cloudConfig.lastLatencyMs}ms" else ""
                Text(
                    text = if (cloudConfig.isLocalMode) {
                        "On-Device Nano AI (Offline • 0 Rate Limits)$latStr"
                    } else if (cloudConfig.isConfigured) {
                        "${cloudConfig.providerLabel} (${cloudConfig.model})$latStr"
                    } else {
                        "Tap Cloud Setup or select On-Device Nano AI"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (cloudConfig.isConfigured) Color(0xFF00E676) else Color(0xFFFFD600)
                )
                cloudConfig.lastError?.let { err ->
                    Text(text = "Cloud Err: $err", style = MaterialTheme.typography.labelSmall, color = Color(0xFFFF5252))
                }
                Text(
                    text = "OCR=\"${overlayState.detectedText.ifBlank { "—" }.take(24)}\" • ${"%.0f".format(telemetry.sensors.s3Cm)}cm • ${phoneSensors.imu.azimuthDeg.toInt()}°",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFB0BEC5)
                )
            }
        }

        // Voice / Clear controls (100% Offline Mode)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = onToggleTts) {
                Text(if (ttsEnabled) "Voice: ON" else "Voice: Muted", style = MaterialTheme.typography.labelSmall)
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(onClick = onClearChat) {
                Text("Clear", style = MaterialTheme.typography.labelSmall)
            }
        }

        // On-Device Generative LLM Card (MediaPipe Qwen2.5-0.5B-Instruct q8)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF101B28), RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Offline Generative LLM: ${OnDeviceGenerativeLlm.MODEL_NAME}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF00E5FF)
                )
                val statusLabel = when (localLlmStatus) {
                    is LocalLlmStatus.Ready -> "READY"
                    is LocalLlmStatus.Loading -> "LOADING..."
                    is LocalLlmStatus.Downloading -> "${localLlmStatus.progressPct}%"
                    is LocalLlmStatus.Error -> "ERROR"
                    is LocalLlmStatus.NotDownloaded -> "NOT DOWNLOADED"
                }
                val statusColor = when (localLlmStatus) {
                    is LocalLlmStatus.Ready -> Color(0xFF00E676)
                    is LocalLlmStatus.Error -> Color(0xFFFF5252)
                    else -> Color(0xFFFFD600)
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
            when (localLlmStatus) {
                is LocalLlmStatus.NotDownloaded, is LocalLlmStatus.Error -> {
                    if (localLlmStatus is LocalLlmStatus.Error) {
                        Text(
                            text = "Error: ${localLlmStatus.message}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFF5252)
                        )
                    }
                    Button(
                        onClick = onDownloadLocalLlm,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00BFA5), contentColor = Color.Black)
                    ) {
                        Text("Download Offline Generative LLM (~140 MB)", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                }
                is LocalLlmStatus.Downloading -> {
                    LinearProgressIndicator(
                        progress = { (localLlmStatus.progressPct / 100f).coerceIn(0.02f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = Color(0xFF00E676),
                        trackColor = Color(0xFF1E293B)
                    )
                    Text(
                        text = "Downloading ${localLlmStatus.downloadedMb} / ${localLlmStatus.totalMb} MB (${localLlmStatus.progressPct}%)...",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFB0BEC5)
                    )
                }
                is LocalLlmStatus.Loading -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp))
                    Text("Initializing MediaPipe GenAI runtime...", style = MaterialTheme.typography.labelSmall, color = Color(0xFFB0BEC5))
                }
                is LocalLlmStatus.Ready -> {
                    Text(
                        text = "Running 100% on-device via MediaPipe LlmInference (no internet or API key needed).",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF00E676)
                    )
                }
            }
        }

        if (showCloudSetup) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF131D29), RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Select Fast Cloud LLM Provider (Saved Automatically)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF00E5FF)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CloudLlmPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = cloudConfig.providerLabel == preset.label,
                            onClick = { onSelectCloudPreset(preset) },
                            label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                if (!cloudConfig.isLocalMode) {
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = { Text("API Key (Groq / Gemini / OpenAI)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = modelDraft,
                        onValueChange = { modelDraft = it },
                        label = { Text("Model Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = endpointDraft,
                        onValueChange = { endpointDraft = it },
                        label = { Text("Endpoint URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onUpdateCloudConfig(cloudConfig.providerLabel, endpointDraft, keyDraft, modelDraft)
                            showCloudSetup = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save Cloud LLM Config", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Text(
                        text = "Running 100% On-Device (YOLO26n + ML Kit OCR + Face + Hand Gesture + Color/Line + QR + Sensors). No API key or internet required!",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF00E676)
                    )
                }
            }
        }

        // ChatGPT-style Conversation Thread
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0B1017), RoundedCornerShape(12.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            messages.takeLast(8).forEach { msg ->
                val isUser = msg.role == AssistantRole.USER
                val bg = when (msg.role) {
                    AssistantRole.USER -> Color(0xFF1565C0)
                    AssistantRole.TOOL -> Color(0xFF132A2E)
                    AssistantRole.ASSISTANT -> Color(0xFF1A2332)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth(if (isUser) 0.88f else 0.96f)
                        .align(if (isUser) Alignment.End else Alignment.Start)
                        .background(bg, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    msg.toolBadge?.let { badge ->
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00E676)
                        )
                    }
                    Text(
                        text = msg.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White
                    )
                }
            }
        }

        // Quick Prompt Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PRESET_MISSIONS.forEach { preset ->
                AssistChip(
                    onClick = {
                        promptInput = preset.command
                        onSendPrompt(preset.command)
                    },
                    label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        // Message Input + Send / Mic / Stop
        OutlinedTextField(
            value = promptInput,
            onValueChange = { promptInput = it },
            label = { Text("Ask Titan or give a navigation mission...") },
            placeholder = { Text("e.g. did you see any keyboard") },
            minLines = 1,
            maxLines = 3,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val text = promptInput.trim()
                    if (text.isNotEmpty()) {
                        onSendPrompt(text)
                        promptInput = ""
                    }
                },
                enabled = promptInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B0FF)),
                modifier = Modifier.weight(1f)
            ) {
                Text("Send", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onToggleVoice,
                modifier = Modifier.weight(0.75f)
            ) {
                Text(if (isVoiceListening) "Mic: ON" else "Speak")
            }
            if (isRunning) {
                Button(
                    onClick = onStopMission,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252)),
                    modifier = Modifier.weight(0.6f)
                ) {
                    Text("Stop")
                }
            }
        }

        if (isRunning || thoughtLog.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0B0F14), RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Navigation: $currentStepText",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFFFD600)
                )
                Spacer(modifier = Modifier.height(2.dp))
                thoughtLog.takeLast(8).forEach { entry ->
                    Text(
                        text = entry,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFFE0F7FA)
                    )
                }
            }
        }
    }
}
