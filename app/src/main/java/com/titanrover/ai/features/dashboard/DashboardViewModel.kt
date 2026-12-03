package com.titanrover.ai.features.dashboard

import android.net.Uri
import androidx.camera.core.ImageAnalysis
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.titanrover.ai.TitanRoverApp
import com.titanrover.ai.ai_engine.AiCapability
import com.titanrover.ai.ai_engine.AiModelOption
import com.titanrover.ai.ai_engine.AiModelRegistry
import com.titanrover.ai.ai_engine.agent.AssistantMessage
import com.titanrover.ai.ai_engine.agent.AssistantState
import com.titanrover.ai.ai_engine.agent.CloudLlmConfig
import com.titanrover.ai.ai_engine.agent.CloudLlmPreset
import com.titanrover.ai.ai_engine.agent.RobotMissionAgent
import com.titanrover.ai.ai_engine.agent.TitanAssistantBrain
import com.titanrover.ai.ai_engine.RoverProject
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.ai_engine.depth.DepthLensMode
import com.titanrover.ai.ai_engine.depth.MultiLensCapabilities
import com.titanrover.ai.ai_engine.depth.MultiLensDepthEngine
import com.titanrover.ai.ai_engine.projects.MultiFunctionVisionProject
import com.titanrover.ai.ai_engine.projects.StereoFocusDepthProject
import com.titanrover.ai.ai_engine.projects.TargetTrackingProject
import com.titanrover.ai.ai_engine.teachable.SavedObjectModel
import com.titanrover.ai.ai_engine.teachable.TeachableObjectSnapshot
import com.titanrover.ai.blockly.BlocklyEngine
import com.titanrover.ai.blockly.BlocklyProgram
import com.titanrover.ai.blockly.PremadeBlocklyProjects
import com.titanrover.ai.cloud_sync.CloudApiConfig
import com.titanrover.ai.cloud_sync.CloudVisionResult
import com.titanrover.ai.cloud_sync.LoggerState
import com.titanrover.ai.cloud_sync.NetworkStatus
import com.titanrover.ai.cloud_sync.StreamTransport
import com.titanrover.ai.cloud_sync.StreamerState
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.ReplOutput
import com.titanrover.ai.core.models.ServoAxesConfig
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.TitanTelemetry
import com.titanrover.ai.core.usb_bridge.UsbConnectionState
import com.titanrover.ai.core.usb_bridge.WatchdogStatus
import com.titanrover.ai.navigation.ObstacleAvoidanceProject
import com.titanrover.ai.ai_engine.teachable.ExternalModelFormat
import com.titanrover.ai.ai_engine.teachable.ImportedModelInfo
import com.titanrover.ai.ai_engine.teachable.SavedFaceModel
import com.titanrover.ai.ai_engine.teachable.TeachableModelSnapshot
import com.titanrover.ai.ai_engine.teachable.TrainingProgress
import com.titanrover.ai.ai_engine.voice.TeachableVoiceSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService

class DashboardViewModel(private val app: TitanRoverApp) : ViewModel() {

    val usbState: StateFlow<UsbConnectionState> = app.usbBridge.connectionState
    val usbStatusMessage: StateFlow<String> = app.usbBridge.statusMessage
    val telemetry: StateFlow<TitanTelemetry> = app.usbBridge.telemetry
    val watchdogStatus: StateFlow<WatchdogStatus> = app.usbBridge.watchdogStatus
    val estopEngaged: StateFlow<Boolean> = app.usbBridge.estopEngaged
    val servoClampedWarning: StateFlow<Boolean> = app.usbBridge.servoClampedWarning
    val bleDevices: StateFlow<List<com.titanrover.ai.core.usb_bridge.BleScannedDevice>> = app.usbBridge.bleDevices
    val isBleScanning: StateFlow<Boolean> = app.usbBridge.isBleScanning

    val phoneSensors: StateFlow<PhoneSensorFrame> = app.mobileSensors.sensorFrame
    val overlayState: StateFlow<VisionOverlayState> = app.projectRunner.overlayState
    val activeProject: StateFlow<RoverProject?> = app.projectRunner.activeProject

    val networkStatus: StateFlow<NetworkStatus> = app.networkMonitor.status
    val streamerState: StateFlow<StreamerState> = app.telemetryStreamer.state
    val cloudApiConfig: StateFlow<CloudApiConfig> = app.cloudVisionClient.config
    val cloudVisionResult: StateFlow<CloudVisionResult?> = app.cloudVisionClient.lastResult
    val isCloudAnalyzing: StateFlow<Boolean> = app.cloudVisionClient.isAnalyzing
    val loggerState: StateFlow<LoggerState> = app.sessionLogger.state
    val teachableSnapshot: StateFlow<TeachableModelSnapshot> = app.teachableFaceStore.snapshot
    val savedFaceModels: StateFlow<List<SavedFaceModel>> = app.teachableFaceStore.savedModels
    val importedExternalModels: StateFlow<List<ImportedModelInfo>> = app.externalModelManager.importedModels
    val activeExternalModel: StateFlow<ImportedModelInfo?> = app.externalModelManager.activeModel
    val trainingProgress: StateFlow<TrainingProgress> = app.teachableFaceStore.trainingProgress

    private val _trainerStatus = MutableStateFlow("")
    val trainerStatus: StateFlow<String> = _trainerStatus.asStateFlow()

    val teachableObjectSnapshot: StateFlow<TeachableObjectSnapshot> = app.teachableObjectStore.snapshot
    val savedObjectModels: StateFlow<List<SavedObjectModel>> = app.teachableObjectStore.savedModels
    val objectTrainingProgress: StateFlow<TrainingProgress> = app.teachableObjectStore.trainingProgress

    private val _objectTrainerStatus = MutableStateFlow("")
    val objectTrainerStatus: StateFlow<String> = _objectTrainerStatus.asStateFlow()

    private val _servoAxesConfig = MutableStateFlow(ServoAxesConfig())
    val servoAxesConfig: StateFlow<ServoAxesConfig> = _servoAxesConfig.asStateFlow()

    val savedBlocklyPrograms: StateFlow<List<BlocklyProgram>> = app.blocklyLibraryStore.savedPrograms
    private val _editingBlocklyProgram = MutableStateFlow(
        app.blocklyLibraryStore.savedPrograms.value.lastOrNull { !it.workspaceJson.isNullOrBlank() }
            ?: PremadeBlocklyProjects.all.first()
    )
    val editingBlocklyProgram: StateFlow<BlocklyProgram> = _editingBlocklyProgram.asStateFlow()

