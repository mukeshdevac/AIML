package com.titanrover.ai.features.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.titanrover.ai.ai_engine.teachable.TrainingProgress
import com.titanrover.ai.ai_engine.voice.TeachableVoiceSnapshot

/**
 * Dedicated Voice AI & Custom Voice Training tab (completely independent of Camera).
 */
@Composable
fun VoiceStudioScreen(
    isListening: Boolean,
    lastVoiceCommand: String,
    useCustomVoiceClassifier: Boolean,
    voiceSnapshot: TeachableVoiceSnapshot,
    trainingProgress: TrainingProgress,
    voiceTrainerStatus: String,
    onToggleListening: () -> Unit,
    onToggleCustomClassifier: (Boolean) -> Unit,
    onAddVoiceClass: (String) -> Unit,
    onRemoveVoiceClass: (String) -> Unit,
    onRecordSample: (String) -> Unit,
    onTrainVoiceModel: (Int) -> Unit
) {
    var newClassName by remember { mutableStateOf("") }
    var selectedEpochs by remember { mutableIntStateOf(60) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Moonshine Tiny Live ASR Card
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Moonshine Tiny Offline Voice AI",
                    style = MaterialTheme.typography.titleSmall,
                    color = TitanColors.CyberCyan,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Speak commands ('forward', 'stop', 'beep') offline — works directly with Blockly without camera.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TitanColors.MutedText
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isListening) TitanColors.SafetyRed else TitanColors.NeonEmerald,
                            contentColor = if (isListening) Color.White else Color.Black
                        ),
                        onClick = onToggleListening
                    ) {
                        Text(if (isListening) "Stop Mic" else "Start Listening", fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = if (lastVoiceCommand.isNotEmpty()) "\"$lastVoiceCommand\"" else if (isListening) "Listening..." else "Mic Off",
                        style = MaterialTheme.typography.titleSmall,
                        color = TitanColors.CyberCyan
                    )
                }

                if (voiceSnapshot.isTrained) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Use My Trained Voice Model", style = MaterialTheme.typography.bodySmall, color = Color.White)
                        Switch(checked = useCustomVoiceClassifier, onCheckedChange = onToggleCustomClassifier)
                    }
                }
            }
        }

        // Train Custom Voice Command Classes Card
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Train Custom Voice / Sound Model",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newClassName,
                        onValueChange = { newClassName = it },
                        label = { Text("Command / Sound Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        if (newClassName.isNotBlank()) {
                            onAddVoiceClass(newClassName)
                            newClassName = ""
                        }
                    }) { Text("+ Add") }
                }
            }
        }

        voiceSnapshot.classes.forEach { cls ->
            Card(
                colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
                border = BorderStroke(1.dp, TitanColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(cls.name, color = Color.White, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${cls.embeddings.size} audio samples",
                            style = MaterialTheme.typography.labelSmall,
                            color = TitanColors.NeonEmerald
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { onRecordSample(cls.id) }) { Text("Record 1.2s") }
                        OutlinedButton(onClick = { onRemoveVoiceClass(cls.id) }) {
                            Text("×", color = TitanColors.SafetyRed)
                        }
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Epochs: $selectedEpochs", style = MaterialTheme.typography.labelMedium, color = TitanColors.CyberCyan)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60, 100).forEach { ep ->
                        FilterChip(
                            selected = selectedEpochs == ep,
                            onClick = { selectedEpochs = ep },
                            label = { Text("$ep") }
                        )
                    }
                }
                if (trainingProgress.isTraining || trainingProgress.currentEpoch > 0) {
                    LinearProgressIndicator(
                        progress = { (trainingProgress.currentEpoch.toFloat() / trainingProgress.totalEpochs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Epoch ${trainingProgress.currentEpoch}/${trainingProgress.totalEpochs} | Loss: ${"%.3f".format(trainingProgress.loss)} | Acc: ${trainingProgress.accuracyPct.toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = TitanColors.NeonEmerald
                    )
                }
                if (voiceTrainerStatus.isNotEmpty()) {
                    Text(voiceTrainerStatus, style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                }
                Button(
                    enabled = !trainingProgress.isTraining && voiceSnapshot.classes.any { it.embeddings.isNotEmpty() },
                    onClick = { onTrainVoiceModel(selectedEpochs) }
                ) {
                    Text(if (trainingProgress.isTraining) "Training..." else "Train Voice Model")
                }
            }
        }
    }
}
