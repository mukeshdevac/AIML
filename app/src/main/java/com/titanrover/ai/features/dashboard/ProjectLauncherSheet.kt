package com.titanrover.ai.features.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.RadioButton
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.titanrover.ai.ai_engine.AiCapability
import com.titanrover.ai.ai_engine.AiModelOption
import com.titanrover.ai.ai_engine.RoverProject
import com.titanrover.ai.cloud_sync.CloudApiConfig
import com.titanrover.ai.cloud_sync.CloudApiProvider
import com.titanrover.ai.cloud_sync.CloudVisionResult
import com.titanrover.ai.cloud_sync.StreamTransport
import com.titanrover.ai.cloud_sync.StreamerState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectLauncherSheet(
    projects: List<RoverProject>,
    activeProject: RoverProject?,
    aiModels: List<AiModelOption>,
    selectedAiModel: AiModelOption,
    enabledCapabilities: Set<AiCapability>,
    isMockMode: Boolean,
    streamerState: StreamerState,
    cloudApiConfig: CloudApiConfig,
    cloudVisionResult: CloudVisionResult?,
    isCloudAnalyzing: Boolean,
    onSelectAiModel: (AiModelOption) -> Unit,
    onToggleCapability: (AiCapability) -> Unit,
    onLaunchSelectedAiModel: () -> Unit,
    onStartProject: (RoverProject) -> Unit,
    onStopProject: () -> Unit,
    onToggleMockMode: (Boolean) -> Unit,
    onConnectUsb: () -> Unit,
    onStartStream: (String, StreamTransport, Boolean) -> Unit,
    onStopStream: () -> Unit,
    onUpdateCloudApiConfig: (CloudApiConfig) -> Unit,
    onAnalyzeKeyframe: () -> Unit
) {
    var wsEndpoint by remember { mutableStateOf(streamerState.endpoint) }
    var remoteControl by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Hardware / Simulator Mode", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Mock / Simulator (No Titan Hardware)")
                    Switch(checked = isMockMode, onCheckedChange = onToggleMockMode)
                }
                if (!isMockMode) {
                    OutlinedButton(onClick = onConnectUsb) {
                        Text("Connect / Request USB OTG")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("AI Models (Single & Multi-Function)", style = MaterialTheme.typography.titleSmall)
                aiModels.forEach { model ->
                    val isSelected = model.id == selectedAiModel.id
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSelectAiModel(model) }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${model.name} [${model.capabilities.size} fn]",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "${model.runtime.label} • ${if (model.offlineCapable) "Offline" else "Hybrid"} — ${model.description}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                        }
                    }
                }

                Text(
                    text = "Active Functions for ${selectedAiModel.name}:",
                    style = MaterialTheme.typography.labelMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    selectedAiModel.capabilities.forEach { cap ->
                        FilterChip(
                            selected = cap in enabledCapabilities,
                            onClick = { onToggleCapability(cap) },
                            label = { Text(cap.label) }
                        )
                    }
                }

                val isModelRunning = activeProject?.id == "ai_model_${selectedAiModel.id}"
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isModelRunning) {
                        OutlinedButton(onClick = onStopProject) { Text("Stop AI Model") }
                    } else {
                        Button(onClick = onLaunchSelectedAiModel) { Text("Run Selected AI Model") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Modular AI & Navigation Projects", style = MaterialTheme.typography.titleSmall)
                projects.forEach { proj ->
                    val running = activeProject?.id == proj.id
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(proj.name, style = MaterialTheme.typography.bodyMedium)
                            Text(proj.description, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                        }
                        if (running) {
                            OutlinedButton(onClick = onStopProject) { Text("Stop") }
                        } else {
                            Button(onClick = { onStartProject(proj) }) { Text("Launch") }
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Cloud Sync & Async Vision", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = wsEndpoint,
                    onValueChange = { wsEndpoint = it },
                    label = { Text("WebSocket / MQTT Endpoint") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Allow Remote Control (Auto-Pauses on Lag)")
                    Switch(checked = remoteControl, onCheckedChange = { remoteControl = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (streamerState.enabled) {
                        OutlinedButton(onClick = onStopStream) { Text("Stop Stream") }
                    } else {
                        Button(onClick = {
                            val transport = if (wsEndpoint.startsWith("tcp://") || wsEndpoint.startsWith("ssl://")) {
                                StreamTransport.MQTT
                            } else {
                                StreamTransport.WEBSOCKET
                            }
                            onStartStream(wsEndpoint, transport, remoteControl)
                        }) { Text("Start Telemetry Stream") }
                    }
                }
                if (streamerState.pausedForLatency) {
                    Text("Stream paused: high latency or offline", color = Color(0xFFFFB300), style = MaterialTheme.typography.labelSmall)
                }

                Text("Cloud AI API (Hugging Face / Gemini / Custom)", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CloudApiProvider.entries.forEach { provider ->
                        FilterChip(
                            selected = cloudApiConfig.provider == provider,
                            onClick = {
                                onUpdateCloudApiConfig(
                                    cloudApiConfig.copy(
                                        provider = provider,
                                        endpointUrl = provider.defaultEndpoint
                                    )
                                )
                            },
                            label = { Text(provider.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = cloudApiConfig.endpointUrl,
                    onValueChange = { onUpdateCloudApiConfig(cloudApiConfig.copy(endpointUrl = it)) },
                    label = { Text("API Endpoint / Model URL") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = cloudApiConfig.apiKey,
                    onValueChange = { onUpdateCloudApiConfig(cloudApiConfig.copy(apiKey = it)) },
                    label = { Text("API Key (Bearer / Gemini Key)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                if (cloudApiConfig.provider == CloudApiProvider.GEMINI_VISION) {
                    OutlinedTextField(
                        value = cloudApiConfig.prompt,
                        onValueChange = { onUpdateCloudApiConfig(cloudApiConfig.copy(prompt = it)) },
                        label = { Text("Vision Prompt") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
                Button(
                    enabled = !isCloudAnalyzing,
                    onClick = onAnalyzeKeyframe
                ) {
                    Text(if (isCloudAnalyzing) "Analyzing..." else "Test Cloud API (Keyframe)")
                }
                cloudVisionResult?.let { res ->
                    Text(
                        text = res.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (res.success) Color(0xFF80CBC4) else Color(0xFFFFB300)
                    )
                }
            }
        }
    }
}

