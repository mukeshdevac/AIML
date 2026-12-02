package com.titanrover.ai.ai_engine

/**
 * Normalized [0f..1f] bounding box for camera HUD overlay.
 */
data class NormalizedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val label: String = "",
    val confidence: Float = 1f
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val area: Float get() = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)
}

data class ScanSectorReading(
    val angleDeg: Float,
    val distanceCm: Float,
    val isBlocked: Boolean
)

data class DepthObjectEstimate(
    val label: String,
    val distanceMeters: Float,
    val focalLengthMm: Float,
    val lensRole: String,
    val method: String,
    val isFixated: Boolean,
    val box: NormalizedBox,
    val anchorId: Int = 0,
    val worldAzimuthDeg: Float = 0f,
    val worldPitchDeg: Float = 0f,
    val isImuLocked: Boolean = false,
    val priority: String = "STATIC",
    val motionState: String = "Steady",
    val appearanceTag: String? = null
)

data class VisionOverlayState(
    val projectName: String = "Idle",
    val boxes: List<NormalizedBox> = emptyList(),
    val targetCrosshair: Pair<Float, Float>? = null,
    val scanSectors: List<ScanSectorReading> = emptyList(),
    val activePanDeg: Float = 0f,
    val statusText: String = "Manual Control",
    val hazardAlert: String? = null,
    val gestureLabel: String? = null,
    val faceFeatureLabel: String? = null,
    val recognizedPerson: String? = null,
    val detectedObjects: List<String> = emptyList(),
    val handLandmarks: List<Pair<Float, Float>> = emptyList(),
    val detectedText: String = "",
    val depthObjects: List<DepthObjectEstimate> = emptyList(),
    val fixatedObjectLabel: String? = null,
    val activeZoomRatio: Float = 1.0f,
    val depthScanMode: String = "",
    val detectedColor: String? = null,
    val colorPosition: String? = null,
    val linePosition: String? = null,
    val lineErrorPct: Int = 0,
    val detectedQrText: String = ""
)

