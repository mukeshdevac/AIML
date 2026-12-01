package com.titanrover.ai.cloud_sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import java.net.InetSocketAddress
import java.net.Socket

enum class NetworkQuality {
    ONLINE,
    HIGH_LATENCY,
    OFFLINE
}

data class NetworkStatus(
    val quality: NetworkQuality = NetworkQuality.OFFLINE,
    val rttMs: Long = -1L,
    val transport: String = "none"
)

/**
 * Monitors connectivity + TCP RTT latency on Dispatchers.IO.
 * Classifies network as ONLINE (< 450ms), HIGH_LATENCY (>= 450ms), or OFFLINE.
 */
class NetworkStateMonitor(context: Context) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(NetworkStatus())
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    @Volatile
    private var hasNetwork = false
    private var probeJob: Job? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            hasNetwork = true
            updateTransport()
        }

        override fun onLost(network: Network) {
            hasNetwork = hasActiveValidatedNetwork()
            if (!hasNetwork) {
                _status.value = NetworkStatus(NetworkQuality.OFFLINE, -1L, "none")
            }
        }
    }

    fun start() {
        hasNetwork = hasActiveValidatedNetwork()
        updateTransport()
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (_: Exception) {
        }

        if (probeJob != null) return
        probeJob = scope.launch {
            while (isActive) {
                if (!hasActiveValidatedNetwork()) {
                    _status.value = NetworkStatus(NetworkQuality.OFFLINE, -1L, "none")
                } else {
                    val rtt = measureTcpRttMs("1.1.1.1", 443, 1200)
                    val quality = when {
                        rtt < 0 -> NetworkQuality.OFFLINE
                        rtt >= HIGH_LATENCY_MS -> NetworkQuality.HIGH_LATENCY
                        else -> NetworkQuality.ONLINE
                    }
                    _status.value = _status.value.copy(
                        quality = quality,
                        rttMs = rtt
                    )
                }
                delay(3000L)
            }
        }
    }

    fun stop() {
        probeJob?.cancel()
        probeJob = null
        try {
            cm.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
        }
    }

    private fun hasActiveValidatedNetwork(): Boolean {
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun updateTransport() {
        val net = cm.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val transport = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Other"
        }
        _status.value = _status.value.copy(transport = transport)
    }

    private fun measureTcpRttMs(host: String, port: Int, timeoutMs: Int): Long {
        val start = System.currentTimeMillis()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            System.currentTimeMillis() - start
        } catch (_: Exception) {
            -1L
        }
    }

    companion object {
        const val HIGH_LATENCY_MS = 450L
    }
}