    val isVoiceListening: StateFlow<Boolean> = app.voiceCommandService.isListening
    val lastVoiceCommand: StateFlow<String> = app.voiceCommandService.lastCommand
    val voiceLiveLevel: StateFlow<Float> = app.voiceCommandService.liveLevel
    val teachableVoiceSnapshot: StateFlow<TeachableVoiceSnapshot> = app.teachableVoiceStore.snapshot
    val voiceTrainingProgress: StateFlow<TrainingProgress> = app.teachableVoiceStore.trainingProgress

    private val _useCustomVoiceClassifier = MutableStateFlow(false)
    val useCustomVoiceClassifier: StateFlow<Boolean> = _useCustomVoiceClassifier.asStateFlow()

    private val _voiceTrainerStatus = MutableStateFlow("")
    val voiceTrainerStatus: StateFlow<String> = _voiceTrainerStatus.asStateFlow()

    private val blocklyEngine = BlocklyEngine(
        bridge = app.usbBridge,
        overlayProvider = { app.projectRunner.overlayState.value },
        phoneSensorsProvider = { app.mobileSensors.sensorFrame.value },
        voiceCommandProvider = { app.voiceCommandService.lastCommand.value },
        servoAxesProvider = { _servoAxesConfig.value }
    )
    private val _webBlocklyRunning = MutableStateFlow(false)
    private val _webBlocklyStatus = MutableStateFlow("Blockly Ready")
    private val _showBlocklyCameraPopup = MutableStateFlow(false)
    private val _showBlocklyVoicePopup = MutableStateFlow(false)
    private val _activeBlocklyVoiceModel = MutableStateFlow("Moonshine Tiny")

    val isBlocklyRunning: StateFlow<Boolean> = _webBlocklyRunning.asStateFlow()
    val runningBlocklyName: StateFlow<String?> = blocklyEngine.runningProgramName
    val blocklyExecutionLog: StateFlow<String> = _webBlocklyStatus.asStateFlow()
    val showBlocklyCameraPopup: StateFlow<Boolean> = _showBlocklyCameraPopup.asStateFlow()
    val showBlocklyVoicePopup: StateFlow<Boolean> = _showBlocklyVoicePopup.asStateFlow()
    val activeBlocklyVoiceModel: StateFlow<String> = _activeBlocklyVoiceModel.asStateFlow()

    private val _replHistory = MutableStateFlow<List<ReplOutput>>(emptyList())
    val replHistory: StateFlow<List<ReplOutput>> = _replHistory.asStateFlow()

    val availableProjects: List<RoverProject> = listOf(
        TargetTrackingProject(),
        ObstacleAvoidanceProject()
    )

    val aiModels: List<AiModelOption> = AiModelRegistry.models
    private val _selectedAiModel = MutableStateFlow(aiModels.first())
    val selectedAiModel: StateFlow<AiModelOption> = _selectedAiModel.asStateFlow()

    private val _enabledCapabilities = MutableStateFlow(aiModels.first().capabilities)
    val enabledCapabilities: StateFlow<Set<AiCapability>> = _enabledCapabilities.asStateFlow()

    private val multiLensDepthEngine = MultiLensDepthEngine(app)
    private val _activeZoomRatio = MutableStateFlow(1.0f)
    val activeZoomRatio: StateFlow<Float> = _activeZoomRatio.asStateFlow()
    val depthCapabilities: MultiLensCapabilities = multiLensDepthEngine.capabilities
    val depthLensMode: StateFlow<DepthLensMode> = multiLensDepthEngine.lensMode
    val requestedZoomRatio: StateFlow<Float> = multiLensDepthEngine.requestedZoom
    val requestedFocusPoint: StateFlow<Pair<Float, Float>?> = multiLensDepthEngine.requestedFocusPoint
    val lockedDepthTargetId: StateFlow<Int?> = multiLensDepthEngine.lockedTargetAnchorId

    private val robotMissionAgent = RobotMissionAgent(
        bridge = app.usbBridge,
        overlayProvider = { app.projectRunner.overlayState.value },
        phoneSensorsProvider = { app.mobileSensors.sensorFrame.value }
    )
    private val assistantBrain = TitanAssistantBrain(
        app = app,
        bridge = app.usbBridge,
        missionAgent = robotMissionAgent,
        overlayProvider = { app.projectRunner.overlayState.value },
        phoneSensorsProvider = { app.mobileSensors.sensorFrame.value },
        onAppAction = { action, arg -> handleAssistantAppAction(action, arg) }
    )
    val isAgentRunning: StateFlow<Boolean> = robotMissionAgent.isRunning
    val agentStepText: StateFlow<String> = robotMissionAgent.currentStepText
    val agentThoughtLog: StateFlow<List<String>> = robotMissionAgent.thoughtLog
    val assistantState: StateFlow<AssistantState> = assistantBrain.state
    val assistantMessages: StateFlow<List<AssistantMessage>> = assistantBrain.messages
    val assistantTtsEnabled: StateFlow<Boolean> = assistantBrain.ttsEnabled
    val cloudLlmConfig: StateFlow<CloudLlmConfig> = assistantBrain.cloudConfig
    val localLlmStatus: StateFlow<com.titanrover.ai.ai_engine.agent.LocalLlmStatus> = assistantBrain.localLlmStatus

    fun downloadLocalLlm() = assistantBrain.downloadLocalLlm()

    val imageAnalyzer: ImageAnalysis.Analyzer get() = app.projectRunner.imageAnalyzer
    val analysisExecutor: ExecutorService get() = app.projectRunner.analysisExecutor

    init {
        // Start multi-function Face + Object detection on the live camera by default
        app.projectRunner.startProject(
            MultiFunctionVisionProject(
                _selectedAiModel.value,
                _enabledCapabilities.value,
                app.teachableFaceStore,
                app.yolo26Detector,
                multiLensDepthEngine,
                { _activeZoomRatio.value }
            )
        )
        viewModelScope.launch {
            app.usbBridge.replOutput.collect { out ->
                _replHistory.value = (_replHistory.value + out).takeLast(50)
            }
        }
    }

    fun engageEStop() {
        _webBlocklyRunning.value = false
        robotMissionAgent.stopMission()
        blocklyEngine.stopProgram()
        app.projectRunner.stopActiveProject()
        app.usbBridge.engageEStop("dashboard_estop")
    }

    fun releaseEStop() = app.usbBridge.releaseEStop()

