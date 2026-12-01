package com.titanrover.ai.navigation

import androidx.camera.core.ImageProxy
import com.titanrover.ai.ai_engine.RoverProject
import com.titanrover.ai.ai_engine.RoverProjectContext
import com.titanrover.ai.ai_engine.ScanSectorReading
import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.TitanTelemetry

/**
 * Multi-sensor obstacle avoidance with active pan scanning (-35° / 0° / +35°).
 * Operates 100% locally/offline using ultrasonic s3 (GPIO 6/19) + s1/s2 + IMU.
 */
class ObstacleAvoidanceProject(
    private val clearThresholdCm: Float = 45f
) : RoverProject {
    override val id: String = "obstacle_avoidance"
    override val name: String = "Pan-Scan Obstacle Avoidance"
    override val description: String = "Active -35°/0°/+35° ultrasonic scan + s1/s2 reflex navigation"

    private val scanAngles = listOf(-35f, 0f, 35f)
    private val sectorDistances = mutableMapOf(-35f to 100f, 0f to 100f, 35f to 100f)

    private var ctx: RoverProjectContext? = null
    private var scanIndex = 1
    private var lastStepMs = 0L
    private var avoidingUntilMs = 0L
    private var activeTurn = 0

    override fun start(context: RoverProjectContext) {
        ctx = context
        scanIndex = 1 // Start at 0°
        lastStepMs = System.currentTimeMillis()
        context.sendServo(ServoCommand(pan = 0f, tilt = 0f, aux = 0f))
    }

    override fun onFrame(imageProxy: ImageProxy, phoneSensors: PhoneSensorFrame): Boolean = false

    override fun onTelemetry(telemetry: TitanTelemetry, phoneSensors: PhoneSensorFrame) {
        val context = ctx ?: return
        val now = System.currentTimeMillis()
        val currentAngle = scanAngles[scanIndex]

        // Record ultrasonic s3 distance for the current pan angle
        val distCm = if (telemetry.sensors.s3Cm > 0f) telemetry.sensors.s3Cm else 200f
        sectorDistances[currentAngle] = distCm

        // Cycle pan servo across -35° / 0° / +35° every 320ms
        if (now - lastStepMs >= 320L) {
            lastStepMs = now
            scanIndex = (scanIndex + 1) % scanAngles.size
            val nextAngle = scanAngles[scanIndex]
            context.sendServo(ServoCommand(pan = nextAngle, tilt = 0f, aux = 0f))
        }

        val leftDist = sectorDistances[-35f] ?: 100f
        val centerDist = sectorDistances[0f] ?: 100f
        val rightDist = sectorDistances[35f] ?: 100f
        val bumperHit = telemetry.sensors.s1 != 0 || telemetry.sensors.s2 != 0

        val driveCmd = when {
            bumperHit || centerDist < 22f -> {
                avoidingUntilMs = now + 500L
                activeTurn = if (leftDist >= rightDist) -60 else 60
                DriveCommand.arcade(-38, activeTurn)
            }
            now < avoidingUntilMs -> {
                DriveCommand.arcade(0, activeTurn)
            }
            centerDist < clearThresholdCm -> {
                val turn = if (leftDist >= rightDist) -50 else 50
                DriveCommand.arcade(15, turn)
            }
            leftDist < 30f -> DriveCommand.arcade(38, 30)
            rightDist < 30f -> DriveCommand.arcade(38, -30)
            else -> DriveCommand.arcade(48, 0)
        }

        context.sendDrive(driveCmd)

        val sectors = scanAngles.map { angle ->
            val d = sectorDistances[angle] ?: 100f
            ScanSectorReading(
                angleDeg = angle,
                distanceCm = d,
                isBlocked = d < clearThresholdCm
            )
        }
        context.updateOverlay(
            VisionOverlayState(
                projectName = name,
                scanSectors = sectors,
                activePanDeg = currentAngle,
                statusText = "L:${leftDist.toInt()}cm C:${centerDist.toInt()}cm R:${rightDist.toInt()}cm | hdg=${phoneSensors.imu.azimuthDeg.toInt()}°"
            )
        )
    }

    override fun stop() {
        ctx?.sendDrive(DriveCommand.STOP)
        ctx?.sendServo(ServoCommand.CENTER)
        ctx = null
    }
}

