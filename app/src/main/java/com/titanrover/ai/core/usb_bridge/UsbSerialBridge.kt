package com.titanrover.ai.core.usb_bridge

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.EStopCommand
import com.titanrover.ai.core.models.ReplOutput
import com.titanrover.ai.core.models.SerialProtocol
import com.titanrover.ai.core.models.SerialProtocol.InboundMessage
import com.titanrover.ai.core.models.SerialProtocol.OutboundCommand
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.ServoLimits
import com.titanrover.ai.core.models.TitanTelemetry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong

/**
 * Non-blocking USB OTG Serial bridge (115200 baud, NDJSON) for LoF Titan (ESP32-S3).
 * Also delegates to [MockTitanBridge] when Mock/Simulator mode is enabled.
 */
class UsbSerialBridge(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : UsbBridge {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val commandQueue = CommandQueue()
    private val seqCounter = AtomicLong(1L)

    private val _connectionState = MutableStateFlow(UsbConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<UsbConnectionState> = _connectionState.asStateFlow()

    private val _statusMessage = MutableStateFlow("USB OTG disconnected")
    override val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _telemetry = MutableStateFlow(TitanTelemetry())
    override val telemetry: StateFlow<TitanTelemetry> = _telemetry.asStateFlow()

    private val _estopEngaged = MutableStateFlow(false)
    override val estopEngaged: StateFlow<Boolean> = _estopEngaged.asStateFlow()

    private val _replOutput = MutableSharedFlow<ReplOutput>(extraBufferCapacity = 32)
    override val replOutput: SharedFlow<ReplOutput> = _replOutput.asSharedFlow()

    private val _rawRxLines = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val rawRxLines: SharedFlow<String> = _rawRxLines.asSharedFlow()

    private val _servoClampedWarning = MutableStateFlow(false)
    override val servoClampedWarning: StateFlow<Boolean> = _servoClampedWarning.asStateFlow()

    override var servoLimits: ServoLimits = ServoCommand.DEFAULT_LIMITS

    private val mockBridge = MockTitanBridge(scope)
    @Volatile
    private var mockMode = false

    @Volatile
    private var supervisorTransferActive = false

    @Volatile
    private var estopByWatchdog = false

    private var serialPort: UsbSerialPort? = null
    private var txJob: Job? = null
    private var rxJob: Job? = null
    private var mockForwardJob: Job? = null
    private var receiverRegistered = false
    @Volatile
    private var bleActive = false

    private val bleClient: BleTitanClient by lazy {
        BleTitanClient(
            context = context,
            scope = scope,
            onStatus = { msg -> _statusMessage.value = msg },
            onConnected = { name ->
                bleActive = true
                _connectionState.value = UsbConnectionState.CONNECTED
                _statusMessage.value = "BLE Connected: $name"
                startBleTxWorker()
                watchdog.start()
            },
            onDisconnected = { reason ->
                val wasBle = bleActive
                bleActive = false
                if (wasBle || serialPort == null) {
                    watchdog.stop()
                    txJob?.cancel()
                    if (!mockMode) {
                        _connectionState.value = UsbConnectionState.DISCONNECTED
                        _statusMessage.value = reason
                    }
                }
            },
            onLineReceived = { line ->
                scope.launch { handleRxLine(line) }
            }
        )
    }

    override val bleDevices: StateFlow<List<BleScannedDevice>>
        get() = bleClient.scannedDevices

    override val isBleScanning: StateFlow<Boolean>
        get() = bleClient.scanningFlow

    private val watchdog = WatchdogTimer(
        scope = scope,
        onSendHeartbeat = {
            if (!mockMode && !supervisorTransferActive && _connectionState.value == UsbConnectionState.CONNECTED) {
                commandQueue.enqueue(
                    OutboundCommand.Heartbeat(
                        seq = seqCounter.getAndIncrement(),
                        ts = System.currentTimeMillis()
                    )
                )
            }
        },
        onWatchdogTrip = { reason ->
            if (!mockMode && !supervisorTransferActive) {
                estopByWatchdog = true
                engageEStop("watchdog:$reason")
            }
        },
        onWatchdogRecover = {
            if (!mockMode && estopByWatchdog) {
                estopByWatchdog = false
                releaseEStop()
            }
        }
    )

    override val watchdogStatus: StateFlow<WatchdogStatus>
        get() = if (mockMode) mockBridge.watchdogStatus else watchdog.status

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    if (granted && device != null && !mockMode) {
                        openDevice(device)
                    } else if (!granted) {
                        _connectionState.value = UsbConnectionState.PERMISSION_REQUIRED
                        _statusMessage.value = "USB OTG permission denied"
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (!mockMode) connectUsb()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (!mockMode) {
                        // Immediate fail-safe stop on physical USB disconnect
                        _estopEngaged.value = true
                        _statusMessage.value = "USB detached — motors stopped (E-STOP)"
                        disconnectUsbInternal(engageStop = true)
                    }
                }
            }
        }
    }

    override fun start() {
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(ACTION_USB_PERMISSION)
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(usbReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    override fun stop() {
        engageEStop("app_stop")
        disconnectUsbInternal(engageStop = true)
        if (bleActive) bleClient.disconnect(notify = false)
        mockBridge.stop()
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(usbReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        scope.cancel()
    }

    override fun setMockMode(enabled: Boolean) {
        if (mockMode == enabled) return
        mockMode = enabled
        if (enabled) {
            disconnectUsbInternal(engageStop = true)
            mockBridge.servoLimits = servoLimits
            mockBridge.start()
            _connectionState.value = UsbConnectionState.MOCK
            _statusMessage.value = "Mock/Simulator active (no hardware)"
            mockForwardJob?.cancel()
            mockForwardJob = scope.launch {
                launch { mockBridge.telemetry.collect { _telemetry.value = it } }
                launch { mockBridge.estopEngaged.collect { _estopEngaged.value = it } }
                launch { mockBridge.replOutput.collect { _replOutput.emit(it) } }
                launch { mockBridge.rawRxLines.collect { _rawRxLines.emit(it) } }
                launch { mockBridge.servoClampedWarning.collect { _servoClampedWarning.value = it } }
            }
        } else {
            mockForwardJob?.cancel()
            mockBridge.stop()
            _connectionState.value = UsbConnectionState.DISCONNECTED
            _statusMessage.value = "Mock stopped — USB OTG disconnected"
            connectUsb()
        }
    }

    override fun connectUsb() {
        if (mockMode) return
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        val driver = drivers.firstOrNull()
        if (driver == null) {
            _connectionState.value = UsbConnectionState.DISCONNECTED
            _statusMessage.value = "No LoF Titan USB serial device detected"
            return
        }

        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            _connectionState.value = UsbConnectionState.PERMISSION_REQUIRED
            _statusMessage.value = "Requesting USB OTG permission..."
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val permIntent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
            val pi = PendingIntent.getBroadcast(context, 0, permIntent, flags)
            usbManager.requestPermission(device, pi)
            return
        }

        openDevice(device)
    }

    private fun openDevice(device: UsbDevice) {
        scope.launch {
            _connectionState.value = UsbConnectionState.CONNECTING
            _statusMessage.value = "Opening ${device.productName ?: "ESP32-S3"} @ 115200..."
            try {
                val driver = UsbSerialProber.getDefaultProber().probeDevice(device)
                    ?: throw IllegalStateException("No USB serial driver for device")
                val conn = usbManager.openDevice(device)
                    ?: throw IllegalStateException("Unable to open USB device connection")
                val port = driver.ports.firstOrNull()
                    ?: throw IllegalStateException("No serial ports exposed on device")

                port.open(conn)
                port.setParameters(BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                port.dtr = true
                port.rts = true

                bleClient.disconnect(notify = false)
                bleActive = false
                serialPort = port
                _connectionState.value = UsbConnectionState.CONNECTED
                _statusMessage.value = "Connected to ${device.productName ?: "LoF Titan"} (115200 baud)"
                startWorkers(port)
                // Trigger LOF TITAN Supervisor to run /program/user.py immediately before heartbeats cancel autorun
                runCatching {
                    port.write("{\"cmd\":\"RUN\"}\n".toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                }
                watchdog.start()
                scope.launch {
                    kotlinx.coroutines.delay(1200L)
                    if (serialPort === port && _connectionState.value == UsbConnectionState.CONNECTED && _telemetry.value.receivedAtMs == 0L) {
                        runCatching {
                            port.write("{\"cmd\":\"RUN\"}\n".toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                        }
                    }
                }
            } catch (e: Exception) {
                _connectionState.value = UsbConnectionState.ERROR
                _statusMessage.value = "USB open failed: ${e.message}"
                disconnectUsbInternal(engageStop = true)
            }
        }
    }

    private fun startWorkers(port: UsbSerialPort) {
        txJob?.cancel()
        rxJob?.cancel()

        // Non-blocking TX worker
        txJob = scope.launch {
            while (isActive && serialPort === port) {
                try {
                    val cmd = commandQueue.dequeueNext()
                    if (supervisorTransferActive) continue
                    val line = SerialProtocol.encodeLine(cmd)
                    port.write(line.toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                } catch (e: Exception) {
                    _statusMessage.value = "USB TX error: ${e.message}"
                    disconnectUsbInternal(engageStop = true)
                    break
                }
            }
        }

        // Non-blocking NDJSON RX worker
        rxJob = scope.launch {
            val buffer = ByteArray(1024)
            val lineBuilder = StringBuilder()
            while (isActive && serialPort === port) {
                try {
                    val len = port.read(buffer, RX_POLL_TIMEOUT_MS)
                    if (len > 0) {
                        val chunk = String(buffer, 0, len, StandardCharsets.UTF_8)
                        for (ch in chunk) {
                            if (ch == '\n') {
                                val line = lineBuilder.toString().trim()
                                lineBuilder.setLength(0)
                                if (line.isNotEmpty()) {
                                    handleRxLine(line)
                                }
                            } else if (ch != '\r') {
                                lineBuilder.append(ch)
                            }
                        }
                    }
                } catch (e: Exception) {
                    _statusMessage.value = "USB RX error: ${e.message}"
                    disconnectUsbInternal(engageStop = true)
                    break
                }
            }
        }
    }

    private suspend fun handleRxLine(line: String) {
        _rawRxLines.emit(line)
        when (val msg = SerialProtocol.decodeLine(line)) {
            is InboundMessage.Telemetry -> {
                watchdog.onTelemetryReceived()
                _telemetry.value = msg.packet
                _estopEngaged.value = msg.packet.estop
            }
            is InboundMessage.Repl -> _replOutput.emit(msg.output)
            is InboundMessage.Ack -> {
                if (!msg.ok && msg.msg != null) {
                    _replOutput.emit(ReplOutput(seq = msg.seq, out = "", err = msg.msg))
                }
            }
            is InboundMessage.RawLine -> Unit
        }
    }

    override fun startBleScan() {
        if (mockMode) return
        bleClient.startScan()
    }

    override fun stopBleScan() {
        bleClient.stopScan()
    }

    override fun connectBleDevice(address: String) {
        if (mockMode) return
        disconnectUsbInternal(engageStop = false)
        _connectionState.value = UsbConnectionState.CONNECTING
        bleClient.connectToAddress(address)
    }

    override fun connectBle() {
        if (mockMode) return
        disconnectUsbInternal(engageStop = false)
        _connectionState.value = UsbConnectionState.CONNECTING
        bleClient.startConnect()
    }

    override fun disconnectBle() {
        bleActive = false
        watchdog.stop()
        txJob?.cancel()
        bleClient.disconnect(notify = true)
    }

    private fun startBleTxWorker() {
        txJob?.cancel()
        rxJob?.cancel()
        txJob = scope.launch {
            while (isActive && bleActive && bleClient.isConnected()) {
                try {
                    val cmd = commandQueue.dequeueNext()
                    if (supervisorTransferActive) continue
                    val line = SerialProtocol.encodeLine(cmd)
                    if (cmd is OutboundCommand.Drive) {
                        android.util.Log.i("TitanTx", "BLE TX: $line")
                    }
                    bleClient.sendLine(line)
                } catch (e: Exception) {
                    _statusMessage.value = "BLE TX error: ${e.message}"
                    disconnectBle()
                    break
                }
            }
        }
    }

    override fun disconnectUsb() {
        if (bleActive) {
            disconnectBle()
        } else {
            disconnectUsbInternal(engageStop = true)
        }
    }

    private fun disconnectUsbInternal(engageStop: Boolean) {
        if (engageStop) {
            commandQueue.clearMotionCommands()
            _estopEngaged.value = true
            try {
                val stopBytes = SerialProtocol.encodeLine(
                    OutboundCommand.Drive(seqCounter.getAndIncrement(), DriveCommand.STOP)
                ).toByteArray(StandardCharsets.UTF_8)
                serialPort?.write(stopBytes, 100)
            } catch (_: Exception) {
            }
        }
        watchdog.stop()
        txJob?.cancel()
        rxJob?.cancel()
        try {
            serialPort?.close()
        } catch (_: Exception) {
        }
        serialPort = null
        if (!mockMode && _connectionState.value != UsbConnectionState.ERROR) {
            _connectionState.value = UsbConnectionState.DISCONNECTED
        }
    }

    override fun sendDrive(cmd: DriveCommand) {
        if (mockMode) {
            mockBridge.sendDrive(cmd)
            return
        }
        if (_estopEngaged.value || _connectionState.value != UsbConnectionState.CONNECTED) return
        scope.launch {
            commandQueue.enqueue(
                OutboundCommand.Drive(seq = seqCounter.getAndIncrement(), cmd = cmd.clamped())
            )
        }
    }

    override fun sendServo(cmd: ServoCommand) {
        val clamped = cmd.clamped(servoLimits)
        _servoClampedWarning.value = clamped.wasClamped
        if (mockMode) {
            mockBridge.servoLimits = servoLimits
            mockBridge.sendServo(clamped.command)
            return
        }
        if (_connectionState.value != UsbConnectionState.CONNECTED) return
        scope.launch {
            commandQueue.enqueue(
                OutboundCommand.Servo(seq = seqCounter.getAndIncrement(), cmd = clamped.command)
            )
        }
    }

    override fun engageEStop(reason: String) {
        if (!reason.startsWith("watchdog:")) {
            estopByWatchdog = false
        }
        _estopEngaged.value = true
        commandQueue.clearMotionCommands()
        if (mockMode) {
            mockBridge.engageEStop(reason)
            return
        }
        scope.launch {
            commandQueue.enqueue(
                OutboundCommand.EStop(
                    seq = seqCounter.getAndIncrement(),
                    cmd = EStopCommand(engaged = true, reason = reason)
                )
            )
            commandQueue.enqueue(
                OutboundCommand.Drive(seq = seqCounter.getAndIncrement(), cmd = DriveCommand.STOP)
            )
        }
    }

    override fun releaseEStop() {
        estopByWatchdog = false
        if (mockMode) {
            mockBridge.releaseEStop()
            return
        }
        _estopEngaged.value = false
        scope.launch {
            commandQueue.enqueue(
                OutboundCommand.EStop(
                    seq = seqCounter.getAndIncrement(),
                    cmd = EStopCommand(engaged = false, reason = "manual_release")
                )
            )
        }
    }

    override fun sendReplSnippet(code: String) {
        if (code.isBlank()) return
        if (mockMode) {
            mockBridge.sendReplSnippet(code)
            return
        }
        scope.launch {
            commandQueue.enqueue(
                OutboundCommand.Repl(seq = seqCounter.getAndIncrement(), code = code.trim())
            )
        }
    }

    override fun sendBuzzer(freqHz: Int, durationMs: Int) {
        if (mockMode) {
            mockBridge.sendBuzzer(freqHz, durationMs)
            return
        }
        if (_connectionState.value != UsbConnectionState.CONNECTED) return
        scope.launch {
            commandQueue.enqueue(
                OutboundCommand.Buzzer(seq = seqCounter.getAndIncrement(), freqHz = freqHz, durationMs = durationMs)
            )
        }
    }

    override fun sendLed(r: Int, g: Int, b: Int, on: Boolean) {
        if (mockMode) {
            mockBridge.sendLed(r, g, b, on)
            return
        }
        if (_connectionState.value != UsbConnectionState.CONNECTED) return
        scope.launch {
            commandQueue.enqueue(
                OutboundCommand.Led(seq = seqCounter.getAndIncrement(), r = r, g = g, b = b, on = on)
            )
        }
    }

    override fun uploadProgram(pythonCode: String, runAfterUpload: Boolean, onProgress: (String) -> Unit) {
        if (mockMode) {
            mockBridge.uploadProgram(pythonCode, runAfterUpload, onProgress)
            return
        }
        val port = serialPort
        if (port == null || _connectionState.value != UsbConnectionState.CONNECTED) {
            onProgress("Error: USB OTG not connected")
            return
        }
        scope.launch {
            supervisorTransferActive = true
            watchdog.stop()
            try {
                val rawBytes = pythonCode.toByteArray(StandardCharsets.UTF_8)
                onProgress("Stopping active Titan program...")
                port.write("{\"cmd\":\"STOP\"}\n".toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                kotlinx.coroutines.delay(550L)

                onProgress("Initiating upload (${rawBytes.size} bytes)...")
                val progJson = "{\"cmd\":\"PROGRAM\",\"filename\":\"user.py\",\"size\":${rawBytes.size},\"checksum\":\"\"}\n"
                port.write(progJson.toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                kotlinx.coroutines.delay(300L)

                val chunkSize = 120
                var seq = 0
                var offset = 0
                val totalChunks = (rawBytes.size + chunkSize - 1) / chunkSize
                while (offset < rawBytes.size) {
                    val end = minOf(offset + chunkSize, rawBytes.size)
                    val slice = rawBytes.copyOfRange(offset, end)
                    val b64 = android.util.Base64.encodeToString(slice, android.util.Base64.NO_WRAP)
                    val chunkJson = "{\"cmd\":\"CHUNK\",\"seq\":$seq,\"data\":\"$b64\"}\n"
                    port.write(chunkJson.toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                    seq++
                    offset = end
                    onProgress("Uploading $seq/$totalChunks chunks...")
                    kotlinx.coroutines.delay(220L)
                }

                kotlinx.coroutines.delay(550L)
                if (runAfterUpload) {
                    onProgress("Running /program/user.py on Titan...")
                    port.write("{\"cmd\":\"RUN\"}\n".toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                    _statusMessage.value = "Blockly program running on Titan"
                    onProgress("Running on Titan")
                } else {
                    _statusMessage.value = "Uploaded Blockly program to Titan"
                    onProgress("Uploaded to /program/user.py")
                }
            } catch (e: Exception) {
                onProgress("Error: Upload failed: ${e.message}")
            } finally {
                supervisorTransferActive = false
            }
        }
    }

    override fun runUploadedProgram() {
        if (mockMode) {
            mockBridge.runUploadedProgram()
            return
        }
        val port = serialPort ?: return
        if (_connectionState.value != UsbConnectionState.CONNECTED) return
        scope.launch {
            watchdog.stop()
            runCatching {
                port.write("{\"cmd\":\"RUN\"}\n".toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                _statusMessage.value = "Running /program/user.py on Titan"
            }
        }
    }

    override fun stopUploadedProgram() {
        if (mockMode) {
            mockBridge.stopUploadedProgram()
            return
        }
        val port = serialPort ?: return
        if (_connectionState.value != UsbConnectionState.CONNECTED) return
        scope.launch {
            runCatching {
                port.write("{\"cmd\":\"STOP\"}\n".toByteArray(StandardCharsets.UTF_8), TX_TIMEOUT_MS)
                _statusMessage.value = "Stopped Titan program"
            }
        }
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.titanrover.ai.USB_PERMISSION"
        private const val BAUD_RATE = 115200
        private const val TX_TIMEOUT_MS = 150
        private const val RX_POLL_TIMEOUT_MS = 100
    }
}

