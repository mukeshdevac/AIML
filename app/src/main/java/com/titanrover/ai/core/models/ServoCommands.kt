package com.titanrover.ai.core.models

import kotlinx.serialization.Serializable

/**
 * Software angle limits (degrees relative to 90° mechanical center) to protect
 * the phone's USB-C OTG cable from physical strain or pinch.
 */
@Serializable
data class ServoLimits(
    val panMin: Float = -75f,
    val panMax: Float = 75f,
    val tiltMin: Float = -35f,
    val tiltMax: Float = 45f,
    val auxMin: Float = -90f,
    val auxMax: Float = 90f
)

/**
 * Servo command for LoF Titan:
 * - pan: S3 / GPIO 3
 * - aux: S4 / GPIO 4
 * - tilt: S5 / GPIO 5
 */
@Serializable
data class ServoCommand(
    val pan: Float = 0f,
    val tilt: Float = 0f,
    val aux: Float = 0f
) {
    fun clamped(limits: ServoLimits = DEFAULT_LIMITS): ClampedServoResult {
        val cPan = pan.coerceIn(limits.panMin, limits.panMax)
        val cTilt = tilt.coerceIn(limits.tiltMin, limits.tiltMax)
        val cAux = aux.coerceIn(limits.auxMin, limits.auxMax)
        val clipped = (cPan != pan) || (cTilt != tilt) || (cAux != aux)
        return ClampedServoResult(
            command = ServoCommand(pan = cPan, tilt = cTilt, aux = cAux),
            wasClamped = clipped
        )
    }

    companion object {
        val DEFAULT_LIMITS = ServoLimits()
        val CENTER = ServoCommand(0f, 0f, 0f)
    }
}

data class ClampedServoResult(
    val command: ServoCommand,
    val wasClamped: Boolean
)

/**
 * Independent axis enable flags so 1-DOF, 2-DOF, or 3-axis mounts
 * only drive the physically installed servos.
 */
data class ServoAxesConfig(
    val panEnabled: Boolean = true,
    val tiltEnabled: Boolean = true,
    val auxEnabled: Boolean = false
)

