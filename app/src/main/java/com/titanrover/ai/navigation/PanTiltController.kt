package com.titanrover.ai.navigation

import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.ServoLimits
import com.titanrover.ai.core.usb_bridge.UsbBridge

/**
 * Smooths and clamps pan-tilt commands to protect the phone's USB-C OTG cable.
 */
class PanTiltController(
    private val bridge: UsbBridge,
    private val limits: ServoLimits = ServoCommand.DEFAULT_LIMITS
) {
    @Volatile
    var currentPan: Float = 0f
        private set

    @Volatile
    var currentTilt: Float = 0f
        private set

    @Volatile
    var currentAux: Float = 0f
        private set

    fun moveTo(pan: Float = currentPan, tilt: Float = currentTilt, aux: Float = currentAux) {
        val clamped = ServoCommand(pan = pan, tilt = tilt, aux = aux).clamped(limits).command
        currentPan = clamped.pan
        currentTilt = clamped.tilt
        currentAux = clamped.aux
        bridge.sendServo(clamped)
    }

    fun stepBy(dPan: Float = 0f, dTilt: Float = 0f, dAux: Float = 0f) {
        moveTo(
            pan = currentPan + dPan,
            tilt = currentTilt + dTilt,
            aux = currentAux + dAux
        )
    }

    fun center() {
        moveTo(0f, 0f, 0f)
    }
}

