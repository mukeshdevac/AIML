package com.titanrover.ai.core.usb_bridge

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 200ms motor watchdog/heartbeat timer.
 * Emits heartbeat ticks and trips safety stop if telemetry RX times out.
 */
class WatchdogTimer(
    private val scope: CoroutineScope,
    private val heartbeatIntervalMs: Long = HEARTBEAT_INTERVAL_MS,
    private val rxTimeoutMs: Long = RX_TIMEOUT_MS,
    private val onSendHeartbeat: suspend () -> Unit,
    private val onWatchdogTrip: suspend (reason: String) -> Unit,
    private val onWatchdogRecover: (suspend () -> Unit)? = null
) {
    private val _status = MutableStateFlow(WatchdogStatus())
    val status: StateFlow<WatchdogStatus> = _status.asStateFlow()

    @Volatile
    private var lastRxMs: Long = 0L

    @Volatile
    private var tripped: Boolean = false

    private var timerJob: Job? = null

    fun start() {
        stop()
        lastRxMs = System.currentTimeMillis()
        tripped = false
        _status.value = WatchdogStatus(
            healthy = true,
            lastHeartbeatSentMs = lastRxMs,
            lastTelemetryRxMs = lastRxMs,
            tripReason = null
        )

        timerJob = scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                try {
                    onSendHeartbeat()
                } catch (_: Exception) {
                    trip("heartbeat_tx_failed")
                }

                val elapsedSinceRx = now - lastRxMs
                if (elapsedSinceRx > rxTimeoutMs && !tripped) {
                    trip("telemetry_timeout_${elapsedSinceRx}ms")
                } else if (!tripped) {
                    _status.value = _status.value.copy(
                        healthy = true,
                        lastHeartbeatSentMs = now,
                        lastTelemetryRxMs = lastRxMs,
                        tripReason = null
                    )
                }
                delay(heartbeatIntervalMs)
            }
        }
    }

    fun onTelemetryReceived() {
        val now = System.currentTimeMillis()
        lastRxMs = now
        val wasTripped = tripped
        if (wasTripped) {
            tripped = false
            scope.launch { onWatchdogRecover?.invoke() }
        }
        _status.value = _status.value.copy(
            healthy = true,
            lastTelemetryRxMs = now,
            tripReason = null
        )
    }

    suspend fun trip(reason: String) {
        if (!tripped) {
            tripped = true
            _status.value = _status.value.copy(
                healthy = false,
                tripReason = reason
            )
            onWatchdogTrip(reason)
        }
    }

    fun stop() {
        timerJob?.cancel()
        timerJob = null
        _status.value = WatchdogStatus(healthy = false)
    }

    companion object {
        const val HEARTBEAT_INTERVAL_MS = 200L
        const val RX_TIMEOUT_MS = 2500L
    }
}

