package com.titanrover.ai.core.usb_bridge

import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.ReplOutput
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.ServoLimits
import com.titanrover.ai.core.models.TitanTelemetry
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class UsbConnectionState {
    DISCONNECTED,
    PERMISSION_REQUIRED,
    CONNECTING,
    CONNECTED,
    MOCK,
    ERROR
}

data class WatchdogStatus(
    val healthy: Boolean = false,
    val lastHeartbeatSentMs: Long = 0L,
    val lastTelemetryRxMs: Long = 0L,
    val tripReason: String? = null
)

data class BleScannedDevice(
    val name: String,
    val address: String,
    val rssi: Int
)

interface UsbBridge {
    val connectionState: StateFlow<UsbConnectionState>
    val statusMessage: StateFlow<String>
    val telemetry: StateFlow<TitanTelemetry>
    val watchdogStatus: StateFlow<WatchdogStatus>
    val estopEngaged: StateFlow<Boolean>
    val replOutput: SharedFlow<ReplOutput>
    val rawRxLines: SharedFlow<String>
    val servoClampedWarning: StateFlow<Boolean>
    val bleDevices: StateFlow<List<BleScannedDevice>>
    val isBleScanning: StateFlow<Boolean>

    var servoLimits: ServoLimits

    fun start()
    fun stop()
    fun connectUsb()
    fun disconnectUsb()
    fun startBleScan()
    fun stopBleScan()
    fun connectBleDevice(address: String)
    fun connectBle()
    fun disconnectBle()
    fun setMockMode(enabled: Boolean)

    fun sendDrive(cmd: DriveCommand)
    fun sendServo(cmd: ServoCommand)
    fun sendBuzzer(freqHz: Int, durationMs: Int)
    fun sendLed(r: Int, g: Int, b: Int, on: Boolean)
    fun engageEStop(reason: String = "manual")
    fun releaseEStop()
    fun sendReplSnippet(code: String)

    fun uploadProgram(pythonCode: String, runAfterUpload: Boolean = true, onProgress: (String) -> Unit = {})
    fun runUploadedProgram()
    fun stopUploadedProgram()
}

