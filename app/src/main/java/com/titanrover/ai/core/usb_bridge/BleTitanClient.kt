package com.titanrover.ai.core.usb_bridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wireless BLE GATT client for LOF TITAN (ESP32-S3).
 * Connects to service 4c4f4600-7469-7461-6e00-000000000001 and streams NDJSON
 * over CONTROL (write) and CONSOLE (notify) characteristics.
 */
@SuppressLint("MissingPermission")
class BleTitanClient(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onStatus: (String) -> Unit,
    private val onConnected: (deviceName: String) -> Unit,
    private val onDisconnected: (reason: String) -> Unit,
    private val onLineReceived: (String) -> Unit
) {
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = btManager?.adapter

    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var ctrlChar: BluetoothGattCharacteristic? = null
    private var fastDataChar: BluetoothGattCharacteristic? = null
    private var consoleChar: BluetoothGattCharacteristic? = null
    private var scanTimeoutJob: Job? = null

    private val isScanning = AtomicBoolean(false)
    private val isReady = AtomicBoolean(false)
    private val fastPathActive = AtomicBoolean(false)
    private val writeBusy = AtomicBoolean(false)
    private val writeQueue = ConcurrentLinkedQueue<Pair<BluetoothGattCharacteristic, ByteArray>>()
    private val rxLineBuffer = StringBuilder()
    private val cccdQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private var negotiatedMtuPayload = 180

    private val discoveredMap = LinkedHashMap<String, Pair<BluetoothDevice, BleScannedDevice>>()
    private val _scannedDevices = MutableStateFlow<List<BleScannedDevice>>(emptyList())
    val scannedDevices: StateFlow<List<BleScannedDevice>> = _scannedDevices.asStateFlow()
    private val _scanningFlow = MutableStateFlow(false)
    val scanningFlow: StateFlow<Boolean> = _scanningFlow.asStateFlow()

    fun isConnected(): Boolean = isReady.get() && gatt != null

    fun startScan() {
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            onStatus("Enable Bluetooth on phone first")
            _scanningFlow.value = false
            return
        }
        val leScanner = bt.bluetoothLeScanner
        if (leScanner == null) {
            onStatus("BLE scanner unavailable")
            _scanningFlow.value = false
            return
        }
        stopScan()
        discoveredMap.clear()
        _scannedDevices.value = emptyList()
        scanner = leScanner
        isScanning.set(true)
        _scanningFlow.value = true
        onStatus("Scanning for available LOF_TITAN...")

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        runCatching {
            leScanner.startScan(listOf(filter), settings, scanCallback)
        }.onFailure {
            runCatching { leScanner.startScan(scanCallback) }
        }

        scanTimeoutJob?.cancel()
        scanTimeoutJob = scope.launch {
            delay(12_000L)
            stopScan()
        }
    }

    fun stopScan() {
        scanTimeoutJob?.cancel()
        if (isScanning.compareAndSet(true, false)) {
            runCatching { scanner?.stopScan(scanCallback) }
        }
        _scanningFlow.value = false
    }

    fun connectToAddress(address: String) {
        stopScan()
        disconnect(notify = false)
        val entry = discoveredMap[address]
        val dev = entry?.first ?: runCatching { adapter?.getRemoteDevice(address) }.getOrNull()
        if (dev == null) {
            onDisconnected("Selected BLE device not found")
            return
        }
        val label = entry?.second?.name ?: dev.name ?: "LOF_TITAN"
        connectDevice(dev, label)
    }

    fun startConnect() {
        startScan()
    }

    fun disconnect(notify: Boolean = true) {
        scanTimeoutJob?.cancel()
        if (isScanning.compareAndSet(true, false)) {
            runCatching { scanner?.stopScan(scanCallback) }
        }
        isReady.set(false)
        fastPathActive.set(false)
        writeBusy.set(false)
        writeQueue.clear()
        cccdQueue.clear()
        ctrlChar = null
        fastDataChar = null
        consoleChar = null
        runCatching {
            gatt?.disconnect()
            gatt?.close()
        }
        gatt = null
        if (notify) {
            onDisconnected("BLE disconnected")
        }
    }

    fun sendLine(line: String): Boolean {
        val g = gatt ?: return false
        val ch = if (fastPathActive.get() && fastDataChar != null && !line.contains("\"cmd\":")) {
            fastDataChar!!
        } else {
            ctrlChar ?: return false
        }
        if (!isReady.get()) return false
        // Coalesce stale high-rate motion/heartbeat packets so BLE never lags behind
        if (line.contains("\"type\":\"servo\"") || line.contains("\"type\":\"drive\"") || line.contains("\"type\":\"hb\"")) {
            val tag = when {
                line.contains("\"type\":\"servo\"") -> "\"type\":\"servo\""
                line.contains("\"type\":\"drive\"") -> "\"type\":\"drive\""
                else -> "\"type\":\"hb\""
            }
            val it = writeQueue.iterator()
            while (it.hasNext()) {
                val existing = String(it.next().second, StandardCharsets.UTF_8)
                if (existing.contains(tag)) it.remove()
            }
        }
        val bytes = line.toByteArray(StandardCharsets.UTF_8)
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + negotiatedMtuPayload, bytes.size)
            writeQueue.offer(ch to bytes.copyOfRange(offset, end))
            offset = end
        }
        drainWriteQueue(g)
        return true
    }

    private fun drainWriteQueue(g: BluetoothGatt) {
        if (!writeBusy.compareAndSet(false, true)) return
        val next = writeQueue.poll()
        if (next == null) {
            writeBusy.set(false)
            return
        }
        val (ch, data) = next
        val wType = if (ch.uuid == CHAR_PROG_DATA_UUID) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, data, wType) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.writeType = wType
            @Suppress("DEPRECATION")
            ch.value = data
            @Suppress("DEPRECATION")
            g.writeCharacteristic(ch)
        }
        if (!ok) {
            writeBusy.set(false)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: ""
            val hasSvc = result.scanRecord?.serviceUuids?.any { it.uuid == SERVICE_UUID } == true
            if (hasSvc || name.startsWith("LOF_TITAN", ignoreCase = true)) {
                val addr = dev.address ?: return
                val label = name.ifEmpty { "LOF_TITAN" }
                synchronized(discoveredMap) {
                    discoveredMap[addr] = dev to BleScannedDevice(label, addr, result.rssi)
                    _scannedDevices.value = discoveredMap.values.map { it.second }
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning.set(false)
            _scanningFlow.value = false
            onDisconnected("BLE scan failed ($errorCode)")
        }
    }

    private fun connectDevice(device: BluetoothDevice, label: String) {
        onStatus("Connecting BLE to $label...")
        gatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    onStatus("BLE connected, requesting high priority...")
                    runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                    if (!g.requestMtu(247)) {
                        g.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    isReady.set(false)
                    ctrlChar = null
                    consoleChar = null
                    runCatching { g.close() }
                    if (gatt === g) gatt = null
                    onDisconnected("BLE disconnected")
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                negotiatedMtuPayload = (mtu - 5).coerceIn(20, 240)
                g.discoverServices()
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    onDisconnected("BLE service discovery failed")
                    return
                }
                runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                val svc = g.getService(SERVICE_UUID)
                if (svc == null) {
                    onDisconnected("LOF TITAN GATT service not found")
                    return
                }
                ctrlChar = svc.getCharacteristic(CHAR_CONTROL_UUID)
                fastDataChar = svc.getCharacteristic(CHAR_PROG_DATA_UUID)
                consoleChar = svc.getCharacteristic(CHAR_CONSOLE_UUID)
                if (ctrlChar == null || consoleChar == null) {
                    onDisconnected("LOF TITAN GATT characteristics missing")
                    return
                }
                cccdQueue.clear()
                consoleChar?.let { cccdQueue.addLast(it) }
                ctrlChar?.let { cccdQueue.addLast(it) }
                enableNextNotification(g, label)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                enableNextNotification(g, label)
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                writeBusy.set(false)
                drainWriteQueue(g)
            }

            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                val bytes = characteristic.value ?: return
                handleNotifyBytes(characteristic.uuid, bytes)
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                handleNotifyBytes(characteristic.uuid, value)
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    private fun enableNextNotification(g: BluetoothGatt, label: String) {
        val next = cccdQueue.removeFirstOrNull()
        if (next == null) {
            isReady.set(true)
            onConnected(label)
            sendLine("{\"cmd\":\"CONNECT\"}\n")
            scope.launch {
                delay(150L)
                sendLine("{\"cmd\":\"RUN\"}\n")
            }
            return
        }
        g.setCharacteristicNotification(next, true)
        val cccd = next.getDescriptor(CCCD_UUID)
        if (cccd == null) {
            enableNextNotification(g, label)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(cccd)
        }
    }

    private fun handleNotifyBytes(uuid: UUID, bytes: ByteArray) {
        if (uuid != CHAR_CONSOLE_UUID) return
        val chunk = String(bytes, StandardCharsets.UTF_8)
        for (ch in chunk) {
            if (ch == '\n') {
                val line = rxLineBuffer.toString().trim()
                rxLineBuffer.setLength(0)
                if (line.isNotEmpty()) {
                    if (line.contains("\"type\":\"telem\"")) {
                        fastPathActive.set(true)
                    }
                    scope.launch { onLineReceived(line) }
                }
            } else if (ch != '\r') {
                rxLineBuffer.append(ch)
                if (rxLineBuffer.length > 4096) rxLineBuffer.setLength(0)
            }
        }
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("4c4f4600-7469-7461-6e00-000000000001")
        val CHAR_CONTROL_UUID: UUID = UUID.fromString("4c4f4601-7469-7461-6e00-000000000001")
        val CHAR_PROG_DATA_UUID: UUID = UUID.fromString("4c4f4602-7469-7461-6e00-000000000001")
        val CHAR_CONSOLE_UUID: UUID = UUID.fromString("4c4f4604-7469-7461-6e00-000000000001")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