    fun connectUsb() = app.usbBridge.connectUsb()
    fun disconnectUsb() = app.usbBridge.disconnectUsb()
    fun connectBle() = app.usbBridge.connectBle()
    fun startBleScan() = app.usbBridge.startBleScan()
    fun stopBleScan() = app.usbBridge.stopBleScan()
    fun connectBleDevice(address: String) = app.usbBridge.connectBleDevice(address)
    fun disconnectBle() = app.usbBridge.disconnectBle()
    fun toggleMockMode(enabled: Boolean) = app.usbBridge.setMockMode(enabled)

    fun sendManualDrive(throttle: Int, turn: Int) {
        if (activeProject.value != null) return
        app.usbBridge.sendDrive(DriveCommand.arcade(throttle, turn))
    }

    fun stopDrive() = app.usbBridge.sendDrive(DriveCommand.STOP)

    fun sendManualServo(pan: Float, tilt: Float, aux: Float) {
        val cfg = _servoAxesConfig.value
        app.usbBridge.sendServo(
            ServoCommand(
                pan = if (cfg.panEnabled) pan else 0f,
                tilt = if (cfg.tiltEnabled) tilt else 0f,
                aux = if (cfg.auxEnabled) aux else 0f
            )
        )
    }

    fun updateServoAxesConfig(config: ServoAxesConfig) {
        _servoAxesConfig.value = config
        app.projectRunner.servoAxesConfig = config
        sendManualServo(
            pan = telemetry.value.servos.pan,
            tilt = telemetry.value.servos.tilt,
            aux = telemetry.value.servos.aux
        )
    }

    fun startProject(project: RoverProject) {
        app.projectRunner.startProject(project)
    }

    fun selectAiModel(model: AiModelOption) {
        _selectedAiModel.value = model
        _enabledCapabilities.value = model.capabilities
    }

    fun toggleAiCapability(capability: AiCapability) {
        val current = _enabledCapabilities.value
        if (capability !in _selectedAiModel.value.capabilities) return
        val updated = if (capability in current && current.size > 1) {
            current - capability
        } else {
            current + capability
        }
        _enabledCapabilities.value = updated
    }

    fun launchSelectedAiModel() {
        val model = _selectedAiModel.value
        val caps = _enabledCapabilities.value
        if (model.id == "voice_command") {
            app.voiceCommandService.startListening(true)
        } else {
            app.voiceCommandService.stopListening()
        }
        app.projectRunner.startProject(
            MultiFunctionVisionProject(
                model = model,
                activeCapabilities = caps,
                teachableFaceStore = app.teachableFaceStore,
                yolo26Detector = app.yolo26Detector,
                teachableObjectStore = app.teachableObjectStore
            )
        )
    }

    fun addFaceClass(name: String) {
        app.teachableFaceStore.addClass(name)
        _trainerStatus.value = "Added class '$name'"
    }

    fun removeFaceClass(classId: String) {
        app.teachableFaceStore.removeClass(classId)
    }

    fun captureFaceFromCamera(classId: String) {
        viewModelScope.launch {
            _trainerStatus.value = "Capturing camera frame..."
            app.projectRunner.requestImmediateSnapshot()
            delay(250L)
            val bytes = app.projectRunner.latestJpegFrame.value
            if (bytes == null) {
                _trainerStatus.value = "No camera frame ready yet"
                return@launch
            }
            val res = app.teachableFaceStore.addSampleFromBytes(classId, bytes)
            _trainerStatus.value = res.fold(
                onSuccess = { "Captured face sample from camera" },
                onFailure = { "Capture failed: ${it.message}" }
            )
        }
    }

    fun uploadFacePhotos(classId: String, uris: List<Uri>) {
        viewModelScope.launch {
            _trainerStatus.value = "Processing ${uris.size} uploaded photo(s)..."
            val (added, failed) = app.teachableFaceStore.addSamplesFromUris(classId, uris)
            _trainerStatus.value = "Uploaded: $added face(s) added, $failed skipped"
        }
    }

    fun trainTeachableFaceModel(epochs: Int = 60, learningRate: Float = 0.35f) {
        viewModelScope.launch {
            _trainerStatus.value = "Training neural weights ($epochs epochs)..."
            val res = app.teachableFaceStore.trainModel(epochs = epochs, learningRate = learningRate)
            _trainerStatus.value = res.fold(
                onSuccess = { it },
                onFailure = { "Train failed: ${it.message}" }
            )
        }
    }

    fun runTeachableLiveRecognition() {
        val teachable = aiModels.firstOrNull { it.id == "teachable_face_id" } ?: aiModels.first()
        selectAiModel(teachable)
        launchSelectedAiModel()
    }

    fun saveTrainedFaceModelAs(name: String) {
        val res = app.teachableFaceStore.saveTrainedModelAs(name)
        _trainerStatus.value = res.fold(
            onSuccess = { "Saved model '${it.name}' to Library" },
            onFailure = { "Save failed: ${it.message}" }
        )
    }

    fun loadSavedFaceModel(modelId: String) {
        if (app.teachableFaceStore.loadSavedModel(modelId)) {
            _trainerStatus.value = "Loaded saved face model"
            runTeachableLiveRecognition()
        }
    }

    fun deleteSavedFaceModel(modelId: String) {
        app.teachableFaceStore.deleteSavedModel(modelId)
    }

    fun downloadFaceModelToStorage(customName: String, modelId: String? = null) {
        val res = app.teachableFaceStore.downloadToLocalStorage(customName, modelId)
        _trainerStatus.value = res.fold(
            onSuccess = { it },
            onFailure = { "Download failed: ${it.message}" }
        )
    }

    fun exportFaceModelToUri(uri: Uri, modelId: String? = null) {
        val res = app.teachableFaceStore.exportToUri(uri, modelId)
        _trainerStatus.value = res.fold(
            onSuccess = { it },
            onFailure = { "Export failed: ${it.message}" }
        )
    }

    fun importExternalModel(uri: Uri) {
        viewModelScope.launch {
            _trainerStatus.value = "Importing downloaded model..."
            val res = app.externalModelManager.importFromUri(uri)
            res.fold(
                onSuccess = { info ->
                    if (info.format == ExternalModelFormat.TITAN_JSON) {
                        val txt = java.io.File(info.filePath).readText()
                        val jsonRes = app.teachableFaceStore.importSnapshotJson(txt)
                        _trainerStatus.value = jsonRes.fold(
                            onSuccess = { it },
                            onFailure = { "JSON import failed: ${it.message}" }
                        )
                    } else {
                        val act = app.externalModelManager.activateModel(info)
                        _trainerStatus.value = act.fold(
                            onSuccess = { it },
                            onFailure = { "Activation failed: ${it.message}" }
                        )
                    }
                },
                onFailure = { _trainerStatus.value = "Import failed: ${it.message}" }
            )
        }
    }

