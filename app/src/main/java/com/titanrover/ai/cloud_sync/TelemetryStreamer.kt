package com.titanrover.ai.cloud_sync

import android.util.Base64
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.SerialProtocol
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.floatOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.concurrent.TimeUnit

enum class StreamTransport {
    WEBSOCKET,
    MQTT
}

data class StreamerState(
    val enabled: Boolean = false,
    val connected: Boolean = false,
    val pausedForLatency: Boolean = false,
    val transport: StreamTransport = StreamTransport.WEBSOCKET,
    val endpoint: String = "wss://echo.websocket.events",
    val lastError: String? = null
)

@Serializable
data class CloudTelemetryEnvelope(
    val ts: Long,
    val rover: TitanTelemetry,
    val phone: PhoneSensorFrame,
    val snapshotB64: String? = null
)

/**
 * Throttled telemetry/snapshot streamer and remote-control receiver over WebSockets or MQTT.
 * Automatically pauses remote control and stops rover on HIGH_LATENCY or OFFLINE.
 */
class TelemetryStreamer(
    private val networkMonitor: NetworkStateMonitor,
    private val bridge: UsbBridge,
    private val telemetryProvider: () -> TitanTelemetry,
    private val phoneSensorsProvider: () -> PhoneSensorFrame,
    private val latestJpegProvider: () -> ByteArray?
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .readTimeout(5, TimeUnit.SECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(StreamerState())
    val state: StateFlow<StreamerState> = _state.asStateFlow()

    private var webSocket: WebSocket? = null
    private var mqttClient: MqttClient? = null
    private var streamJob: Job? = null

    fun configureAndStart(endpoint: String, transport: StreamTransport, remoteControlEnabled: Boolean) {
        stop()
        _state.value = StreamerState(
            enabled = true,
            transport = transport,
            endpoint = endpoint
        )

        streamJob = scope.launch {
            var lastSnapshotMs = 0L
            while (isActive && _state.value.enabled) {
                val net = networkMonitor.status.value
                if (net.quality != NetworkQuality.ONLINE) {
                    if (!_state.value.pausedForLatency) {
                        _state.value = _state.value.copy(pausedForLatency = true, connected = false)
                        if (remoteControlEnabled) {
                            bridge.sendDrive(DriveCommand.STOP)
                        }
                        closeSockets()
                    }
                    delay(1000L)
                    continue
                }

                if (_state.value.pausedForLatency) {
                    _state.value = _state.value.copy(pausedForLatency = false)
                }

                ensureConnected(endpoint, transport, remoteControlEnabled)

                val now = System.currentTimeMillis()
                val includeSnap = (now - lastSnapshotMs) >= 2000L
                val snapB64 = if (includeSnap) {
                    lastSnapshotMs = now
                    latestJpegProvider()?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
                } else null

                val payload = SerialProtocol.json.encodeToString(
                    CloudTelemetryEnvelope(
                        ts = now,
                        rover = telemetryProvider(),
                        phone = phoneSensorsProvider(),
                        snapshotB64 = snapB64
                    )
                )
                sendPayload(transport, payload)
                delay(500L) // Throttled 2 Hz telemetry uplink
            }
        }
    }

    private fun ensureConnected(endpoint: String, transport: StreamTransport, remoteControlEnabled: Boolean) {
        when (transport) {
            StreamTransport.WEBSOCKET -> {
                if (webSocket != null) return
                val req = Request.Builder().url(endpoint).build()
                webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, response: Response) {
                        _state.value = _state.value.copy(connected = true, lastError = null)
                    }

                    override fun onMessage(ws: WebSocket, text: String) {
                        if (remoteControlEnabled) handleRemoteCommand(text)
                    }

                    override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                        _state.value = _state.value.copy(connected = false, lastError = t.message)
                        webSocket = null
                    }

                    override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                        _state.value = _state.value.copy(connected = false)
                        webSocket = null
                    }
                })
            }
            StreamTransport.MQTT -> {
                if (mqttClient?.isConnected == true) return
                try {
                    val client = MqttClient(endpoint, "titan_rover_${System.currentTimeMillis()}", MemoryPersistence())
                    client.setCallback(object : MqttCallback {
                        override fun connectionLost(cause: Throwable?) {
                            _state.value = _state.value.copy(connected = false, lastError = cause?.message)
                        }

                        override fun messageArrived(topic: String?, message: MqttMessage?) {
                            val text = message?.toString() ?: return
                            if (remoteControlEnabled) handleRemoteCommand(text)
                        }

                        override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
                    })
                    val opts = MqttConnectOptions().apply {
                        isAutomaticReconnect = true
                        isCleanSession = true
                        connectionTimeout = 5
                    }
                    client.connect(opts)
                    client.subscribe("titanrover/cmd", 0)
                    mqttClient = client
                    _state.value = _state.value.copy(connected = true, lastError = null)
                } catch (e: Exception) {
                    _state.value = _state.value.copy(connected = false, lastError = e.message)
                }
            }
        }
    }

    private fun sendPayload(transport: StreamTransport, payload: String) {
        try {
            when (transport) {
                StreamTransport.WEBSOCKET -> webSocket?.send(payload)
                StreamTransport.MQTT -> {
                    val client = mqttClient
                    if (client?.isConnected == true) {
                        client.publish("titanrover/telemetry", MqttMessage(payload.toByteArray()))
                    }
                }
            }
        } catch (e: Exception) {
            _state.value = _state.value.copy(lastError = e.message)
        }
    }

    private fun handleRemoteCommand(text: String) {
        if (networkMonitor.status.value.quality != NetworkQuality.ONLINE) return
        try {
            val obj = SerialProtocol.json.parseToJsonElement(text).jsonObject
            when (obj["type"]?.jsonPrimitive?.content) {
                "drive" -> bridge.sendDrive(
                    DriveCommand(
                        m1 = obj["m1"]?.jsonPrimitive?.intOrNull ?: 0,
                        m2 = obj["m2"]?.jsonPrimitive?.intOrNull ?: 0,
                        m3 = obj["m3"]?.jsonPrimitive?.intOrNull ?: 0,
                        m4 = obj["m4"]?.jsonPrimitive?.intOrNull ?: 0
                    )
                )
                "servo" -> bridge.sendServo(
                    ServoCommand(
                        pan = obj["pan"]?.jsonPrimitive?.floatOrNull ?: 0f,
                        tilt = obj["tilt"]?.jsonPrimitive?.floatOrNull ?: 0f,
                        aux = obj["aux"]?.jsonPrimitive?.floatOrNull ?: 0f
                    )
                )
                "estop" -> bridge.engageEStop("remote_cloud")
            }
        } catch (_: Exception) {
        }
    }

    private fun closeSockets() {
        try {
            webSocket?.close(1000, "paused")
        } catch (_: Exception) {
        }
        webSocket = null
        try {
            mqttClient?.disconnect()
            mqttClient?.close()
        } catch (_: Exception) {
        }
        mqttClient = null
    }

    fun stop() {
        streamJob?.cancel()
        streamJob = null
        closeSockets()
        _state.value = _state.value.copy(enabled = false, connected = false, pausedForLatency = false)
    }
}

