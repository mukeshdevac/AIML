package com.titanrover.ai.navigation

import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.TitanTelemetry

/**
 * Offline-first local safety reflex layer.
 * Runs independently of internet connectivity and overrides unsafe forward drive
 * when ultrasonic s3 or digital/bumper sensors s1/s2 detect an immediate hazard.
 */
class LocalSafetyGuard(
    var hardStopDistanceCm: Float = 20f
) {
    data class GuardResult(
        val safeCommand: DriveCommand,
        val hazardReason: String?
    )

    fun filterDrive(requested: DriveCommand, telemetry: TitanTelemetry): GuardResult {
        if (telemetry.estop) {
            return GuardResult(DriveCommand.STOP, "E-STOP engaged")
        }

        val isMovingForward = (requested.m1 + requested.m2 + requested.m3 + requested.m4) > 0
        if (!isMovingForward) {
            return GuardResult(requested, null)
        }

        val s3 = telemetry.sensors.s3Cm
        if (s3 in 0.1f..hardStopDistanceCm) {
            return GuardResult(
                DriveCommand.STOP,
                "Reflex STOP: s3=${"%.1f".format(s3)}cm < ${hardStopDistanceCm.toInt()}cm"
            )
        }

        if (telemetry.sensors.s1 != 0 || telemetry.sensors.s2 != 0) {
            return GuardResult(
                DriveCommand.STOP,
                "Reflex STOP: bumper s1=${telemetry.sensors.s1} s2=${telemetry.sensors.s2}"
            )
        }

        return GuardResult(requested, null)
    }
}

