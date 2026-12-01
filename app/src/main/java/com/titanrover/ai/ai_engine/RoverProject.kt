package com.titanrover.ai.ai_engine

import androidx.camera.core.ImageProxy
import com.titanrover.ai.core.models.DriveCommand
import com.titanrover.ai.core.models.PhoneSensorFrame
import com.titanrover.ai.core.models.ServoCommand
import com.titanrover.ai.core.models.TitanTelemetry

interface RoverProjectContext {
    fun sendDrive(cmd: DriveCommand)
    fun sendServo(cmd: ServoCommand)
    fun updateOverlay(overlay: VisionOverlayState)
}

/**
 * Pluggable autonomous/AI project contract.
 * Implementations must never block the caller thread with network calls.
 */
interface RoverProject {
    val id: String
    val name: String
    val description: String

    fun start(context: RoverProjectContext)
    /**
     * Process a CameraX frame. Return true if the implementation will close [imageProxy]
     * asynchronously (e.g. after ML Kit completes); return false to let ProjectRunner close it.
     */
    fun onFrame(imageProxy: ImageProxy, phoneSensors: PhoneSensorFrame): Boolean
    fun onTelemetry(telemetry: TitanTelemetry, phoneSensors: PhoneSensorFrame)
    fun stop()
}

