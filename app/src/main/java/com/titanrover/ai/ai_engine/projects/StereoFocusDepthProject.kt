package com.titanrover.ai.ai_engine.projects

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import com.titanrover.ai.ai_engine.NormalizedBox
import com.titanrover.ai.ai_engine.RoverProject
import com.titanrover.ai.ai_engine.RoverProjectContext
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.ai_engine.depth.MultiLensDepthEngine
import com.titanrover.ai.ai_engine.yolo.Yolo26Detector
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.TitanTelemetry
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Human-like Multi-Lens Stereo & Focal-Length Depth AI Project:
 * 1. Detects objects via YOLO26.
 * 2. Fixates sequentially on each object, adjusting focal length / zoom & auto-focus.
 * 3. Computes object distance (m) and applies depth to the entire object for navigation.
 */
class StereoFocusDepthProject(
    private val yolo26Detector: Yolo26Detector,
    private val depthEngine: MultiLensDepthEngine,
    private val activeZoomProvider: () -> Float
) : RoverProject {

    override val id: String = "stereo_focus_depth"
    override val name: String = "Human-Fixation Depth AI"
    override val description: String =
        "Uses YOLO26 + multi-lens focal length & sequential object fixation to measure object distance without LiDAR."

    private val processing = AtomicBoolean(false)
    private var ctx: RoverProjectContext? = null

    override fun start(context: RoverProjectContext) {
        ctx = context
        context.updateOverlay(
            VisionOverlayState(
                projectName = name,
                statusText = if (depthEngine.capabilities.isMultiLensSupported) {
                    "Multi-Lens Ready (${depthEngine.capabilities.lenses.size} lenses) — fixating..."
                } else {
                    "Single-Lens Focal Depth — fixating..."
                }
            )
        )
    }

    override fun onFrame(imageProxy: ImageProxy, phoneSensors: PhoneSensorFrame): Boolean {
        val context = ctx ?: return false
        if (!processing.compareAndSet(false, true)) return false

        val rotation = imageProxy.imageInfo.rotationDegrees
        val zoom = activeZoomProvider()
        val runYolo = depthEngine.shouldRunYoloNow(phoneSensors.imu)

        if (!runYolo) {
            // Low-power human-like IMU Gyro+Magnetometer AR projection (< 1ms, 0% YOLO CPU)
            val w = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
            val h = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height
            val depthEstimates = depthEngine.reprojectLockedAnchors(w, h, zoom, phoneSensors.imu)
            publishDepthOverlay(context, depthEstimates, zoom, inferMs = 0L)
            processing.set(false)
            return false
        }

        val bmp = toUprightBitmap(imageProxy, rotation)
        if (bmp == null) {
            processing.set(false)
            return false
        }

        try {
            val startNs = System.nanoTime()
            val yoloBoxes = yolo26Detector.detect(bmp)
            val midasGrid = if (yoloBoxes.isNotEmpty()) {
                depthEngine.midasEstimator.inferNormalizedDisparityGrid(bmp)
            } else null
            val depthEstimates = depthEngine.estimateSceneDepth(
                yoloBoxes = yoloBoxes,
                frameWidthPx = bmp.width,
                frameHeightPx = bmp.height,
                activeZoomRatio = zoom,
                imu = phoneSensors.imu,
                midasGrid = midasGrid,
                frameBitmap = bmp
            )
            val inferMs = (System.nanoTime() - startNs) / 1_000_000L
            publishDepthOverlay(context, depthEstimates, zoom, inferMs)
        } finally {
            bmp.recycle()
            processing.set(false)
        }
        return false
    }

    private fun publishDepthOverlay(
        context: RoverProjectContext,
        depthEstimates: List<com.titanrover.ai.ai_engine.DepthObjectEstimate>,
        zoom: Float,
        inferMs: Long
    ) {
        val labeledBoxes = depthEstimates.map { est ->
            val prioIcon = if (est.priority == "DYNAMIC") "⚡" else "📌"
            val fixIcon = if (est.isFixated) "◎ " else ""
            val shirt = est.appearanceTag?.let { " ($it)" } ?: ""
            val tag = "$fixIcon$prioIcon#${est.anchorId} ${est.label}$shirt • ${"%.2f".format(est.distanceMeters)}m"
            NormalizedBox(
                left = est.box.left,
                top = est.box.top,
                right = est.box.right,
                bottom = est.box.bottom,
                label = tag,
                confidence = est.box.confidence
            )
        }

        val fixated = depthEstimates.firstOrNull { it.isFixated }
        val nearest = depthEstimates.minByOrNull { it.distanceMeters }
        val hazard = if (nearest != null && nearest.distanceMeters < 0.65f) {
            "Close object: ${nearest.label} at ${"%.2f".format(nearest.distanceMeters)}m"
        } else null
        val scanMode = depthEngine.getCurrentScanModeLabel()

        context.updateOverlay(
            VisionOverlayState(
                projectName = name,
                boxes = labeledBoxes,
                targetCrosshair = fixated?.let { it.box.centerX to it.box.centerY },
                statusText = "${inferMs}ms | $scanMode | ${depthEstimates.size} obj",
                hazardAlert = hazard,
                detectedObjects = depthEstimates.map { it.label },
                depthObjects = depthEstimates,
                fixatedObjectLabel = fixated?.let { "${it.label} (${"%.2f".format(it.distanceMeters)}m)" },
                activeZoomRatio = zoom,
                depthScanMode = scanMode
            )
        )
    }

    override fun onTelemetry(telemetry: TitanTelemetry, phoneSensors: PhoneSensorFrame) {
        // Passive depth estimation; navigation loop reads overlayState.depthObjects
    }

    override fun stop() {
        ctx?.sendDrive(DriveCommand.STOP)
        ctx = null
    }

    private fun toUprightBitmap(imageProxy: ImageProxy, rotationDeg: Int): Bitmap? {
        return try {
            val raw = imageProxy.toBitmap()
            if (rotationDeg == 0) {
                raw
            } else {
                val matrix = Matrix().apply { postRotate(rotationDeg.toFloat()) }
                val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                raw.recycle()
                rotated
            }
        } catch (_: Exception) {
            null
        }
    }
}
