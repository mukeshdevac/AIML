package com.titanrover.ai.ai_engine

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.titanrover.ai.core.mobile_sensors.MobileSensorService
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.ServoAxesConfig
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.usb_bridge.UsbBridge
import com.titanrover.ai.navigation.LocalSafetyGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Orchestrates pluggable [RoverProject] instances:
 * - CameraX frames run on a dedicated single-thread analyzer executor.
 * - Telemetry & sensor fusion run on Dispatchers.Default.
 * - Never blocks UI or USB serial I/O threads.
 */
class ProjectRunner(
    private val bridge: UsbBridge,
    private val mobileSensors: MobileSensorService,
    private val safetyGuard: LocalSafetyGuard = LocalSafetyGuard()
) : RoverProjectContext {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val _activeProject = MutableStateFlow<RoverProject?>(null)
    val activeProject: StateFlow<RoverProject?> = _activeProject.asStateFlow()

    private val _overlayState = MutableStateFlow(VisionOverlayState())
    val overlayState: StateFlow<VisionOverlayState> = _overlayState.asStateFlow()

    private val _latestJpegFrame = MutableStateFlow<ByteArray?>(null)
    val latestJpegFrame: StateFlow<ByteArray?> = _latestJpegFrame.asStateFlow()

    @Volatile
    var servoAxesConfig: ServoAxesConfig = ServoAxesConfig()

    private var telemetryJob: Job? = null
    @Volatile
    private var lastJpegCaptureMs = 0L
    @Volatile
    private var forceNextJpeg = false

    fun requestImmediateSnapshot() {
        forceNextJpeg = true
    }

    val imageAnalyzer = ImageAnalysis.Analyzer { imageProxy ->
        var asyncOwned = false
        try {
            maybeCaptureJpeg(imageProxy)
            asyncOwned = _activeProject.value?.onFrame(imageProxy, mobileSensors.sensorFrame.value) == true
        } finally {
            if (!asyncOwned) {
                imageProxy.close()
            }
        }
    }

    fun startProject(project: RoverProject) {
        stopActiveProject()
        _activeProject.value = project
        _overlayState.value = VisionOverlayState(
            projectName = project.name,
            statusText = "Starting ${project.name}..."
        )
        project.start(this)

        telemetryJob = scope.launch {
            bridge.telemetry.collect { telem ->
                _activeProject.value?.onTelemetry(telem, mobileSensors.sensorFrame.value)
            }
        }
    }

    fun stopActiveProject() {
        telemetryJob?.cancel()
        telemetryJob = null
        _activeProject.value?.stop()
        _activeProject.value = null
        bridge.sendDrive(DriveCommand.STOP)
        _overlayState.value = VisionOverlayState(
            projectName = "Idle",
            statusText = "Manual Control"
        )
    }

    override fun sendDrive(cmd: DriveCommand) {
        val guarded = safetyGuard.filterDrive(cmd, bridge.telemetry.value)
        if (guarded.hazardReason != null) {
            _overlayState.value = _overlayState.value.copy(hazardAlert = guarded.hazardReason)
        } else if (_overlayState.value.hazardAlert != null) {
            _overlayState.value = _overlayState.value.copy(hazardAlert = null)
        }
        bridge.sendDrive(guarded.safeCommand)
    }

    override fun sendServo(cmd: ServoCommand) {
        val cfg = servoAxesConfig
        val filtered = ServoCommand(
            pan = if (cfg.panEnabled) cmd.pan else 0f,
            tilt = if (cfg.tiltEnabled) cmd.tilt else 0f,
            aux = if (cfg.auxEnabled) cmd.aux else 0f
        )
        bridge.sendServo(filtered)
    }

    override fun updateOverlay(overlay: VisionOverlayState) {
        _overlayState.value = overlay
    }

    /**
     * Captures a throttled upright JPEG snapshot for cloud vision, logging, and Teachable Face capture.
     */
    private fun maybeCaptureJpeg(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (!forceNextJpeg && (now - lastJpegCaptureMs < 1500L)) return
        forceNextJpeg = false
        lastJpegCaptureMs = now

        try {
            val raw = image.toBitmap()
            val rot = image.imageInfo.rotationDegrees
            val upright = if (rot != 0) {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { raw.recycle() }
            } else raw

            val out = ByteArrayOutputStream()
            upright.compress(Bitmap.CompressFormat.JPEG, 75, out)
            upright.recycle()
            _latestJpegFrame.value = out.toByteArray()
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        stopActiveProject()
        analysisExecutor.shutdown()
    }
}

