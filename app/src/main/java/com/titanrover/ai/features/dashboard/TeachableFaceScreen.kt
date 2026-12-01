package com.titanrover.ai.features.dashboard

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.titanrover.ai.ai_engine.teachable.ImportedModelInfo
import com.titanrover.ai.ai_engine.teachable.SavedFaceModel
import com.titanrover.ai.ai_engine.teachable.TeachableModelSnapshot
import com.titanrover.ai.ai_engine.teachable.TrainingProgress

@Composable
fun TeachableFaceScreen(
    snapshot: TeachableModelSnapshot,
    savedModels: List<SavedFaceModel>,
    importedModels: List<ImportedModelInfo>,
    activeExternalModel: ImportedModelInfo?,
    trainingProgress: TrainingProgress,
    trainerStatus: String,
    onAddClass: (String) -> Unit,
    onRemoveClass: (String) -> Unit,
    onCaptureFromCamera: (String) -> Unit,
    onUploadPhotos: (String, List<Uri>) -> Unit,
    onTrainModel: (epochs: Int, learningRate: Float) -> Unit,
    onSaveTrainedModel: (String) -> Unit,
    onLoadSavedModel: (String) -> Unit,
    onDeleteSavedModel: (String) -> Unit,
    onDownloadToStorage: (name: String, modelId: String?) -> Unit,
    onExportToUri: (Uri, String?) -> Unit,
    onImportExternalModel: (Uri) -> Unit,
    onActivateExternalModel: (ImportedModelInfo?) -> Unit,
    onDeleteExternalModel: (String) -> Unit,
    onRunLiveRecognition: () -> Unit
) {
    var newClassName by remember { mutableStateOf("") }
    var saveModelName by remember { mutableStateOf("") }
    var activeUploadClassId by remember { mutableStateOf<String?>(null) }
    var pendingExportModelId by remember { mutableStateOf<String?>(null) }

    val exportFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) onExportToUri(uri, pendingExportModelId)
    }

    val modelFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportExternalModel(uri)
    }
    var selectedEpochs by remember { mutableIntStateOf(60) }
    var selectedLr by remember { mutableFloatStateOf(0.35f) }

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        val targetId = activeUploadClassId
        if (targetId != null && uris.isNotEmpty()) {
            onUploadPhotos(targetId, uris)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "OpenCV LBPH + Neural Weights Face Trainer",
                    style = MaterialTheme.typography.titleSmall,
                    color = TitanColors.CyberCyan,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Add person classes, capture or upload samples, tune epochs & learning rate, then train neural weights.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TitanColors.MutedText
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newClassName,
                        onValueChange = { newClassName = it },
                        label = { Text("Person / Class Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (newClassName.isNotBlank()) {
                                onAddClass(newClassName)
                                newClassName = ""
                            }
                        }
                    ) { Text("+ Add") }
                }
            }
        }

        snapshot.classes.forEach { cls ->
            Card(
                colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
                border = BorderStroke(1.dp, TitanColors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(cls.name, style = MaterialTheme.typography.titleSmall, color = Color.White)
                            Text(
                                text = "${cls.embeddings.size} LBPH/HOG face samples",
                                style = MaterialTheme.typography.bodySmall,
                                color = TitanColors.NeonEmerald
                            )
                        }
                        OutlinedButton(onClick = { onRemoveClass(cls.id) }) {
                            Text("Remove", color = TitanColors.SafetyRed)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onCaptureFromCamera(cls.id) }) {
                            Text("Take Picture (Cam)")
                        }
                        OutlinedButton(onClick = {
                            activeUploadClassId = cls.id
                            galleryPicker.launch("image/*")
                        }) {
                            Text("Upload Photos")
                        }
                    }
                }
            }
        }

        // Advanced Epochs & Learning Rate Training Card
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Training Hyperparameters",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White
                )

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

                Text("Learning Rate: $selectedLr", style = MaterialTheme.typography.labelMedium, color = TitanColors.CyberCyan)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.15f, 0.35f, 0.60f).forEach { lr ->
                        FilterChip(
                            selected = selectedLr == lr,
                            onClick = { selectedLr = lr },
                            label = { Text("$lr") }
                        )
                    }
                }

                if (trainingProgress.isTraining || trainingProgress.currentEpoch > 0) {
                    LinearProgressIndicator(
                        progress = {
                            (trainingProgress.currentEpoch.toFloat() / trainingProgress.totalEpochs.coerceAtLeast(1))
                                .coerceIn(0f, 1f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Epoch ${trainingProgress.currentEpoch}/${trainingProgress.totalEpochs} | Loss: ${"%.3f".format(trainingProgress.loss)} | Acc: ${trainingProgress.accuracyPct.toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = TitanColors.NeonEmerald
                    )
                }

                Text(
                    text = "Model: ${if (snapshot.isTrained) "TRAINED (${snapshot.epochs} epochs, Acc ${snapshot.finalAccuracyPct.toInt()}%)" else "Needs Training"}",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (snapshot.isTrained) TitanColors.NeonEmerald else TitanColors.SolarAmber
                )
                if (trainerStatus.isNotEmpty()) {
                    Text(trainerStatus, style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !trainingProgress.isTraining && snapshot.classes.any { it.embeddings.isNotEmpty() },
                        onClick = { onTrainModel(selectedEpochs, selectedLr) }
                    ) {
                        Text(if (trainingProgress.isTraining) "Training..." else "Train Weights")
                    }
                    Button(
                        enabled = snapshot.isTrained && !trainingProgress.isTraining,
                        colors = ButtonDefaults.buttonColors(containerColor = TitanColors.NeonEmerald, contentColor = Color.Black),
                        onClick = onRunLiveRecognition
                    ) {
                        Text("Run Live Recognition", fontWeight = FontWeight.Bold)
                    }
                }

                if (snapshot.isTrained) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = saveModelName,
                            onValueChange = { saveModelName = it },
                            label = { Text("Save Model As...") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = {
                            onSaveTrainedModel(saveModelName)
                            saveModelName = ""
                        }) { Text("Save") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onDownloadToStorage(saveModelName, null) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Download to Downloads") }
                        OutlinedButton(
                            onClick = {
                                pendingExportModelId = null
                                val fname = saveModelName.trim().ifEmpty { "titan_face_model" } + ".json"
                                exportFilePicker.launch(fname)
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Save As...") }
                    }
                }
            }
        }

        // Import Downloaded OpenCV / ONNX / TFLite / JSON Models
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Import Downloaded AI Models (.onnx / .tflite / .pth / .xml / .json)",
                    style = MaterialTheme.typography.titleSmall,
                    color = TitanColors.CyberCyan
                )
                Text(
                    text = "Active Extractor: ${activeExternalModel?.let { "${it.name} (${it.format})" } ?: "Built-in OpenCV LBPH + HOG"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TitanColors.NeonEmerald
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { modelFilePicker.launch(arrayOf("*/*")) }) {
                        Text("Import Model File")
                    }
                    if (activeExternalModel != null) {
                        OutlinedButton(onClick = { onActivateExternalModel(null) }) {
                            Text("Use Built-in")
                        }
                    }
                }
                importedModels.forEach { mod ->
                    val isSelected = activeExternalModel?.id == mod.id
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(mod.name, color = Color.White, fontWeight = FontWeight.Bold)
                            Text(
                                text = "${mod.format} • ${mod.inputWidth}x${mod.inputHeight}",
                                style = MaterialTheme.typography.labelSmall,
                                color = TitanColors.MutedText
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = {
                                onActivateExternalModel(mod)
                                onRunLiveRecognition()
                            }) { Text(if (isSelected) "Running" else "Run") }
                            OutlinedButton(onClick = { onDeleteExternalModel(mod.id) }) {
                                Text("×", color = TitanColors.SafetyRed)
                            }
                        }
                    }
                }
            }
        }

        // Saved Trained Models Library (Select Already-Trained Model)
        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Saved Trained Models (${savedModels.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = TitanColors.CyberCyan
                )
                if (savedModels.isEmpty()) {
                    Text(
                        text = "No saved models yet. Train a model above and tap Save.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TitanColors.MutedText
                    )
                } else {
                    savedModels.forEach { saved ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(saved.name, color = Color.White, fontWeight = FontWeight.Bold)
                                Text(
                                    text = "${saved.snapshot.classes.size} classes • Acc ${saved.snapshot.finalAccuracyPct.toInt()}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TitanColors.MutedText
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { onLoadSavedModel(saved.id) }) { Text("Select") }
                                OutlinedButton(onClick = { onDownloadToStorage(saved.name, saved.id) }) {
                                    Text("↓", color = TitanColors.CyberCyan)
                                }
                                OutlinedButton(onClick = { onDeleteSavedModel(saved.id) }) {
                                    Text("×", color = TitanColors.SafetyRed)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