    fun activateExternalModel(info: ImportedModelInfo?) {
        val res = app.externalModelManager.activateModel(info)
        _trainerStatus.value = res.fold(
            onSuccess = { it },
            onFailure = { "Model load error: ${it.message}" }
        )
    }

    fun deleteExternalModel(id: String) {
        app.externalModelManager.deleteModel(id)
    }

    // ================= TEACHABLE OBJECT DETECTION TRAINER =================
    fun addObjectClass(name: String) {
        app.teachableObjectStore.addClass(name)
        _objectTrainerStatus.value = "Added object class '$name'"
    }

    fun removeObjectClass(classId: String) {
        app.teachableObjectStore.removeClass(classId)
    }

    fun captureObjectFromCamera(classId: String) {
        viewModelScope.launch {
            _objectTrainerStatus.value = "Capturing camera frame..."
            app.projectRunner.requestImmediateSnapshot()
            delay(250L)
            val bytes = app.projectRunner.latestJpegFrame.value
            if (bytes == null) {
                _objectTrainerStatus.value = "No camera frame ready yet"
                return@launch
            }
            val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp == null) {
                _objectTrainerStatus.value = "Failed to decode camera frame"
                return@launch
            }
            try {
                val res = app.teachableObjectStore.addSampleFromBitmap(classId, bmp)
                _objectTrainerStatus.value = res.fold(
                    onSuccess = { cnt -> "Captured object sample ($cnt total)" },
                    onFailure = { "Capture failed: ${it.message}" }
                )
            } finally {
                bmp.recycle()
            }
        }
    }

    fun uploadObjectPhotos(classId: String, uris: List<Uri>) {
        viewModelScope.launch {
            _objectTrainerStatus.value = "Processing ${uris.size} uploaded object photo(s)..."
            var added = 0
            var skipped = 0
            for (uri in uris) {
                val bmp = try {
                    app.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
                } catch (_: Exception) { null }
                if (bmp != null) {
                    app.teachableObjectStore.addSampleFromBitmap(classId, bmp)
                    bmp.recycle()
                    added++
                } else {
                    skipped++
                }
            }
            _objectTrainerStatus.value = "Uploaded: $added object sample(s) added, $skipped skipped"
        }
    }

    fun trainTeachableObjectModel(epochs: Int = 60, learningRate: Float = 0.35f) {
        viewModelScope.launch {
            _objectTrainerStatus.value = "Training custom object classifier ($epochs epochs)..."
            val res = app.teachableObjectStore.trainModel(epochs = epochs, learningRate = learningRate)
            _objectTrainerStatus.value = res.fold(
                onSuccess = { it },
                onFailure = { "Train failed: ${it.message}" }
            )
        }
    }

    fun runTeachableObjectLiveRecognition() {
        val base = aiModels.firstOrNull { it.id == "object_detect" } ?: aiModels.first()
        val customModel = base.copy(name = "Custom Trained Object Model")
        _selectedAiModel.value = customModel
        _enabledCapabilities.value = setOf(AiCapability.OBJECT_DETECTION)
        app.projectRunner.startProject(
            MultiFunctionVisionProject(
                model = customModel,
                activeCapabilities = setOf(AiCapability.OBJECT_DETECTION),
                teachableFaceStore = app.teachableFaceStore,
                yolo26Detector = app.yolo26Detector,
                teachableObjectStore = app.teachableObjectStore,
                useCustomObjectModelOnly = true
            )
        )
    }

    fun saveTrainedObjectModelAs(name: String) {
        val res = app.teachableObjectStore.saveTrainedModelAs(name)
        _objectTrainerStatus.value = res.fold(
            onSuccess = { "Saved '${it.name}' — now available in Blockly!" },
            onFailure = { "Save failed: ${it.message}" }
        )
    }

    fun loadSavedObjectModel(modelId: String) {
        if (app.teachableObjectStore.loadSavedModel(modelId)) {
            val m = app.teachableObjectStore.savedModels.value.firstOrNull { it.id == modelId }
            _objectTrainerStatus.value = "Loaded '${m?.name ?: modelId}'"
            runTeachableObjectLiveRecognition()
        }
    }

    fun deleteSavedObjectModel(modelId: String) {
        app.teachableObjectStore.deleteSavedModel(modelId)
    }

    fun downloadObjectModelToStorage(customName: String, modelId: String? = null) {
        val res = app.teachableObjectStore.downloadToLocalStorage(customName, modelId)
        _objectTrainerStatus.value = res.fold(
            onSuccess = { it },
            onFailure = { "Download failed: ${it.message}" }
        )
    }

    fun exportObjectModelToUri(uri: Uri, modelId: String? = null) {
        val res = app.teachableObjectStore.exportToUri(uri, modelId)
        _objectTrainerStatus.value = res.fold(
            onSuccess = { it },
            onFailure = { "Export failed: ${it.message}" }
        )
    }

    fun getCustomModelsJson(): String {
        val objArr = org.json.JSONArray()
        for (m in app.teachableObjectStore.savedModels.value) {
            val classes = org.json.JSONArray()
            m.snapshot.classes.filter { it.centroid.isNotEmpty() }.forEach { classes.put(it.name) }
            if (classes.length() > 0) {
                objArr.put(org.json.JSONObject().apply {
                    put("id", m.id)
                    put("name", m.name)
                    put("classes", classes)
                })
            }
        }
        val faceArr = org.json.JSONArray()
        for (m in app.teachableFaceStore.savedModels.value) {
            val classes = org.json.JSONArray()
            m.snapshot.classes.filter { it.centroid.isNotEmpty() }.forEach { classes.put(it.name) }
            if (classes.length() > 0) {
                faceArr.put(org.json.JSONObject().apply {
                    put("id", m.id)
                    put("name", m.name)
                    put("classes", classes)
                })
            }
        }
        return org.json.JSONObject().apply {
            put("objectModels", objArr)
            put("faceModels", faceArr)
        }.toString()
    }

    fun updateEditingBlocklyProgram(program: BlocklyProgram) {
        _editingBlocklyProgram.value = program
    }

    fun openBlocklyProgram(program: BlocklyProgram) {
        _editingBlocklyProgram.value = program
    }

    fun runBlocklyProgram(program: BlocklyProgram = _editingBlocklyProgram.value) {
        // Ensure vision AI is active so gesture/face conditions update live
        if (activeProject.value == null) {
            launchSelectedAiModel()
        }
        if (program.id.contains("voice") && !isVoiceListening.value) {
            app.voiceCommandService.startListening(true)
        }
        blocklyEngine.startProgram(program)
    }

    fun stopBlocklyProgram() = blocklyEngine.stopProgram()

    fun autoSaveBlocklyWorkspace(workspaceJson: String) {
        if (workspaceJson.isBlank()) return
        val cur = _editingBlocklyProgram.value
        val targetId = if (cur.isPremade) "autosave_${cur.id}" else cur.id
        val saved = cur.copy(id = targetId, isPremade = false, workspaceJson = workspaceJson)
        _editingBlocklyProgram.value = saved
        app.blocklyLibraryStore.saveProgram(saved)
    }

    fun saveBlocklyToLibrary(workspaceJson: String? = null) {
        val cur = _editingBlocklyProgram.value
        val customId = if (cur.isPremade) "custom_${System.currentTimeMillis()}" else cur.id
        val saved = cur.copy(id = customId, isPremade = false, workspaceJson = workspaceJson ?: cur.workspaceJson)
        _editingBlocklyProgram.value = saved
        app.blocklyLibraryStore.saveProgram(saved)
        _webBlocklyStatus.value = "Saved '${cur.name}' to Library"
    }

    fun setWebBlocklyRunning(running: Boolean) {
        _webBlocklyRunning.value = running
    }

    fun updateWebBlocklyStatus(msg: String) {
        _webBlocklyStatus.value = msg
        if (msg == "Stopped" || msg == "Finished" || msg == "Uploaded to /program/user.py" || msg.startsWith("Error:")) {
            _webBlocklyRunning.value = false
        }
    }

    fun uploadBlocklyPythonToTitan(pythonCode: String, runAfterUpload: Boolean) {
        if (runAfterUpload) _webBlocklyRunning.value = true
        app.usbBridge.uploadProgram(pythonCode, runAfterUpload) { status ->
            _webBlocklyStatus.value = status
            if (!runAfterUpload || status.startsWith("Error:") || status == "Uploaded to /program/user.py") {
                _webBlocklyRunning.value = false
            }
        }
    }

    fun stopTitanProgram() {
        app.usbBridge.stopUploadedProgram()
        _webBlocklyRunning.value = false
        _webBlocklyStatus.value = "Stopped"
    }

    fun startBlocklyCameraAi(capsCsv: String) {
        val tokens = capsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val caps = tokens
            .mapNotNull { token -> AiCapability.entries.firstOrNull { it.name == token } }
            .toSet()
            .ifEmpty { setOf(AiCapability.OBJECT_DETECTION, AiCapability.GESTURE_RECOGNITION, AiCapability.FACE_TRACKING, AiCapability.FACE_FEATURES) }
        val modelTag = tokens.firstOrNull { it.startsWith("MODEL:") }?.removePrefix("MODEL:")
        val handModelTag = tokens.firstOrNull { it.startsWith("HAND_MODEL:") }?.removePrefix("HAND_MODEL:")
        val faceModelTag = tokens.firstOrNull { it.startsWith("FACE_MODEL:") }?.removePrefix("FACE_MODEL:")
        val ocrModelTag = tokens.firstOrNull { it.startsWith("OCR_MODEL:") }?.removePrefix("OCR_MODEL:")
        val colorModelTag = tokens.firstOrNull { it.startsWith("COLOR_MODEL:") }?.removePrefix("COLOR_MODEL:")
        val qrModelTag = tokens.firstOrNull { it.startsWith("QR_MODEL:") }?.removePrefix("QR_MODEL:")
        val customObjId = tokens.firstOrNull { it.startsWith("CUSTOM_OBJ_MODEL:") }?.removePrefix("CUSTOM_OBJ_MODEL:")
        val customFaceId = tokens.firstOrNull { it.startsWith("CUSTOM_FACE_MODEL:") }?.removePrefix("CUSTOM_FACE_MODEL:")

        var customObjName: String? = null
        if (!customObjId.isNullOrBlank()) {
            app.teachableObjectStore.loadSavedModel(customObjId)
            customObjName = app.teachableObjectStore.savedModels.value.firstOrNull { it.id == customObjId }?.name
        }
        var customFaceName: String? = null
        if (!customFaceId.isNullOrBlank()) {
            app.teachableFaceStore.loadSavedModel(customFaceId)
            customFaceName = app.teachableFaceStore.savedModels.value.firstOrNull { it.id == customFaceId }?.name
        }

        val baseModel = when {
            AiCapability.GESTURE_RECOGNITION in caps && caps.size == 1 -> aiModels.first { it.id == "finger_gesture" }
            AiCapability.FACE_RECOGNITION in caps -> aiModels.first { it.id == "teachable_face_id" }
            AiCapability.FACE_FEATURES in caps && AiCapability.OBJECT_DETECTION !in caps -> aiModels.first { it.id == "face_detect" }
            else -> aiModels.first { it.id == "object_detect" }
        }
        val effectiveModel = when {
            customObjName != null -> baseModel.copy(name = "$customObjName (Custom)")
            customFaceName != null -> baseModel.copy(name = "$customFaceName (Custom)")
            AiCapability.OBJECT_DETECTION in caps && !modelTag.isNullOrBlank() -> {
                val formattedName = modelTag.split("+").joinToString(" + ") { m ->
                    when (m) {
                        "YOLOV12" -> "YOLOv12 (Area-Attn)"
                        "RFDETR" -> "RF-DETR (Transformer)"
                        "YOLO26" -> "YOLO26n (NMS-Free)"
                        else -> m
                    }
                }
                baseModel.copy(name = formattedName)
            }
            AiCapability.GESTURE_RECOGNITION in caps && !handModelTag.isNullOrBlank() -> {
                val formattedHand = handModelTag.split("+").joinToString(" + ") { m ->
                    when (m) {
                        "MEDIAPIPE" -> "MediaPipe Hand (21-Landmark)"
                        "YOLO_HAND_POSE" -> "YOLO-Hand Pose (Keypoint)"
                        "MOBILENET_GESTURE" -> "MobileNet Gesture CNN"
                        else -> m
                    }
                }
                baseModel.copy(name = formattedHand)
            }
            AiCapability.FACE_FEATURES in caps && !faceModelTag.isNullOrBlank() -> {
                val formattedFace = faceModelTag.split("+").joinToString(" + ") { m ->
                    when (m) {
                        "MLKIT_FACE" -> "ML Kit Face & Eye"
                        "MEDIAPIPE_MESH" -> "MediaPipe Face Mesh (468)"
                        "FERPLUS_CNN" -> "FER+ Emotion CNN"
                        else -> m
                    }
                }
                baseModel.copy(name = formattedFace)
            }
            AiCapability.TEXT_OCR in caps && !ocrModelTag.isNullOrBlank() -> {
                val formattedOcr = ocrModelTag.split("+").joinToString(" + ") { m ->
                    when (m) {
                        "MLKIT_OCR" -> "ML Kit Text OCR v2"
                        "PADDLE_OCR" -> "PaddleOCR (DBNet+SVTR)"
                        "TROCR" -> "TrOCR (Transformer)"
                        else -> m
                    }
                }
                baseModel.copy(name = formattedOcr)
            }
            AiCapability.COLOR_LINE in caps && !colorModelTag.isNullOrBlank() -> {
                val formattedColor = colorModelTag.split("+").joinToString(" + ") { m ->
                    when (m) {
                        "HSV_BLOB" -> "HSV Color Blob"
                        "LINE_PID" -> "Adaptive Line Tracker"
                        "LANENET" -> "LaneNet Path Seg"
                        else -> m
                    }
                }
                baseModel.copy(name = formattedColor)
            }
            AiCapability.QR_TAG in caps && !qrModelTag.isNullOrBlank() -> {
                val formattedQr = qrModelTag.split("+").joinToString(" + ") { m ->
                    when (m) {
                        "MLKIT_QR" -> "ML Kit QR / Barcode"
                        "APRILTAG" -> "AprilTag (36h11)"
                        "WECHAT_QR" -> "WeChat QR (CNN)"
                        else -> m
                    }
                }
                baseModel.copy(name = formattedQr)
            }
            else -> baseModel
        }
        _selectedAiModel.value = effectiveModel
        _enabledCapabilities.value = caps
        app.projectRunner.startProject(
            MultiFunctionVisionProject(
                model = effectiveModel,
                activeCapabilities = caps,
                teachableFaceStore = app.teachableFaceStore,
                yolo26Detector = app.yolo26Detector,
                teachableObjectStore = app.teachableObjectStore,
                useCustomObjectModelOnly = (customObjId != null && modelTag.isNullOrBlank())
            )
        )
        _showBlocklyCameraPopup.value = true
    }

    fun stopBlocklyCameraAi() {
        _showBlocklyCameraPopup.value = false
        stopProject()
    }

    fun startBlocklyVoiceAi(modelSpec: String) {
        val tokens = modelSpec.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val formatted = tokens.joinToString(" + ") { m ->
            when (m) {
                "GOOGLE_SPEECH" -> "Google Voice (en-IN)"
                "MOONSHINE_TINY" -> "Moonshine Tiny"
                "WHISPER_TINY" -> "Whisper Tiny"
                "KEYWORD_CNN" -> "Keyword CNN"
                else -> m
            }
        }.ifBlank { "Moonshine Tiny" }
        _activeBlocklyVoiceModel.value = formatted
        _showBlocklyVoicePopup.value = true
        app.mobileSensors.pauseMic()
        val mode = if ("GOOGLE_SPEECH" in tokens) {
            com.titanrover.ai.ai_engine.voice.VoiceEngineMode.GOOGLE_SPEECH
        } else {
            com.titanrover.ai.ai_engine.voice.VoiceEngineMode.MOONSHINE_TINY
        }
        app.voiceCommandService.startListening(true, mode)
    }

    fun stopBlocklyVoiceAi() {
        _showBlocklyVoicePopup.value = false
        if (app.voiceCommandService.isListening.value) {
            app.voiceCommandService.stopListening()
        }
        app.mobileSensors.resumeMic()
    }

    fun getLiveBlocklyStateJson(): String {
        val ov = app.projectRunner.overlayState.value
        val ph = app.mobileSensors.sensorFrame.value
        val t = app.usbBridge.telemetry.value
        val voice = app.voiceCommandService.lastCommand.value
        return org.json.JSONObject().apply {
            put("gesture", ov.gestureLabel ?: "")
            put("faceFeature", ov.faceFeatureLabel ?: "")
            put("faceCount", if (ov.faceFeatureLabel != null || ov.recognizedPerson != null) maxOf(1, ov.boxes.size) else 0)
            put("person", ov.recognizedPerson ?: "")
            put("objects", ov.detectedObjects.joinToString(",").lowercase())
            put("ocrText", ov.detectedText.lowercase())
            put("color", (ov.detectedColor ?: "").lowercase())
            put("colorPos", (ov.colorPosition ?: "").lowercase())
            put("linePos", (ov.linePosition ?: "").lowercase())
            put("lineError", ov.lineErrorPct)
            put("qrText", ov.detectedQrText.lowercase())
            put("cloudResult", (app.cloudVisionClient.lastResult.value?.summary ?: "").lowercase())
            put("voice", voice)
            put("s3Cm", t.sensors.s3Cm.toDouble())
            put("s1", t.sensors.s1)
            put("s2", t.sensors.s2)
            put("i2cDevs", org.json.JSONArray(t.i2cDevs))
            put("rollDeg", ph.imu.rollDeg.toDouble())
            put("pitchDeg", ph.imu.pitchDeg.toDouble())
            put("azimuthDeg", ph.imu.azimuthDeg.toDouble())
            put("accelX", ph.imu.accelX.toDouble())
            put("accelY", ph.imu.accelY.toDouble())
            put("accelZ", ph.imu.accelZ.toDouble())
            put("gyroX", ph.imu.gyroX.toDouble())
            put("gyroY", ph.imu.gyroY.toDouble())
            put("gyroZ", ph.imu.gyroZ.toDouble())
            put("micDb", ph.micDb.toDouble())
            put("gpsFix", ph.gps.hasFix)
            put("gpsLat", ph.gps.latitude)
            put("gpsLon", ph.gps.longitude)
            put("gpsAlt", ph.gps.altitudeM)
            put("gpsSpeed", ph.gps.speedMps.toDouble())
            put("batPct", ph.battery.levelPct)
            put("batTemp", ph.battery.tempC.toDouble())
        }.toString()
    }

    fun executeBlocklyMotors(dir: String, speed: Int) {
        val s = speed.coerceIn(0, 100)
        val cmd = when (dir) {
            "FWD" -> DriveCommand.arcade(s, 0)
            "REV" -> DriveCommand.arcade(-s, 0)
            "LEFT" -> DriveCommand.arcade(0, -s)
            "RIGHT" -> DriveCommand.arcade(0, s)
            else -> DriveCommand.STOP
        }
        app.usbBridge.sendDrive(cmd)
    }

    fun executeBlocklyMotorChannels(m1: Int, m2: Int, m3: Int, m4: Int) {
        app.usbBridge.sendDrive(
            DriveCommand(
                m1 = m1.coerceIn(-100, 100),
                m2 = m2.coerceIn(-100, 100),
                m3 = m3.coerceIn(-100, 100),
                m4 = m4.coerceIn(-100, 100)
            )
        )
    }

    fun executeBlocklyLedRgb(r: Int, g: Int, b: Int, on: Boolean) {
        app.usbBridge.sendLed(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255), on)
    }

    fun evalTitanReplSync(code: String): String {
        if (code.isBlank()) return ""
        val deferred = kotlinx.coroutines.CompletableDeferred<String>()
        val job = viewModelScope.launch {
            app.usbBridge.replOutput.collect { out ->
                if (!deferred.isCompleted) {
                    deferred.complete(if (out.err != null) "ERR:${out.err}" else out.out)
                }
            }
        }
        app.usbBridge.sendReplSnippet(code)
        return kotlinx.coroutines.runBlocking {
            try {
                kotlinx.coroutines.withTimeoutOrNull(700L) { deferred.await() } ?: ""
            } finally {
                job.cancel()
            }
        }
    }

    fun executeBlocklyServo(axis: String, angle: Float) {
        val cur = app.usbBridge.telemetry.value.servos
        val cfg = _servoAxesConfig.value
        val pan = if (axis == "PAN" && cfg.panEnabled) angle else if (cfg.panEnabled) cur.pan else 0f
        val tilt = if (axis == "TILT" && cfg.tiltEnabled) angle else if (cfg.tiltEnabled) cur.tilt else 0f
        val aux = if (axis == "AUX" && cfg.auxEnabled) angle else if (cfg.auxEnabled) cur.aux else 0f
        app.usbBridge.sendServo(ServoCommand(pan, tilt, aux))
    }

    fun executeBlocklyBuzzer(freq: Int, ms: Int) = app.usbBridge.sendBuzzer(freq, ms)

    fun executeBlocklyLed(color: String) {
        when (color) {
            "CYAN" -> app.usbBridge.sendLed(0, 229, 255, true)
            "GREEN" -> app.usbBridge.sendLed(0, 255, 128, true)
            "RED" -> app.usbBridge.sendLed(255, 40, 80, true)
            "PURPLE" -> app.usbBridge.sendLed(168, 85, 247, true)
            "GOLD" -> app.usbBridge.sendLed(255, 214, 0, true)
            else -> app.usbBridge.sendLed(0, 0, 0, false)
        }
    }

    fun toggleVoiceCommand() {
        if (isVoiceListening.value) {
            app.voiceCommandService.stopListening()
            assistantBrain.setListening(false)
        } else {
            app.voiceCommandService.startListening(true)
            assistantBrain.setListening(true)
        }
    }

    fun toggleCustomVoiceClassifier(enabled: Boolean) {
        _useCustomVoiceClassifier.value = enabled
        app.voiceCommandService.customAudioClassifier = if (enabled) { samples ->
            val match = app.teachableVoiceStore.classifyAudio(samples)
            if (match.isKnown) match.label.lowercase() else null
        } else null
    }

    fun addVoiceClass(name: String) {
        app.teachableVoiceStore.addClass(name)
        _voiceTrainerStatus.value = "Added voice class '$name'"
    }

    fun removeVoiceClass(id: String) = app.teachableVoiceStore.removeClass(id)

    fun recordVoiceSample(classId: String) {
        viewModelScope.launch {
            _voiceTrainerStatus.value = "Recording 1.2s... Speak now!"
            val res = app.teachableVoiceStore.recordSampleForClass(classId)
            _voiceTrainerStatus.value = res.fold(
                onSuccess = { it },
                onFailure = { "Record failed: ${it.message}" }
            )
        }
    }

    fun trainVoiceModel(epochs: Int) {
        viewModelScope.launch {
            _voiceTrainerStatus.value = "Training voice weights ($epochs epochs)..."
            val res = app.teachableVoiceStore.trainModel(epochs)
            _voiceTrainerStatus.value = res.fold(
                onSuccess = { it },
                onFailure = { "Train failed: ${it.message}" }
            )
        }
    }

    fun stopProject() {
        app.projectRunner.stopActiveProject()
    }

    fun startRobotMission(command: String) {
        ensureAgentVisionActive()
        robotMissionAgent.startMission(command)
    }

    fun sendAssistantPrompt(prompt: String) {
        ensureAgentVisionActive()
        assistantBrain.sendUserMessage(prompt)
    }

    fun toggleAssistantTts() = assistantBrain.setTtsEnabled(!assistantTtsEnabled.value)
    fun clearAssistantChat() = assistantBrain.clearChat()
    fun selectCloudLlmPreset(preset: CloudLlmPreset) = assistantBrain.selectPreset(preset)
    fun updateCloudLlmConfig(providerLabel: String, endpoint: String, apiKey: String, model: String) =
        assistantBrain.updateCloudConfig(providerLabel, endpoint, apiKey, model)

    private fun handleAssistantAppAction(action: String, arg: String): String {
        val low = arg.lowercase().trim()
        return when (action) {
            "switch_vision" -> {
                if (low == "off") {
                    stopProject()
                    "Turned camera AI off."
                } else if (low == "all" || low == "ultimate" || low.contains(",")) {
                    val caps = if (low == "all" || low == "ultimate") {
                        setOf(
                            AiCapability.TEXT_OCR,
                            AiCapability.OBJECT_DETECTION,
                            AiCapability.FACE_TRACKING,
                            AiCapability.FACE_RECOGNITION,
                            AiCapability.FACE_FEATURES,
                            AiCapability.GESTURE_RECOGNITION,
                            AiCapability.COLOR_LINE,
                            AiCapability.QR_TAG
                        )
                    } else {
                        buildSet {
                            if ("ocr" in low || "text" in low) add(AiCapability.TEXT_OCR)
                            if ("obj" in low || "yolo" in low) add(AiCapability.OBJECT_DETECTION)
                            if ("face_feat" in low || "express" in low || "smile" in low) add(AiCapability.FACE_FEATURES)
                            if ("face" in low || "person" in low) {
                                add(AiCapability.FACE_TRACKING)
                                add(AiCapability.FACE_RECOGNITION)
                            }
                            if ("hand" in low || "finger" in low || "gesture" in low) add(AiCapability.GESTURE_RECOGNITION)
                            if ("color" in low || "line" in low) add(AiCapability.COLOR_LINE)
                            if ("qr" in low || "tag" in low || "barcode" in low) add(AiCapability.QR_TAG)
                            if (isEmpty()) add(AiCapability.OBJECT_DETECTION)
                        }
                    }
                    val base = aiModels.firstOrNull { it.id == "robot_agent_vision" } ?: _selectedAiModel.value
                    _selectedAiModel.value = base
                    _enabledCapabilities.value = caps
                    app.projectRunner.startProject(
                        MultiFunctionVisionProject(
                            model = base,
                            activeCapabilities = caps,
                            teachableFaceStore = app.teachableFaceStore,
                            yolo26Detector = app.yolo26Detector,
                            depthEngine = multiLensDepthEngine,
                            activeZoomProvider = { _activeZoomRatio.value },
                            teachableObjectStore = app.teachableObjectStore
                        )
                    )
                    "Activated AI capabilities: ${caps.joinToString { it.label }}."
                } else {
                    val modelId = when {
                        "finger" in low || "hand" in low || "gesture" in low -> "finger_gesture"
                        "trained" in low -> "teachable_face_id"
                        "face" in low -> "face_detect"
                        "object" in low || "yolo" in low -> "object_detect"
                        else -> "robot_agent_vision"
                    }
                    val m = aiModels.firstOrNull { it.id == modelId } ?: aiModels.first()
                    selectAiModel(m)
                    launchSelectedAiModel()
                    "Switched camera AI to ${m.name}."
                }
            }
            "voice_control" -> {
                when (low) {
                    "start", "on", "listen" -> {
                        if (!app.voiceCommandService.isListening.value) {
                            app.voiceCommandService.startListening(true)
                        }
                        "Voice AI listening started."
                    }
                    "stop", "off" -> {
                        app.voiceCommandService.stopListening()
                        "Voice AI listening stopped."
                    }
                    else -> "Last voice command: '${app.voiceCommandService.lastCommand.value}'"
                }
            }
            "run_blockly" -> {
                val prog = app.blocklyLibraryStore.savedPrograms.value.firstOrNull {
                    it.name.contains(arg, ignoreCase = true)
                }
                if (prog != null) {
                    runBlocklyProgram(prog)
                    "Started Blockly program '${prog.name}'."
                } else {
                    "No Blockly program matching '$arg' found."
                }
            }
            "record_log" -> {
                if (low == "stop") {
                    app.sessionLogger.stopRecording()
                    "Stopped telemetry session recording."
                } else {
                    app.sessionLogger.startRecording()
                    "Started telemetry session recording."
                }
            }
            "send_repl" -> {
                sendReplSnippet(arg)
                "Sent MicroPython snippet to Titan PCB."
            }
            else -> "Done."
        }
    }

    private fun ensureAgentVisionActive() {
        val agentVision = aiModels.firstOrNull { it.id == "robot_agent_vision" } ?: _selectedAiModel.value
        val neededCaps = setOf(
            AiCapability.TEXT_OCR,
            AiCapability.OBJECT_DETECTION,
            AiCapability.FACE_TRACKING,
            AiCapability.FACE_RECOGNITION,
            AiCapability.FACE_FEATURES,
            AiCapability.GESTURE_RECOGNITION,
            AiCapability.COLOR_LINE,
            AiCapability.QR_TAG
        )
        if (activeProject.value == null || !neededCaps.all { it in _enabledCapabilities.value }) {
            _selectedAiModel.value = agentVision
            _enabledCapabilities.value = neededCaps
            app.projectRunner.startProject(
                MultiFunctionVisionProject(
                    model = agentVision,
                    activeCapabilities = neededCaps,
                    teachableFaceStore = app.teachableFaceStore,
                    yolo26Detector = app.yolo26Detector,
                    depthEngine = multiLensDepthEngine,
                    activeZoomProvider = { _activeZoomRatio.value },
                    teachableObjectStore = app.teachableObjectStore
                )
            )
        }
    }

    fun stopRobotMission() {
        robotMissionAgent.stopMission()
        assistantBrain.stopAgent()
    }

    fun startDepthAiProject() {
        app.projectRunner.startProject(
            StereoFocusDepthProject(
                yolo26Detector = app.yolo26Detector,
                depthEngine = multiLensDepthEngine,
                activeZoomProvider = { _activeZoomRatio.value }
            )
        )
    }

    fun setDepthLensMode(mode: DepthLensMode) = multiLensDepthEngine.setLensMode(mode)

    fun selectDepthTargetAnchor(anchorId: Int?) = multiLensDepthEngine.selectTargetAnchor(anchorId)

    fun tapCameraForTarget(nx: Float, ny: Float) {
        val hit = app.projectRunner.overlayState.value.depthObjects.firstOrNull { obj ->
            nx in obj.box.left..obj.box.right && ny in obj.box.top..obj.box.bottom
        }
        if (hit != null) {
            multiLensDepthEngine.selectTargetAnchor(hit.anchorId)
        } else if (multiLensDepthEngine.lockedTargetAnchorId.value != null) {
            multiLensDepthEngine.selectTargetAnchor(null)
        }
    }

    fun updateObservedZoomRatio(zoom: Float) {
        _activeZoomRatio.value = zoom
    }

    override fun onCleared() {
        super.onCleared()
        assistantBrain.shutdown()
    }

    fun sendReplSnippet(code: String) {
        _replHistory.value = (_replHistory.value + ReplOutput(out = "> $code")).takeLast(50)
        app.usbBridge.sendReplSnippet(code)
    }

    fun startCloudStream(endpoint: String, transport: StreamTransport, remoteControl: Boolean) {
        app.telemetryStreamer.configureAndStart(endpoint, transport, remoteControl)
    }

    fun stopCloudStream() = app.telemetryStreamer.stop()

    fun updateCloudApiConfig(config: CloudApiConfig) {
        app.cloudVisionClient.updateConfig(config)
    }

    fun analyzeKeyframe() {
        app.cloudVisionClient.analyzeKeyframe(app.projectRunner.latestJpegFrame.value)
    }

    fun toggleRecording() {
        if (loggerState.value.isRecording) {
            app.sessionLogger.stopRecording()
        } else {
            app.sessionLogger.startRecording()
        }
    }

    fun exportLogs(onReady: (Uri?) -> Unit) {
        app.sessionLogger.exportSessionZip(onReady)
    }

    companion object {
        fun factory(app: TitanRoverApp): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return DashboardViewModel(app) as T
                }
            }
    }
}

