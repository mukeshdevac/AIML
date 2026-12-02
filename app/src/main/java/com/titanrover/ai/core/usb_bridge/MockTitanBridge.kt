package com.titanrover.ai.core.usb_bridge

import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.MotorTelemetry
import com.titanrover.ai.core.models.ReplOutput
import com.titanrover.ai.core.models.RoverSensors
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.ServoLimits
import com.titanrover.ai.core.models.ServoTelemetry
import com.titanrover.ai.core.models.TitanTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

/**
 * Hardware-free LoF Titan simulator for testing vision, pan-tilt,
 * obstacle avoidance, and dashboard controls without a physical rover.
 */
class MockTitanBridge(
    private val scope: CoroutineScope
) : UsbBridge {

    private val _connectionState = MutableStateFlow(UsbConnectionState.MOCK)
    override val connectionState: StateFlow<UsbConnectionState> = _connectionState.asStateFlow()

    private val _statusMessage = MutableStateFlow("Mock/Simulator active")
    override val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _telemetry = MutableStateFlow(TitanTelemetry())
    override val telemetry: StateFlow<TitanTelemetry> = _telemetry.asStateFlow()

    private val _watchdogStatus = MutableStateFlow(WatchdogStatus(healthy = true))
    override val watchdogStatus: StateFlow<WatchdogStatus> = _watchdogStatus.asStateFlow()

    private val _estopEngaged = MutableStateFlow(false)
    override val estopEngaged: StateFlow<Boolean> = _estopEngaged.asStateFlow()

    private val _replOutput = MutableSharedFlow<ReplOutput>(extraBufferCapacity = 16)
    override val replOutput: SharedFlow<ReplOutput> = _replOutput.asSharedFlow()

    private val _rawRxLines = MutableSharedFlow<String>(extraBufferCapacity = 32)
    override val rawRxLines: SharedFlow<String> = _rawRxLines.asSharedFlow()

    private val _servoClampedWarning = MutableStateFlow(false)
    override val servoClampedWarning: StateFlow<Boolean> = _servoClampedWarning.asStateFlow()

    private val _bleDevices = MutableStateFlow<List<BleScannedDevice>>(emptyList())
    override val bleDevices: StateFlow<List<BleScannedDevice>> = _bleDevices.asStateFlow()

    private val _isBleScanning = MutableStateFlow(false)
    override val isBleScanning: StateFlow<Boolean> = _isBleScanning.asStateFlow()

    override var servoLimits: ServoLimits = ServoCommand.DEFAULT_LIMITS

    private var targetDrive = DriveCommand.STOP
    private var targetServo = ServoCommand.CENTER
    private var simJob: Job? = null
    private var seq = 1L

    override fun start() {
        stop()
        simJob = scope.launch {
            val startMs = System.currentTimeMillis()
            while (isActive) {
                val now = System.currentTimeMillis()
                val tSec = (now - startMs) / 1000.0
                val motors = if (_estopEngaged.value) DriveCommand.STOP else targetDrive

                // Simulated ultrasonic distance (cm) with angle-dependent obstacle profile
                val panFactor = abs(targetServo.pan) / 75f
                val simulatedDistCm = (85f + 45f * sin(tSec * 0.7).toFloat() - panFactor * 20f)
                    .coerceIn(12f, 250f)

                val pkt = TitanTelemetry(
                    seq = seq++,
                    tsMs = now - startMs,
                    motors = MotorTelemetry(motors.m1, motors.m2, motors.m3, motors.m4),
                    servos = ServoTelemetry(targetServo.pan, targetServo.aux, targetServo.tilt),
                    sensors = RoverSensors(
                        s1 = if (simulatedDistCm < 20f) 1 else 0,
                        s2 = 0,
                        s3Cm = simulatedDistCm
                    ),
                    i2cDevs = listOf(0x3C, 0x68),
                    uartRx = "",
                    battMv = 7950,
                    estop = _estopEngaged.value,
                    wdOk = true,
                    receivedAtMs = now
                )
                _telemetry.value = pkt
                _watchdogStatus.value = WatchdogStatus(
                    healthy = true,
                    lastHeartbeatSentMs = now,
                    lastTelemetryRxMs = now,
                    tripReason = null
                )
                delay(100L) // 10 Hz simulated telemetry
            }
        }
    }

    override fun stop() {
        simJob?.cancel()
        simJob = null
    }

    override fun connectUsb() = start()
    override fun disconnectUsb() = stop()
    override fun startBleScan() {
        _bleDevices.value = listOf(BleScannedDevice("LOF_TITAN_MOCK", "00:11:22:33:44:55", -48))
    }
    override fun stopBleScan() { _isBleScanning.value = false }
    override fun connectBleDevice(address: String) = start()
    override fun connectBle() = start()
    override fun disconnectBle() = stop()
    override fun setMockMode(enabled: Boolean) = Unit

    override fun sendDrive(cmd: DriveCommand) {
        targetDrive = if (_estopEngaged.value) DriveCommand.STOP else cmd.clamped()
    }

    override fun sendServo(cmd: ServoCommand) {
        val clamped = cmd.clamped(servoLimits)
        _servoClampedWarning.value = clamped.wasClamped
        targetServo = clamped.command
    }

    override fun engageEStop(reason: String) {
        _estopEngaged.value = true
        targetDrive = DriveCommand.STOP
    }

    override fun releaseEStop() {
        _estopEngaged.value = false
    }

    override fun sendReplSnippet(code: String) {
        scope.launch {
            val out = when {
                code.contains("i2c.scan") -> "[60, 104]"
                code.contains("batt") -> "7950 mV (Mock)"
                else -> "Mock exec OK: $code"
            }
            _replOutput.emit(ReplOutput(seq = seq++, out = out, err = null))
        }
    }

    override fun sendBuzzer(freqHz: Int, durationMs: Int) {
        scope.launch {
            _replOutput.emit(ReplOutput(seq = seq++, out = "Mock Buzzer: ${freqHz}Hz for ${durationMs}ms"))
        }
    }

    override fun sendLed(r: Int, g: Int, b: Int, on: Boolean) {
        scope.launch {
            _replOutput.emit(ReplOutput(seq = seq++, out = "Mock LED: on=$on RGB($r,$g,$b)"))
        }
    }

    override fun uploadProgram(pythonCode: String, runAfterUpload: Boolean, onProgress: (String) -> Unit) {
        scope.launch {
            onProgress("Mock: Uploading ${pythonCode.length} chars...")
            kotlinx.coroutines.delay(250L)
            onProgress(if (runAfterUpload) "Mock: Uploaded & Running on Titan" else "Mock: Uploaded to /program/user.py")
        }
    }

    override fun runUploadedProgram() {
        scope.launch {
            _replOutput.emit(ReplOutput(seq = seq++, out = "Mock: RUN /program/user.py"))
        }
    }

    override fun stopUploadedProgram() {
        scope.launch {
            _replOutput.emit(ReplOutput(seq = seq++, out = "Mock: STOP /program/user.py"))
        }
    }
}

