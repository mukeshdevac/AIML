package com.titanrover.ai.core.models

import kotlinx.serialization.Serializable

@Serializable
data class ImuReading(
    val accelX: Float = 0f,
    val accelY: Float = 0f,
    val accelZ: Float = 0f,
    val gyroX: Float = 0f,
    val gyroY: Float = 0f,
    val gyroZ: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val azimuthDeg: Float = 0f
)

@Serializable
data class GpsReading(
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val altitudeM: Double = 0.0,
    val speedMps: Float = 0f,
    val accuracyM: Float = -1f,
    val hasFix: Boolean = false
)

@Serializable
data class PhoneBattery(
    val levelPct: Int = 100,
    val tempC: Float = 25f,
    val isCharging: Boolean = false
)

@Serializable
data class PhoneSensorFrame(
    val timestampMs: Long = System.currentTimeMillis(),
    val imu: ImuReading = ImuReading(),
    val gps: GpsReading = GpsReading(),
    val micDb: Float = -60f,
    val battery: PhoneBattery = PhoneBattery()
)

