package com.titanrover.ai.core.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MotorTelemetry(
    val m1: Int = 0,
    val m2: Int = 0,
    val m3: Int = 0,
    val m4: Int = 0
)

@Serializable
data class ServoTelemetry(
    val pan: Float = 0f,
    val aux: Float = 0f,
    val tilt: Float = 0f
)

/**
 * Rover onboard sensor telemetry:
 * - s1: GPIO 2 (digital/analog)
 * - s2: GPIO 1 (digital/analog)
 * - s3_cm: Ultrasonic HC-SR04 on GPIO 6 (Trig) / GPIO 19 (Echo)
 */
@Serializable
data class RoverSensors(
    val s1: Int = 0,
    val s2: Int = 0,
    @SerialName("s3_cm")
    val s3Cm: Float = -1f
)

@Serializable
data class TitanTelemetry(
    val seq: Long = 0L,
    @SerialName("ts_ms")
    val tsMs: Long = 0L,
    val motors: MotorTelemetry = MotorTelemetry(),
    val servos: ServoTelemetry = ServoTelemetry(),
    val sensors: RoverSensors = RoverSensors(),
    @SerialName("i2c_devs")
    val i2cDevs: List<Int> = emptyList(),
    @SerialName("uart_rx")
    val uartRx: String = "",
    @SerialName("batt_mv")
    val battMv: Int = 0,
    val estop: Boolean = false,
    @SerialName("wd_ok")
    val wdOk: Boolean = true,
    val receivedAtMs: Long = System.currentTimeMillis()
) {
    val batteryVolts: Float get() = battMv / 1000f
}

@Serializable
data class ReplOutput(
    val seq: Long = 0L,
    val out: String = "",
    val err: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

