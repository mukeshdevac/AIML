package com.titanrover.ai.ai_engine.agent

import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.TitanTelemetry
import com.titanrover.ai.core.usb_bridge.UsbBridge
import com.titanrover.ai.navigation.LocalSafetyGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

sealed class MissionStep {
    abstract val summary: String

    data class GoStraightUntilText(val targetText: String, val speed: Int = 48) : MissionStep() {
        override val summary: String get() = "Go straight until sign '$targetText'"
    }

    data class GoStraightUntilObject(val targetObject: String, val speed: Int = 48) : MissionStep() {
        override val summary: String get() = "Go straight until object '$targetObject'"
    }

    data class GoStraightMs(val durationMs: Long = 1500L, val speed: Int = 48) : MissionStep() {
        override val summary: String get() = "Drive straight ${(durationMs / 1000f)}s"
    }

    data class Turn(val right: Boolean, val degrees: Float = 85f) : MissionStep() {
        override val summary: String get() = "Turn ${if (right) "Right" else "Left"} ${degrees.toInt()}°"
    }

    data class WaitAtGoal(val goalName: String) : MissionStep() {
        override val summary: String get() = "Wait at '$goalName'"
    }
}

/**
 * Localized Embodied Robot AI Agent:
 * - Perceives itself as the Titan Robot with full access to live OCR, YOLO26, Face,
 *   Ultrasonic s3, Bumpers s1/s2, Phone IMU Compass, and Motors/Servos/Buzzer/LED.
 * - Parses natural-language multi-step navigation commands offline and executes them safely.
 */
