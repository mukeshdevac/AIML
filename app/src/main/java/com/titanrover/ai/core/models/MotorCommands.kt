package com.titanrover.ai.core.models

import kotlinx.serialization.Serializable

/**
 * Bi-directional DC motor command for LoF Titan TB6612FNG drivers (m1..m4).
 * Values are strictly clamped to [-100, 100].
 */
@Serializable
data class DriveCommand(
    val m1: Int = 0,
    val m2: Int = 0,
    val m3: Int = 0,
    val m4: Int = 0
) {
    fun clamped(): DriveCommand = DriveCommand(
        m1 = m1.coerceIn(MIN_POWER, MAX_POWER),
        m2 = m2.coerceIn(MIN_POWER, MAX_POWER),
        m3 = m3.coerceIn(MIN_POWER, MAX_POWER),
        m4 = m4.coerceIn(MIN_POWER, MAX_POWER)
    )

    val isStopped: Boolean
        get() = m1 == 0 && m2 == 0 && m3 == 0 && m4 == 0

    companion object {
        const val MIN_POWER = -100
        const val MAX_POWER = 100
        val STOP = DriveCommand(0, 0, 0, 0)

        /** Tank drive: left side (m1, m3), right side (m2, m4). */
        fun tank(left: Int, right: Int): DriveCommand =
            DriveCommand(left, right, left, right).clamped()

        /** Arcade drive: forward/back throttle + steering turn (-100..100). */
        fun arcade(throttle: Int, turn: Int): DriveCommand {
            val left = (throttle + turn).coerceIn(MIN_POWER, MAX_POWER)
            val right = (throttle - turn).coerceIn(MIN_POWER, MAX_POWER)
            return tank(left, right)
        }
    }
}

@Serializable
data class EStopCommand(
    val engaged: Boolean,
    val reason: String = "manual"
)

