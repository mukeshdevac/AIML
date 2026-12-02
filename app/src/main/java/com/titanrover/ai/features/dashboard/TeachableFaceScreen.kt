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
import com.titanrover.ai.ai_engine.teachable.SavedObjectModel
import com.titanrover.ai.ai_engine.teachable.TeachableModelSnapshot
import com.titanrover.ai.ai_engine.teachable.TeachableObjectSnapshot
import com.titanrover.ai.ai_engine.teachable.TrainingProgress

private data class TrainerClassItem(
    val id: String,
    val name: String,
    val sampleCount: Int
)

private data class SavedModelItem(
    val id: String,
    val name: String,
    val classCount: Int,
    val accuracyPct: Float
)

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
    onRunLiveRecognition: () -> Unit,
    objectSnapshot: TeachableObjectSnapshot = TeachableObjectSnapshot(),
    savedObjectModels: List<SavedObjectModel> = emptyList(),
    objectTrainingProgress: TrainingProgress = TrainingProgress(),
    objectTrainerStatus: String = "",
    onAddObjectClass: (String) -> Unit = {},
    onRemoveObjectClass: (String) -> Unit = {},
    onCaptureObjectFromCamera: (String) -> Unit = {},
    onUploadObjectPhotos: (String, List<Uri>) -> Unit = { _, _ -> },
    onTrainObjectModel: (epochs: Int, learningRate: Float) -> Unit = { _, _ -> },
    onSaveTrainedObjectModel: (String) -> Unit = {},
    onLoadSavedObjectModel: (String) -> Unit = {},
    onDeleteSavedObjectModel: (String) -> Unit = {},
    onDownloadObjectToStorage: (name: String, modelId: String?) -> Unit = { _, _ -> },
    onExportObjectToUri: (Uri, String?) -> Unit = { _, _ -> },
    onRunObjectLiveRecognition: () -> Unit = {}
) {
    var trainerMode by remember { mutableIntStateOf(0) } // 0 = Face Recognition, 1 = Object Detection
    val isObjectMode = trainerMode == 1

    var newClassName by remember { mutableStateOf("") }
    var saveModelName by remember { mutableStateOf("") }
    var activeUploadClassId by remember { mutableStateOf<String?>(null) }
    var pendingExportModelId by remember { mutableStateOf<String?>(null) }

    val exportFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            if (isObjectMode) onExportObjectToUri(uri, pendingExportModelId)
            else onExportToUri(uri, pendingExportModelId)
        }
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
            if (isObjectMode) onUploadObjectPhotos(targetId, uris)
            else onUploadPhotos(targetId, uris)
        }
    }

    val activeClasses = if (isObjectMode) {
        objectSnapshot.classes.map { TrainerClassItem(it.id, it.name, it.embeddings.size) }
    } else {
        snapshot.classes.map { TrainerClassItem(it.id, it.name, it.embeddings.size) }
    }
    val activeSavedModels = if (isObjectMode) {
        savedObjectModels.map { SavedModelItem(it.id, it.name, it.snapshot.classes.size, it.snapshot.finalAccuracyPct) }
    } else {
        savedModels.map { SavedModelItem(it.id, it.name, it.snapshot.classes.size, it.snapshot.finalAccuracyPct) }
    }
    val activeProgress = if (isObjectMode) objectTrainingProgress else trainingProgress
    val activeStatus = if (isObjectMode) objectTrainerStatus else trainerStatus
    val activeIsTrained = if (isObjectMode) objectSnapshot.isTrained else snapshot.isTrained
    val activeEpochs = if (isObjectMode) objectSnapshot.epochs else snapshot.epochs
    val activeAcc = if (isObjectMode) objectSnapshot.finalAccuracyPct else snapshot.finalAccuracyPct

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 2-Option Trainer Mode Switcher: Face Recognition vs Object Detection
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = trainerMode == 0,
                onClick = { trainerMode = 0 },
                label = { Text("Face Recognition", fontWeight = FontWeight.Bold) },
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = trainerMode == 1,
                onClick = { trainerMode = 1 },
                label = { Text("Object Detection", fontWeight = FontWeight.Bold) },
                modifier = Modifier.weight(1f)
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = TitanColors.CardSurface),
            border = BorderStroke(1.dp, TitanColors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (isObjectMode) {
                        "Custom Object Detection Trainer (Visual Classifier)"
                    } else {
                        "OpenCV LBPH + Neural Weights Face Trainer"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = TitanColors.CyberCyan,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isObjectMode) {
                        "Add object classes, capture or upload photos, train weights, save by Model Name — saved models appear as blocks in Blockly!"
                    } else {
                        "Add person classes, capture or upload samples, tune epochs & learning rate, then train neural weights."
                    },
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
                        label = { Text(if (isObjectMode) "Object Class Name" else "Person / Class Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (newClassName.isNotBlank()) {
                                if (isObjectMode) onAddObjectClass(newClassName) else onAddClass(newClassName)
                                newClassName = ""
                            }
                        }
                    ) { Text("+ Add") }
                }
            }
        }

        activeClasses.forEach { cls ->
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
                                text = if (isObjectMode) "${cls.sampleCount} object samples" else "${cls.sampleCount} LBPH/HOG face samples",
                                style = MaterialTheme.typography.bodySmall,
                                color = TitanColors.NeonEmerald
                            )
                        }
                        OutlinedButton(onClick = {
                            if (isObjectMode) onRemoveObjectClass(cls.id) else onRemoveClass(cls.id)
                        }) {
                            Text("Remove", color = TitanColors.SafetyRed)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            if (isObjectMode) onCaptureObjectFromCamera(cls.id) else onCaptureFromCamera(cls.id)
                        }) {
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

                if (activeProgress.isTraining || activeProgress.currentEpoch > 0) {
                    LinearProgressIndicator(
                        progress = {
                            (activeProgress.currentEpoch.toFloat() / activeProgress.totalEpochs.coerceAtLeast(1))
                                .coerceIn(0f, 1f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Epoch ${activeProgress.currentEpoch}/${activeProgress.totalEpochs} | Loss: ${"%.3f".format(activeProgress.loss)} | Acc: ${activeProgress.accuracyPct.toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = TitanColors.NeonEmerald
                    )
                }

                Text(
                    text = "Model: ${if (activeIsTrained) "TRAINED ($activeEpochs epochs, Acc ${activeAcc.toInt()}%)" else "Needs Training"}",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (activeIsTrained) TitanColors.NeonEmerald else TitanColors.SolarAmber
                )
                if (activeStatus.isNotEmpty()) {
                    Text(activeStatus, style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !activeProgress.isTraining && activeClasses.any { it.sampleCount > 0 },
                        onClick = {
                            if (isObjectMode) onTrainObjectModel(selectedEpochs, selectedLr)
                            else onTrainModel(selectedEpochs, selectedLr)
                        }
                    ) {
                        Text(if (activeProgress.isTraining) "Training..." else "Train Weights")
                    }
                    Button(
                        enabled = activeIsTrained && !activeProgress.isTraining,
                        colors = ButtonDefaults.buttonColors(containerColor = TitanColors.NeonEmerald, contentColor = Color.Black),
                        onClick = {
                            if (isObjectMode) onRunObjectLiveRecognition() else onRunLiveRecognition()
                        }
                    ) {
                        Text(if (isObjectMode) "Run Live Object AI" else "Run Live Recognition", fontWeight = FontWeight.Bold)
                    }
                }

                if (activeIsTrained) {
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
                            if (isObjectMode) onSaveTrainedObjectModel(saveModelName) else onSaveTrainedModel(saveModelName)
                            saveModelName = ""
                        }) { Text("Save") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (isObjectMode) onDownloadObjectToStorage(saveModelName, null)
                                else onDownloadToStorage(saveModelName, null)
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Download to Downloads") }
                        OutlinedButton(
                            onClick = {
                                pendingExportModelId = null
                                val defaultPrefix = if (isObjectMode) "titan_object_model" else "titan_face_model"
                                val fname = saveModelName.trim().ifEmpty { defaultPrefix } + ".json"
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
                    text = if (isObjectMode) "Saved Object Models (${activeSavedModels.size})" else "Saved Face Models (${activeSavedModels.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = TitanColors.CyberCyan
                )
                if (activeSavedModels.isEmpty()) {
                    Text(
                        text = "No saved models yet. Train a model above and tap Save.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TitanColors.MutedText
                    )
                } else {
                    activeSavedModels.forEach { saved ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(saved.name, color = Color.White, fontWeight = FontWeight.Bold)
                                Text(
                                    text = "${saved.classCount} classes • Acc ${saved.accuracyPct.toInt()}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TitanColors.MutedText
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = {
                                    if (isObjectMode) onLoadSavedObjectModel(saved.id) else onLoadSavedModel(saved.id)
                                }) { Text("Select") }
                                OutlinedButton(onClick = {
                                    if (isObjectMode) onDownloadObjectToStorage(saved.name, saved.id)
                                    else onDownloadToStorage(saved.name, saved.id)
                                }) {
                                    Text("↓", color = TitanColors.CyberCyan)
                                }
                                OutlinedButton(onClick = {
                                    if (isObjectMode) onDeleteSavedObjectModel(saved.id) else onDeleteSavedModel(saved.id)
                                }) {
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