class RobotMissionAgent(
    private val bridge: UsbBridge,
    private val overlayProvider: () -> VisionOverlayState,
    private val phoneSensorsProvider: () -> PhoneSensorFrame,
    private val safetyGuard: LocalSafetyGuard = LocalSafetyGuard(hardStopDistanceCm = 24f)
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _currentStepText = MutableStateFlow("Idle — ready for mission")
    val currentStepText: StateFlow<String> = _currentStepText.asStateFlow()

    private val _thoughtLog = MutableStateFlow<List<String>>(emptyList())
    val thoughtLog: StateFlow<List<String>> = _thoughtLog.asStateFlow()

    private var missionJob: Job? = null

    fun parseMission(command: String): List<MissionStep> {
        val norm = command.lowercase()
            .replace("untill", "until")
            .replace("foward", "forward")
            .replace("name board", "")
            .replace("board", "")
            .replace("text", "")
            .replace("sign", "")
            .trim()

        val clauses = norm
            .split(Regex("\\b(?:then|and then|once you find|once|after that|afterwards)\\b|,|\\."))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val steps = mutableListOf<MissionStep>()
        for (clause in clauses) {
            when {
                clause.contains("until") && (clause.contains("see") || clause.contains("find") || clause.contains("detect")) -> {
                    val target = clause.substringAfter("see", "")
                        .ifEmpty { clause.substringAfter("find", "") }
                        .ifEmpty { clause.substringAfter("detect", "") }
                        .replace("you", "")
                        .replace("a ", "")
                        .replace("the ", "")
                        .trim()
                    if (target.isNotEmpty()) {
                        if (isKnownYoloClass(target)) {
                            steps.add(MissionStep.GoStraightUntilObject(target))
                        } else {
                            steps.add(MissionStep.GoStraightUntilText(target))
                        }
                    }
                }
                clause.contains("take right") || clause.contains("turn right") || clause == "right" -> {
                    steps.add(MissionStep.Turn(right = true))
                }
                clause.contains("take left") || clause.contains("turn left") || clause == "left" -> {
                    steps.add(MissionStep.Turn(right = false))
                }
                clause.contains("wait") || clause.contains("stop") || clause.contains("halt") -> {
                    val goal = clause.replace("wait", "")
                        .replace("stop", "")
                        .replace("at", "")
                        .trim()
                        .ifEmpty { "destination" }
                    steps.add(MissionStep.WaitAtGoal(goal))
                }
                clause.contains("straight") || clause.contains("forward") || clause.contains("go") -> {
                    steps.add(MissionStep.GoStraightMs(1500L))
                }
            }
        }
        if (steps.isEmpty()) {
            steps.add(MissionStep.WaitAtGoal("standby"))
        }
        return steps
    }

    fun startMission(commandText: String) {
        stopMission()
        val steps = parseMission(commandText)
        _thoughtLog.value = listOf(
            "Robot Agent: Parsed ${steps.size} step(s): ${steps.joinToString(" -> ") { it.summary }}"
        )
        _isRunning.value = true

        missionJob = scope.launch {
            try {
                bridge.sendLed(0, 229, 255, true) // Cyber Cyan = Autonomous Mission Active
                for ((idx, step) in steps.withIndex()) {
                    if (!isActive || !_isRunning.value) break
                    val prefix = "[Step ${idx + 1}/${steps.size}]"
                    _currentStepText.value = "$prefix ${step.summary}"
                    logThought("$prefix Starting: ${step.summary}")

                    when (step) {
                        is MissionStep.GoStraightUntilText -> runDriveUntil(prefix, step.speed) { ov ->
                            fuzzyContains(ov.detectedText, step.targetText)
                        }
                        is MissionStep.GoStraightUntilObject -> runDriveUntil(prefix, step.speed) { ov ->
                            ov.detectedObjects.any { it.contains(step.targetObject, ignoreCase = true) }
                        }
                        is MissionStep.GoStraightMs -> {
                            val endMs = System.currentTimeMillis() + step.durationMs
                            runDriveUntil(prefix, step.speed) { System.currentTimeMillis() >= endMs }
                        }
                        is MissionStep.Turn -> executeImuTurn(prefix, step.right, step.degrees)
                        is MissionStep.WaitAtGoal -> {
                            bridge.sendDrive(DriveCommand.STOP)
                            bridge.sendLed(0, 255, 128, true) // Green = Goal Reached
                            bridge.sendBuzzer(1046, 220)
                            logThought("$prefix Arrived & waiting at '${step.goalName}'.")
                            _currentStepText.value = "Goal reached: Waiting at '${step.goalName}'"
                        }
                    }
                }
            } finally {
                bridge.sendDrive(DriveCommand.STOP)
                _isRunning.value = false
            }
        }
    }

    private suspend fun runDriveUntil(
        prefix: String,
        speed: Int,
        goalCondition: (VisionOverlayState) -> Boolean
    ) {
        var panDir = 1
        var panDeg = 0f
        var lastLogMs = 0L

        while (scope.isActive && _isRunning.value) {
            val ov = overlayProvider()
            val telem: TitanTelemetry = bridge.telemetry.value

            if (goalCondition(ov)) {
                bridge.sendDrive(DriveCommand.STOP)
                bridge.sendServo(ServoCommand.CENTER)
                bridge.sendBuzzer(1318, 120)
                logThought("$prefix Target spotted! (OCR='${ov.detectedText.take(40)}')")
                return
            }

            // Gentle pan sweep (-15°..+15°) to read corridor signs & doorways
            panDeg += panDir * 3f
            if (panDeg >= 15f || panDeg <= -15f) panDir = -panDir
            bridge.sendServo(ServoCommand(pan = panDeg, tilt = 0f))

            // Sensible obstacle avoidance check (Ultrasonic + Multi-Lens Vision Depth)
            val requested = DriveCommand.arcade(speed, 0)
            val safe = safetyGuard.filterDrive(requested, telem)
            val nearDepthObj = ov.depthObjects.minByOrNull { it.distanceMeters }
            val visionBlocked = nearDepthObj != null && nearDepthObj.distanceMeters < 0.58f
            if (safe.hazardReason != null || visionBlocked) {
                val reason = safe.hazardReason ?: "Vision Depth: ${nearDepthObj?.label} at ${"%.2f".format(nearDepthObj?.distanceMeters)}m"
                logThought("$prefix $reason — steering clear")
                bridge.sendDrive(DriveCommand.STOP)
                bridge.sendBuzzer(660, 100)
                delay(200L)
                // Sidestep turn away from obstacle
                bridge.sendDrive(DriveCommand.arcade(0, 45))
                delay(450L)
                bridge.sendDrive(DriveCommand.STOP)
            } else {
                bridge.sendDrive(safe.safeCommand)
            }

            val now = System.currentTimeMillis()
            if (now - lastLogMs > 1800L) {
                lastLogMs = now
                val depthTag = nearDepthObj?.let { "${it.label}@${"%.1f".format(it.distanceMeters)}m" } ?: "clear"
                logThought("$prefix Moving | s3=${"%.0f".format(telem.sensors.s3Cm)}cm | depth=$depthTag | OCR='${ov.detectedText.take(28)}'")
            }
            delay(100L)
        }
    }

    private suspend fun executeImuTurn(prefix: String, right: Boolean, targetDeltaDeg: Float) {
        val startHeading = phoneSensorsProvider().imu.azimuthDeg
        val turnPower = if (right) 50 else -50
        val startMs = System.currentTimeMillis()
        val maxTurnMs = 2200L // Failsafe timeout if indoor magnetometer drifts

        while (scope.isActive && _isRunning.value) {
            val curHeading = phoneSensorsProvider().imu.azimuthDeg
            val delta = abs(angleDiffDeg(curHeading, startHeading))
            val elapsed = System.currentTimeMillis() - startMs

            if (delta >= targetDeltaDeg || elapsed >= maxTurnMs) {
                bridge.sendDrive(DriveCommand.STOP)
                logThought("$prefix Turn complete (Δ=${delta.toInt()}° in ${elapsed}ms)")
                delay(200L)
                return
            }
            bridge.sendDrive(DriveCommand.arcade(0, turnPower))
            delay(60L)
        }
    }

    fun stopMission() {
        missionJob?.cancel()
        missionJob = null
        _isRunning.value = false
        _currentStepText.value = "Mission stopped"
        bridge.sendDrive(DriveCommand.STOP)
        bridge.sendLed(0, 0, 0, false)
    }

    private fun logThought(line: String) {
        _thoughtLog.value = (_thoughtLog.value + line).takeLast(30)
    }

    private fun fuzzyContains(ocrText: String, target: String): Boolean {
        if (ocrText.isBlank() || target.isBlank()) return false
        val hay = ocrText.lowercase()
        val tokens = target.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        return tokens.isNotEmpty() && tokens.all { hay.contains(it) }
    }

    private fun angleDiffDeg(a: Float, b: Float): Float {
        var d = (a - b + 540f) % 360f - 180f
        if (d < -180f) d += 360f
        return d
    }

    private fun isKnownYoloClass(word: String): Boolean {
        val common = setOf("person", "chair", "bottle", "cup", "laptop", "phone", "book", "table", "door")
        return common.any { word.contains(it) }
    }
}
