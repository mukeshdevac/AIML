package com.titanrover.ai.core.mobile_sensors

import android.content.Context
import com.titanrover.ai.core.models.PhoneSensorFrame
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
 * Streams fused mobile sensor frames (IMU, compass, GPS, mic dB, phone battery)
 * at 20 Hz on Dispatchers.Default, completely decoupled from UI and serial I/O.
 */
class MobileSensorService(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val imuProvider = ImuCompassProvider(context)
    private val gpsProvider = GpsLocationProvider(context)
    private val audioProvider = AudioLevelProvider(context, scope)
    private val batteryProvider = BatteryStatusProvider(context)

    private val _sensorFrame = MutableStateFlow(PhoneSensorFrame())
    val sensorFrame: StateFlow<PhoneSensorFrame> = _sensorFrame.asStateFlow()

    private var fusionJob: Job? = null

    fun start() {
        imuProvider.start()
        gpsProvider.start()
        audioProvider.start()
        batteryProvider.start()

        if (fusionJob != null) return
        fusionJob = scope.launch {
            while (isActive) {
                _sensorFrame.value = PhoneSensorFrame(
                    timestampMs = System.currentTimeMillis(),
                    imu = imuProvider.reading.value,
                    gps = gpsProvider.reading.value,
                    micDb = audioProvider.dbLevel.value,
                    battery = batteryProvider.battery.value
                )
                delay(50L) // 20 Hz fused frame
            }
        }
    }

    fun refreshPermissions() {
        gpsProvider.start()
        audioProvider.start()
    }

    fun pauseMic() {
        audioProvider.stop()
    }

    fun resumeMic() {
        audioProvider.start()
    }

    fun stop() {
        fusionJob?.cancel()
        fusionJob = null
        imuProvider.stop()
        gpsProvider.stop()
        audioProvider.stop()
        batteryProvider.stop()
    }
}

