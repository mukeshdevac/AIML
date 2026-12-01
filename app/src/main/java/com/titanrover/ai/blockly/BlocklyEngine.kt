package com.titanrover.ai.blockly

import com.titanrover.ai.ai_engine.VisionOverlayState
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.ServoAxesConfig
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.TitanTelemetry
import com.titanrover.ai.core.usb_bridge.UsbBridge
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

/**
 * Executes Blockly AST programs (nested WHILE loops, IF conditions, AI/Sensor checks,
 * and Titan motor/servo/buzzer/LED actions) asynchronously on Dispatchers.Default.
 */
class BlocklyEngine(
    private val bridge: UsbBridge,
    private val overlayProvider: () -> VisionOverlayState,
    private val phoneSensorsProvider: () -> PhoneSensorFrame,
    private val voiceCommandProvider: () -> String,
    private val servoAxesProvider: () -> ServoAxesConfig
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _runningProgramName = MutableStateFlow<String?>(null)
    val runningProgramName: StateFlow<String?> = _runningProgramName.asStateFlow()

    private val _activeBlockId = MutableStateFlow<String?>(null)
    val activeBlockId: StateFlow<String?> = _activeBlockId.asStateFlow()

    private val _executionLog = MutableStateFlow("Blockly idle")
    val executionLog: StateFlow<String> = _executionLog.asStateFlow()

    private var runJob: Job? = null
    private var curPan = 0f
    private var curTilt = 0f
    private var curAux = 0f

    fun startProgram(program: BlocklyProgram) {
        stopProgram()
        _isRunning.value = true
        _runningProgramName.value = program.name
        _executionLog.value = "Running '${program.name}'..."

        runJob = scope.launch {
            try {
                executeBlockList(program.blocks)
            } finally {
                _isRunning.value = false
                _activeBlockId.value = null
                _runningProgramName.value = null
                bridge.sendDrive(DriveCommand.STOP)
            }
        }
    }

    fun stopProgram() {
        runJob?.cancel()
        runJob = null
        _isRunning.value = false
        _activeBlockId.value = null
        _runningProgramName.value = null
        _executionLog.value = "Stopped"
        bridge.sendDrive(DriveCommand.STOP)
    }

    private suspend fun executeBlockList(blocks: List<BlockNode>) {
        for (node in blocks) {
            if (!scope.isActive || !_isRunning.value) break
            executeNode(node)
        }
    }

    private suspend fun executeNode(node: BlockNode) {
        _activeBlockId.value = node.id
        when (node) {
            is BlockNode.WhileLoop -> {
                while (scope.isActive && _isRunning.value && evalCondition(node.condition)) {
                    executeBlockList(node.body)
                    delay(40L) // Yield so CPU & serial stay responsive
                }
            }
            is BlockNode.IfBlock -> {
                if (evalCondition(node.condition)) {
                    executeBlockList(node.thenBody)
                }
            }
            is BlockNode.SetMotors -> {
                _executionLog.value = "Motors: ${node.label}"
                bridge.sendDrive(DriveCommand(node.m1, node.m2, node.m3, node.m4))
            }
            is BlockNode.SetServo -> {
                val axes = servoAxesProvider()
                when (node.axis) {
                    ServoAxisTarget.PAN -> if (axes.panEnabled) curPan = node.angleDeg
                    ServoAxisTarget.TILT -> if (axes.tiltEnabled) curTilt = node.angleDeg
                    ServoAxisTarget.AUX -> if (axes.auxEnabled) curAux = node.angleDeg
                }
                _executionLog.value = "Servo ${node.axis.name} -> ${node.angleDeg.toInt()}°"
                bridge.sendServo(ServoCommand(curPan, curTilt, curAux))
            }
            is BlockNode.PlayBuzzer -> {
                _executionLog.value = "Buzzer ${node.freqHz}Hz (${node.durationMs}ms)"
                bridge.sendBuzzer(node.freqHz, node.durationMs)
            }
            is BlockNode.SetLed -> {
                _executionLog.value = "LED ${node.colorName} (${if (node.on) "ON" else "OFF"})"
                bridge.sendLed(node.r, node.g, node.b, node.on)
            }
            is BlockNode.WaitMs -> {
                delay(node.ms.coerceIn(20L, 5000L))
            }
        }
    }

    private fun evalCondition(cond: BlockConditionType): Boolean {
        val overlay = overlayProvider()
        val phone = phoneSensorsProvider()
        val voice = voiceCommandProvider()
        val telem: TitanTelemetry = bridge.telemetry.value

        return when (cond) {
            BlockConditionType.ALWAYS -> true
            BlockConditionType.GESTURE_2_FINGERS -> overlay.gestureLabel?.contains("2 Fingers") == true
            BlockConditionType.GESTURE_5_FINGERS -> overlay.gestureLabel?.contains("5 Fingers") == true
            BlockConditionType.GESTURE_FIST -> overlay.gestureLabel?.contains("Fist") == true
            BlockConditionType.FACE_SMILING -> overlay.faceFeatureLabel?.contains("Smiling") == true
            BlockConditionType.FACE_EYES_CLOSED -> overlay.faceFeatureLabel?.contains("Eyes Closed") == true
            BlockConditionType.FACE_RECOGNIZED -> !overlay.recognizedPerson.isNullOrBlank()
            BlockConditionType.VOICE_FORWARD -> voice.contains("forward") || voice.contains("go")
            BlockConditionType.VOICE_STOP -> voice.contains("stop") || voice.contains("halt")
            BlockConditionType.VOICE_BEEP -> voice.contains("beep") || voice.contains("horn")
            BlockConditionType.ULTRASONIC_LT_25 -> telem.sensors.s3Cm in 0.1f..25f
            BlockConditionType.PHONE_TILT_LEFT -> phone.imu.rollDeg < -18f
            BlockConditionType.PHONE_TILT_RIGHT -> phone.imu.rollDeg > 18f
            BlockConditionType.SENSOR_S1_HIGH -> telem.sensors.s1 != 0
        }
    }
}
