package com.titanrover.ai.ai_engine.projects

import android.annotation.SuppressLint
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.titanrover.ai.ai_engine.NormalizedBox
import com.titanrover.ai.ai_engine.RoverProject
import com.titanrover.ai.ai_engine.RoverProjectContext
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.TitanTelemetry
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * On-device ML Kit face/target tracking:
 * - Steers the 2-axis pan-tilt rig (GPIO 3 / GPIO 5) to center the target.
 * - Aligns the rover chassis (m1..m4) toward the pan angle & maintains safe distance.
 * - Runs 100% offline on-device without blocking CameraX or USB serial threads.
 */
class TargetTrackingProject : RoverProject {
    override val id: String = "target_tracking"
    override val name: String = "Vision Target Tracking"
    override val description: String = "On-device face tracking with pan-tilt + chassis alignment"

    private val options = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        .setMinFaceSize(0.12f)
        .build()
    private val detector = FaceDetection.getClient(options)
    private val isProcessing = AtomicBoolean(false)

    private var ctx: RoverProjectContext? = null
    private var panDeg = 0f
    private var tiltDeg = 5f
    private var lastTargetSeenMs = 0L

    override fun start(context: RoverProjectContext) {
        ctx = context
        panDeg = 0f
        tiltDeg = 5f
        lastTargetSeenMs = System.currentTimeMillis()
        context.sendServo(ServoCommand(pan = panDeg, tilt = tiltDeg, aux = 0f))
    }

    @SuppressLint("UnsafeOptInUsageError")
    override fun onFrame(imageProxy: ImageProxy, phoneSensors: PhoneSensorFrame): Boolean {
        val context = ctx ?: return false
        val mediaImage = imageProxy.image ?: return false
        if (!isProcessing.compareAndSet(false, true)) return false

        val rotation = imageProxy.imageInfo.rotationDegrees
        val imgW = if (rotation == 90 || rotation == 270) imageProxy.height.toFloat() else imageProxy.width.toFloat()
        val imgH = if (rotation == 90 || rotation == 270) imageProxy.width.toFloat() else imageProxy.height.toFloat()

        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)
        detector.process(inputImage)
            .addOnSuccessListener { faces ->
                val boxes = faces.mapIndexed { idx, face ->
                    val b = face.boundingBox
                    NormalizedBox(
                        left = (b.left / imgW).coerceIn(0f, 1f),
                        top = (b.top / imgH).coerceIn(0f, 1f),
                        right = (b.right / imgW).coerceIn(0f, 1f),
                        bottom = (b.bottom / imgH).coerceIn(0f, 1f),
                        label = "Target #${idx + 1}"
                    )
                }

                val primary = boxes.maxByOrNull { it.area }
                if (primary != null) {
                    lastTargetSeenMs = System.currentTimeMillis()
                    val errX = primary.centerX - 0.5f   // +right, -left
                    val errY = primary.centerY - 0.5f   // +down, -up

                    // Proportional pan-tilt slew (deadband 0.04)
                    if (abs(errX) > 0.04f) panDeg -= errX * 22f
                    if (abs(errY) > 0.04f) tiltDeg -= errY * 16f

                    val clamped = ServoCommand(pan = panDeg, tilt = tiltDeg).clamped().command
                    panDeg = clamped.pan
                    tiltDeg = clamped.tilt
                    context.sendServo(clamped)

                    // Align rover drive with pan angle + target apparent size
                    val turn = (panDeg * 0.9f).toInt().coerceIn(-55, 55)
                    val throttle = when {
                        primary.area < 0.06f -> 42
                        primary.area > 0.18f -> -25
                        else -> 0
                    }
                    context.sendDrive(DriveCommand.arcade(throttle, turn))

                    context.updateOverlay(
                        VisionOverlayState(
                            projectName = name,
                            boxes = boxes,
                            targetCrosshair = primary.centerX to primary.centerY,
                            activePanDeg = panDeg,
                            statusText = "Tracking | pan=${panDeg.toInt()}° tilt=${tiltDeg.toInt()}° thr=$throttle"
                        )
                    )
                } else {
                    if (System.currentTimeMillis() - lastTargetSeenMs > 700L) {
                        context.sendDrive(DriveCommand.STOP)
                    }
                    context.updateOverlay(
                        VisionOverlayState(
                            projectName = name,
                            boxes = emptyList(),
                            activePanDeg = panDeg,
                            statusText = "Searching for target..."
                        )
                    )
                }
            }
            .addOnCompleteListener {
                isProcessing.set(false)
                imageProxy.close()
            }
        return true
    }

    override fun onTelemetry(telemetry: TitanTelemetry, phoneSensors: PhoneSensorFrame) = Unit

    override fun stop() {
        ctx?.sendDrive(DriveCommand.STOP)
        ctx = null
    }
}

