package com.titanrover.ai.features.dashboard

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import com.titanrover.ai.ai_engine.AiCapability
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.titanrover.ai.cloud_sync.NetworkQuality
import com.titanrover.ai.core.usb_bridge.UsbConnectionState

@Composable
fun DashboardScreen(viewModel: DashboardViewModel) {
    val context = LocalContext.current
    val usbState by viewModel.usbState.collectAsState()
    val usbMsg by viewModel.usbStatusMessage.collectAsState()
    val telemetry by viewModel.telemetry.collectAsState()
    val watchdog by viewModel.watchdogStatus.collectAsState()
    val estop by viewModel.estopEngaged.collectAsState()
    val servoClamped by viewModel.servoClampedWarning.collectAsState()
    val bleDevices by viewModel.bleDevices.collectAsState()
    val isBleScanning by viewModel.isBleScanning.collectAsState()
    var showBlePicker by remember { mutableStateOf(false) }
    val phoneSensors by viewModel.phoneSensors.collectAsState()
    val overlayState by viewModel.overlayState.collectAsState()
    val activeProject by viewModel.activeProject.collectAsState()
    val selectedAiModel by viewModel.selectedAiModel.collectAsState()
    val enabledCapabilities by viewModel.enabledCapabilities.collectAsState()
    val network by viewModel.networkStatus.collectAsState()
    val streamer by viewModel.streamerState.collectAsState()
    val cloudApiConfig by viewModel.cloudApiConfig.collectAsState()
    val cloudVision by viewModel.cloudVisionResult.collectAsState()
    val isCloudAnalyzing by viewModel.isCloudAnalyzing.collectAsState()
    val loggerState by viewModel.loggerState.collectAsState()
    val replHistory by viewModel.replHistory.collectAsState()
    val teachableSnapshot by viewModel.teachableSnapshot.collectAsState()
    val savedFaceModels by viewModel.savedFaceModels.collectAsState()
    val importedExternalModels by viewModel.importedExternalModels.collectAsState()
    val activeExternalModel by viewModel.activeExternalModel.collectAsState()
    val trainingProgress by viewModel.trainingProgress.collectAsState()
    val trainerStatus by viewModel.trainerStatus.collectAsState()
    val teachableObjectSnapshot by viewModel.teachableObjectSnapshot.collectAsState()
    val savedObjectModels by viewModel.savedObjectModels.collectAsState()
    val objectTrainingProgress by viewModel.objectTrainingProgress.collectAsState()
    val objectTrainerStatus by viewModel.objectTrainerStatus.collectAsState()
    val servoAxesConfig by viewModel.servoAxesConfig.collectAsState()
    val savedBlocklyPrograms by viewModel.savedBlocklyPrograms.collectAsState()
    val editingBlocklyProgram by viewModel.editingBlocklyProgram.collectAsState()
    val isBlocklyRunning by viewModel.isBlocklyRunning.collectAsState()
    val runningBlocklyName by viewModel.runningBlocklyName.collectAsState()
    val blocklyExecutionLog by viewModel.blocklyExecutionLog.collectAsState()
    val isVoiceListening by viewModel.isVoiceListening.collectAsState()
    val lastVoiceCommand by viewModel.lastVoiceCommand.collectAsState()
    val teachableVoiceSnapshot by viewModel.teachableVoiceSnapshot.collectAsState()
    val voiceTrainingProgress by viewModel.voiceTrainingProgress.collectAsState()
    val useCustomVoiceClassifier by viewModel.useCustomVoiceClassifier.collectAsState()
    val voiceTrainerStatus by viewModel.voiceTrainerStatus.collectAsState()
    val isAgentRunning by viewModel.isAgentRunning.collectAsState()
    val agentStepText by viewModel.agentStepText.collectAsState()
    val agentThoughtLog by viewModel.agentThoughtLog.collectAsState()
    val assistantState by viewModel.assistantState.collectAsState()
    val assistantMessages by viewModel.assistantMessages.collectAsState()
    val assistantTtsEnabled by viewModel.assistantTtsEnabled.collectAsState()
    val cloudLlmConfig by viewModel.cloudLlmConfig.collectAsState()
    val localLlmStatus by viewModel.localLlmStatus.collectAsState()
    val depthLensMode by viewModel.depthLensMode.collectAsState()
    val requestedZoomRatio by viewModel.requestedZoomRatio.collectAsState()
    val requestedFocusPoint by viewModel.requestedFocusPoint.collectAsState()
    val activeZoomRatio by viewModel.activeZoomRatio.collectAsState()
    val lockedDepthTargetId by viewModel.lockedDepthTargetId.collectAsState()

    val showBlocklyCameraPopup by viewModel.showBlocklyCameraPopup.collectAsState()
    val showBlocklyVoicePopup by viewModel.showBlocklyVoicePopup.collectAsState()
    val activeBlocklyVoiceModel by viewModel.activeBlocklyVoiceModel.collectAsState()
    val voiceLiveLevel by viewModel.voiceLiveLevel.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Home Store", "Cam & Servo", "Blockly", "Train AI", "Robot AI", "Depth AI", "Telemetry", "Projects", "REPL")

    androidx.compose.runtime.LaunchedEffect(selectedTab) {
        if (selectedTab == 3) {
            viewModel.stopProject()
        }
    }

    if (selectedTab == 2) {
        BlocklyStudioScreen(
            program = editingBlocklyProgram,
            isRunning = isBlocklyRunning,
            executionLog = blocklyExecutionLog,
            isVoiceListening = isVoiceListening,
            lastVoiceCommand = lastVoiceCommand,
            showCameraPopup = showBlocklyCameraPopup,
            showVoicePopup = showBlocklyVoicePopup,
            voiceModelName = activeBlocklyVoiceModel,
            voiceLiveLevel = voiceLiveLevel,
            overlayState = overlayState,
            imageAnalyzer = viewModel.imageAnalyzer,
            analysisExecutor = viewModel.analysisExecutor,
            liveStateJsonProvider = viewModel::getLiveBlocklyStateJson,
            customModelsJsonProvider = viewModel::getCustomModelsJson,
            onSetMotors = viewModel::executeBlocklyMotors,
            onSetMotorChannels = viewModel::executeBlocklyMotorChannels,
            onSetServo = viewModel::executeBlocklyServo,
            onPlayBuzzer = viewModel::executeBlocklyBuzzer,
            onSetLed = viewModel::executeBlocklyLed,
            onSetLedRgb = viewModel::executeBlocklyLedRgb,
            onEvalTitanRepl = viewModel::evalTitanReplSync,
            onPrepareCameraAi = viewModel::startBlocklyCameraAi,
            onCloseCameraAi = viewModel::stopBlocklyCameraAi,
            onPrepareVoiceAi = viewModel::startBlocklyVoiceAi,
            onCloseVoiceAi = viewModel::stopBlocklyVoiceAi,
            onStatusUpdate = viewModel::updateWebBlocklyStatus,
            onRunStateChange = viewModel::setWebBlocklyRunning,
            onSaveWorkspaceJson = { json -> viewModel.saveBlocklyToLibrary(json) },
            onAutoSaveWorkspaceJson = viewModel::autoSaveBlocklyWorkspace,
            onTriggerCloudApi = viewModel::analyzeKeyframe,
            onEngageEStop = viewModel::engageEStop,
            onExitFullScreen = { selectedTab = 0 }
        )
        return
    }

    Scaffold(
        containerColor = TitanColors.SpaceBg,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TitanColors.HeaderBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Always-visible Safety & Status Header + Floating Pet Dot
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AssistantOrbView(
                        state = assistantState,
                        micDb = phoneSensors.micDb,
                        size = 40.dp,
                        onClick = { selectedTab = 4 }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "LAB OF FUTURE • TITAN AI",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = TitanColors.CyberCyan
                        )
                        Text(
                            text = usbMsg,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.LightGray
                        )
                    }

                    if (estop) {
                        OutlinedButton(onClick = viewModel::releaseEStop) {
                            Text("RELEASE E-STOP", color = Color(0xFFFFB300))
                        }
                    } else {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD50000)),
                            onClick = viewModel::engageEStop
                        ) {
                            Text("E-STOP", fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }

                // USB, BLE, Watchdog & Network Status Pills
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        label = "USB: $usbState",
                        color = when (usbState) {
                            UsbConnectionState.CONNECTED -> Color(0xFF2E7D32)
                            UsbConnectionState.MOCK -> Color(0xFF0277BD)
                            else -> Color(0xFFC62828)
                        }
                    )
                    OutlinedButton(
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        onClick = {
                            if (usbState == UsbConnectionState.CONNECTED && usbMsg.startsWith("BLE")) {
                                viewModel.disconnectBle()
                            } else {
                                showBlePicker = true
                                viewModel.startBleScan()
                            }
                        }
                    ) {
                        Text(
                            text = if (usbState == UsbConnectionState.CONNECTED && usbMsg.startsWith("BLE")) "BLE: ON" else "BLE Connect",
                            style = MaterialTheme.typography.labelSmall,
                            color = TitanColors.CyberCyan
                        )
                    }
                    StatusPill(
                        label = if (watchdog.healthy) "WD: OK" else "WD: TRIPPED",
                        color = if (watchdog.healthy) Color(0xFF2E7D32) else Color(0xFFC62828)
                    )
                    StatusPill(
                        label = "NET: ${network.quality}",
                        color = when (network.quality) {
                            NetworkQuality.ONLINE -> Color(0xFF2E7D32)
                            NetworkQuality.HIGH_LATENCY -> Color(0xFFEF6C00)
                            NetworkQuality.OFFLINE -> Color(0xFF455A64)
                        }
                    )
                }

                ScrollableTabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = TitanColors.HeaderBg,
                    contentColor = TitanColors.CyberCyan,
                    edgePadding = 4.dp
                ) {
                    tabs.forEachIndexed { idx, title ->
                        Tab(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            text = { Text(title, maxLines = 1) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (selectedTab) {
                0 -> HomeStoreScreen(
                    savedPrograms = savedBlocklyPrograms,
                    teachableSnapshot = teachableSnapshot,
                    savedFaceModels = savedFaceModels,
                    isBlocklyRunning = isBlocklyRunning,
                    runningProgramName = runningBlocklyName,
                    onRunProgram = { prog ->
                        viewModel.openBlocklyProgram(prog)
                        viewModel.runBlocklyProgram(prog)
                        selectedTab = 1
                    },
                    onOpenInBlockly = { prog ->
                        viewModel.openBlocklyProgram(prog)
                        selectedTab = 2
                    },
                    onStopBlockly = viewModel::stopBlocklyProgram,
                    onOpenTeachableTrainer = { selectedTab = 3 },
                    onRunTeachableModel = {
                        viewModel.runTeachableLiveRecognition()
                        selectedTab = 1
                    },
                    onSelectSavedFaceModel = { id ->
                        viewModel.loadSavedFaceModel(id)
                        selectedTab = 1
                    }
                )
                1 -> {
                    CameraOverlayView(
                        overlayState = overlayState,
                        imageAnalyzer = viewModel.imageAnalyzer,
                        analysisExecutor = viewModel.analysisExecutor
                    )
                    // Quick Live Camera AI Model Selector (Object, Face, Student Trained, Voice)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val activeId = activeProject?.id
                        FilterChip(
                            selected = activeId == "ai_model_object_detect",
                            onClick = {
                                viewModel.selectAiModel(viewModel.aiModels.first { it.id == "object_detect" })
                                viewModel.launchSelectedAiModel()
                            },
                            label = { Text("YOLO26") }
                        )
                        FilterChip(
                            selected = activeId == "ai_model_face_detect",
                            onClick = {
                                viewModel.selectAiModel(viewModel.aiModels.first { it.id == "face_detect" })
                                viewModel.launchSelectedAiModel()
                            },
                            label = { Text("Face") }
                        )
                        FilterChip(
                            selected = activeId == "ai_model_finger_gesture",
                            onClick = {
                                viewModel.selectAiModel(viewModel.aiModels.first { it.id == "finger_gesture" })
                                viewModel.launchSelectedAiModel()
                            },
                            label = { Text("Fingers") }
                        )
                        FilterChip(
                            selected = activeId == "ai_model_teachable_face_id",
                            onClick = {
                                viewModel.selectAiModel(viewModel.aiModels.first { it.id == "teachable_face_id" })
                                viewModel.launchSelectedAiModel()
                            },
                            label = { Text("Trained Face") }
                        )
                        FilterChip(
                            selected = activeProject == null,
                            onClick = viewModel::stopProject,
                            label = { Text("AI Off") }
                        )
                    }
                    ManualControlPanel(
                        axesConfig = servoAxesConfig,
                        servoClampedWarning = servoClamped,
                        onAxesConfigChange = viewModel::updateServoAxesConfig,
                        onServo = viewModel::sendManualServo
                    )
                }
                2 -> Unit
                3 -> {
                    CameraOverlayView(
                        overlayState = com.titanrover.ai.ai_engine.VisionOverlayState(
                            projectName = "Train AI Capture",
                            statusText = "Place subject in center square • Tap Take Picture"
                        ),
                        imageAnalyzer = viewModel.imageAnalyzer,
                        analysisExecutor = viewModel.analysisExecutor,
                        showCenterSquareGuide = true
                    )
                    TeachableFaceScreen(
                        snapshot = teachableSnapshot,
                        savedModels = savedFaceModels,
                        importedModels = importedExternalModels,
                        activeExternalModel = activeExternalModel,
                        trainingProgress = trainingProgress,
                        trainerStatus = trainerStatus,
                        onAddClass = viewModel::addFaceClass,
                        onRemoveClass = viewModel::removeFaceClass,
                        onCaptureFromCamera = viewModel::captureFaceFromCamera,
                        onUploadPhotos = viewModel::uploadFacePhotos,
                        onTrainModel = viewModel::trainTeachableFaceModel,
                        onSaveTrainedModel = viewModel::saveTrainedFaceModelAs,
                        onLoadSavedModel = { id ->
                            viewModel.loadSavedFaceModel(id)
                            selectedTab = 1
                        },
                        onDeleteSavedModel = viewModel::deleteSavedFaceModel,
                        onDownloadToStorage = viewModel::downloadFaceModelToStorage,
                        onExportToUri = viewModel::exportFaceModelToUri,
                        onImportExternalModel = viewModel::importExternalModel,
                        onActivateExternalModel = viewModel::activateExternalModel,
                        onDeleteExternalModel = viewModel::deleteExternalModel,
                        onRunLiveRecognition = {
                            viewModel.runTeachableLiveRecognition()
                            selectedTab = 1
                        },
                        objectSnapshot = teachableObjectSnapshot,
                        savedObjectModels = savedObjectModels,
                        objectTrainingProgress = objectTrainingProgress,
                        objectTrainerStatus = objectTrainerStatus,
                        onAddObjectClass = viewModel::addObjectClass,
                        onRemoveObjectClass = viewModel::removeObjectClass,
                        onCaptureObjectFromCamera = viewModel::captureObjectFromCamera,
                        onUploadObjectPhotos = viewModel::uploadObjectPhotos,
                        onTrainObjectModel = viewModel::trainTeachableObjectModel,
                        onSaveTrainedObjectModel = viewModel::saveTrainedObjectModelAs,
                        onLoadSavedObjectModel = { id ->
                            viewModel.loadSavedObjectModel(id)
                            selectedTab = 1
                        },
                        onDeleteSavedObjectModel = viewModel::deleteSavedObjectModel,
                        onDownloadObjectToStorage = viewModel::downloadObjectModelToStorage,
                        onExportObjectToUri = viewModel::exportObjectModelToUri,
                        onRunObjectLiveRecognition = {
                            viewModel.runTeachableObjectLiveRecognition()
                            selectedTab = 1
                        }
                    )
                }
                4 -> {
                    HeadlessCameraAnalyzer(
                        imageAnalyzer = viewModel.imageAnalyzer,
                        analysisExecutor = viewModel.analysisExecutor
                    )
                    RobotAgentScreen(
                        assistantState = assistantState,
                        messages = assistantMessages,
                        ttsEnabled = assistantTtsEnabled,
                        cloudConfig = cloudLlmConfig,
                        localLlmStatus = localLlmStatus,
                        onDownloadLocalLlm = viewModel::downloadLocalLlm,
                        isRunning = isAgentRunning,
                        currentStepText = agentStepText,
                        thoughtLog = agentThoughtLog,
                        overlayState = overlayState,
                        telemetry = telemetry,
                        phoneSensors = phoneSensors,
                        isVoiceListening = isVoiceListening,
                        lastVoiceText = lastVoiceCommand,
                        onToggleVoice = viewModel::toggleVoiceCommand,
                        onSendPrompt = viewModel::sendAssistantPrompt,
                        onStopMission = viewModel::stopRobotMission,
                        onToggleTts = viewModel::toggleAssistantTts,
                        onSelectCloudPreset = viewModel::selectCloudLlmPreset,
                        onUpdateCloudConfig = viewModel::updateCloudLlmConfig,
                        onClearChat = viewModel::clearAssistantChat
                    )
                }
                5 -> {
                    CameraOverlayView(
                        overlayState = overlayState,
                        imageAnalyzer = viewModel.imageAnalyzer,
                        analysisExecutor = viewModel.analysisExecutor,
                        requestedZoomRatio = requestedZoomRatio,
                        requestedFocusPoint = requestedFocusPoint,
                        onZoomRatioObserved = viewModel::updateObservedZoomRatio,
                        onTapNormalized = viewModel::tapCameraForTarget
                    )
                    DepthEstimationScreen(
                        capabilities = viewModel.depthCapabilities,
                        lensMode = depthLensMode,
                        isDepthActive = activeProject?.id == "stereo_focus_depth",
                        activeZoomRatio = activeZoomRatio,
                        lockedTargetId = lockedDepthTargetId,
                        overlayState = overlayState,
                        onSelectLensMode = viewModel::setDepthLensMode,
                        onSelectTargetAnchor = viewModel::selectDepthTargetAnchor,
                        onStartDepth = viewModel::startDepthAiProject,
                        onStopDepth = viewModel::stopProject
                    )
                }
                6 -> TelemetryMonitorPanel(
                    telemetry = telemetry,
                    phoneSensors = phoneSensors,
                    watchdog = watchdog,
                    network = network,
                    loggerState = loggerState,
                    onToggleRecording = viewModel::toggleRecording,
                    onExportZip = {
                        viewModel.exportLogs { uri ->
                            if (uri != null) {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/zip"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Export Rover Session ZIP"))
                            }
                        }
                    }
                )
                7 -> ProjectLauncherSheet(
                    projects = viewModel.availableProjects,
                    activeProject = activeProject,
                    aiModels = viewModel.aiModels,
                    selectedAiModel = selectedAiModel,
                    enabledCapabilities = enabledCapabilities,
                    isMockMode = usbState == UsbConnectionState.MOCK,
                    streamerState = streamer,
                    cloudApiConfig = cloudApiConfig,
                    cloudVisionResult = cloudVision,
                    isCloudAnalyzing = isCloudAnalyzing,
                    onSelectAiModel = viewModel::selectAiModel,
                    onToggleCapability = viewModel::toggleAiCapability,
                    onLaunchSelectedAiModel = viewModel::launchSelectedAiModel,
                    onStartProject = viewModel::startProject,
                    onStopProject = viewModel::stopProject,
                    onToggleMockMode = viewModel::toggleMockMode,
                    onConnectUsb = viewModel::connectUsb,
                    onStartStream = viewModel::startCloudStream,
                    onStopStream = viewModel::stopCloudStream,
                    onUpdateCloudApiConfig = viewModel::updateCloudApiConfig,
                    onAnalyzeKeyframe = viewModel::analyzeKeyframe
                )
                8 -> MicroPythonConsole(
                    history = replHistory,
                    onSendSnippet = viewModel::sendReplSnippet
                )
            }
        }
    }

    if (showBlePicker) {
        AlertDialog(
            onDismissRequest = {
                viewModel.stopBleScan()
                showBlePicker = false
            },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Select Titan BLE Board")
                    if (isBleScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = TitanColors.CyberCyan
                        )
                    }
                }
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (bleDevices.isEmpty()) {
                        Text(
                            text = if (isBleScanning) "Scanning for LOF_TITAN boards..." else "No LOF_TITAN boards found nearby.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.LightGray
                        )
                    } else {
                        bleDevices.forEach { dev ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = TitanColors.HeaderBg),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showBlePicker = false
                                        viewModel.connectBleDevice(dev.address)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = dev.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = TitanColors.CyberCyan
                                        )
                                        Text(
                                            text = dev.address,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.LightGray
                                        )
                                    }
                                    Text(
                                        text = "${dev.rssi} dBm",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF81C784)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.startBleScan() }) {
                    Text("Rescan")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.stopBleScan()
                        showBlePicker = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun StatusPill(label: String, color: Color) {
    Text(
        text = label,
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .background(color, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

