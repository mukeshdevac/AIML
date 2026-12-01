package com.titanrover.ai.ai_engine.depth

import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import com.titanrover.ai.ai_engine.DepthObjectEstimate
import com.titanrover.ai.ai_engine.NormalizedBox
import com.titanrover.ai.core.models.ImuReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt
import kotlin.math.tan

enum class DepthLensMode(val label: String, val targetZoom: Float?) {
    AUTO_HUMAN("Auto Human Fixation", null),
    ULTRA_WIDE("0.5x Ultra-Wide", 0.5f),
    WIDE("1.0x Wide", 1.0f),
    TELEPHOTO("2.5x Telephoto", 2.5f)
}

enum class ObjectPriority(val label: String, val ttlMs: Long, val emaAlpha: Float) {
    DYNAMIC("DYNAMIC", 3500L, 0.55f),
    STATIC("STATIC", 15000L, 0.20f)
}

data class PhysicalLensInfo(
    val cameraId: String,
    val role: String,
    val focalLengthMm: Float,
    val sensorWidthMm: Float,
    val hfovDeg: Float,
    val minFocusDistanceM: Float?
)

data class MultiLensCapabilities(
    val deviceName: String,
    val isMultiLensSupported: Boolean,
    val logicalBackCameraId: String?,
    val lenses: List<PhysicalLensInfo>,
    val stereoBaselineMm: Float
)

private data class SpatialAnchor(
    val id: Int,
    val label: String,
    val priority: ObjectPriority,
    var worldAzimuthDeg: Float,
    var worldPitchDeg: Float,
    var distanceMeters: Float,
    var normWidth: Float,
    var normHeight: Float,
    var confidence: Float,
    var lastSeenMs: Long,
    var sampleCount: Int = 1,
    var motionState: String = "Steady",
    var verifiedStaticLock: Boolean = false,
    var shirtSignature: FloatArray? = null,
    var appearanceTag: String? = null
)

/**
 * Intelligent Human-Like Multi-Lens + Gyro/Magnetometer AR Depth Engine:
 * - **Complementary Gyro + Magnetometer Fusion**: Smooths heading so indoor magnetic jitter doesn't break AR locks.
 * - **AI Priority Assignment**: `DYNAMIC` targets (`person`, pets, vehicles) get continuous tracking + approach velocity;
 *   `STATIC` objects lock after 2 consistent observations (`verifiedStaticLock`) and run on <1Hz glancing.
 * - **Edge-Crop Guard + Ground-Plane Fusion**: Prevents clipped screen-edge boxes from corrupting locked depth.
 */
class MultiLensDepthEngine(context: Context) {

    val capabilities: MultiLensCapabilities = inspectHardware(context)
    val midasEstimator = MidasDepthEstimator(context)

    private val _lensMode = MutableStateFlow(DepthLensMode.AUTO_HUMAN)
    val lensMode: StateFlow<DepthLensMode> = _lensMode.asStateFlow()

    private val _requestedZoom = MutableStateFlow(1.0f)
    val requestedZoom: StateFlow<Float> = _requestedZoom.asStateFlow()

    private val _requestedFocusPoint = MutableStateFlow<Pair<Float, Float>?>(null)
    val requestedFocusPoint: StateFlow<Pair<Float, Float>?> = _requestedFocusPoint.asStateFlow()

    private val _lockedTargetAnchorId = MutableStateFlow<Int?>(null)
    val lockedTargetAnchorId: StateFlow<Int?> = _lockedTargetAnchorId.asStateFlow()

    private var fixatedAnchorId: Int = -1
    private var lastFixationSwitchMs = 0L
    private var nextAnchorId = 1
    private var lastYoloScanMs = 0L
    private var lastScanModeLabel = "Scanning..."

    // Complementary-filtered IMU heading (Gyro dead-reckoning + Magnetometer anchor)
    private var fusedAzimuthDeg: Float? = null
    private var lastImuUpdateMs = 0L

    private val prevScaleByAnchorId = HashMap<Int, Pair<Float, Float>>()
    private val spatialAnchors = ArrayList<SpatialAnchor>()

    private val baseFocalMm: Float = capabilities.lenses
        .firstOrNull { it.role.contains("Wide") && !it.role.contains("Ultra") }?.focalLengthMm
        ?: capabilities.lenses.firstOrNull()?.focalLengthMm ?: 5.4f

    private val baseSensorWidthMm: Float = capabilities.lenses
        .firstOrNull { it.role.contains("Wide") && !it.role.contains("Ultra") }?.sensorWidthMm
        ?: capabilities.lenses.firstOrNull()?.sensorWidthMm ?: 6.4f

    private val baseHfovDeg: Float = capabilities.lenses
        .firstOrNull { it.role.contains("Wide") && !it.role.contains("Ultra") }?.hfovDeg ?: 66f

    fun setLensMode(mode: DepthLensMode) {
        _lensMode.value = mode
        mode.targetZoom?.let { _requestedZoom.value = it }
    }

    fun selectTargetAnchor(anchorId: Int?) {
        _lockedTargetAnchorId.value = if (_lockedTargetAnchorId.value == anchorId) null else anchorId
        if (_lockedTargetAnchorId.value == null && _lensMode.value == DepthLensMode.AUTO_HUMAN) {
            _requestedZoom.value = 1.0f
        }
    }

    fun getCurrentScanModeLabel(): String = lastScanModeLabel

    private fun updateFusedAzimuth(imu: ImuReading, nowMs: Long): Float {
        val prev = fusedAzimuthDeg
        if (prev == null || lastImuUpdateMs == 0L) {
            fusedAzimuthDeg = wrap360(imu.azimuthDeg)
            lastImuUpdateMs = nowMs
            return fusedAzimuthDeg!!
        }
        val dt = ((nowMs - lastImuUpdateMs) / 1000f).coerceIn(0f, 0.25f)
        lastImuUpdateMs = nowMs
        // Integrate gyro yaw rate (rad/s -> deg/s) and gently pull toward magnetometer
        val gyroYawDegPerSec = Math.toDegrees((-imu.gyroY).toDouble()).toFloat()
        val predicted = wrap360(prev + gyroYawDegPerSec * dt)
        val magErr = angleDiffDeg(imu.azimuthDeg, predicted)
        // Trust gyro 90%, magnetometer 10% (eliminates indoor magnetic spikes!)
        val next = wrap360(predicted + magErr * 0.10f)
        fusedAzimuthDeg = next
        return next
    }

    fun shouldRunYoloNow(imu: ImuReading, nowMs: Long = System.currentTimeMillis()): Boolean {
        val elapsed = nowMs - lastYoloScanMs
        if (lastYoloScanMs == 0L || spatialAnchors.isEmpty()) {
            lastYoloScanMs = nowMs
            lastScanModeLabel = "⚡ Active Discovery"
            return true
        }
        val gyroMag = sqrt(imu.gyroX * imu.gyroX + imu.gyroY * imu.gyroY + imu.gyroZ * imu.gyroZ)
        val accelMag = sqrt(imu.accelX * imu.accelX + imu.accelY * imu.accelY + imu.accelZ * imu.accelZ)
        val linearAccel = abs(accelMag - 9.81f)
        val hasDynamic = spatialAnchors.any { it.priority == ObjectPriority.DYNAMIC }
        val allStaticVerified = spatialAnchors.all { it.priority == ObjectPriority.STATIC && it.verifiedStaticLock }
        val intervalMs = when {
            hasDynamic -> 180L
            gyroMag > 0.55f || linearAccel > 0.65f -> 220L
            allStaticVerified -> 1250L
            else -> 600L
        }
        lastScanModeLabel = when {
            hasDynamic -> "⚡ Focus: Dynamic (${intervalMs}ms)"
            linearAccel > 0.65f -> "🚶 Moving Depth Sync (${intervalMs}ms)"
            gyroMag > 0.55f -> "🔄 Fast Pan Sync (${intervalMs}ms)"
            allStaticVerified -> "🔋 Verified Static Lock (${intervalMs}ms)"
            else -> "🔍 Verifying Scene (${intervalMs}ms)"
        }
        return if (elapsed >= intervalMs) {
            lastYoloScanMs = nowMs
            true
        } else {
            false
        }
    }

    fun reprojectLockedAnchors(
        frameWidthPx: Int,
        frameHeightPx: Int,
        activeZoomRatio: Float,
        imu: ImuReading
    ): List<DepthObjectEstimate> {
        val now = System.currentTimeMillis()
        val az = updateFusedAzimuth(imu, now)
        spatialAnchors.removeAll { now - it.lastSeenMs > it.priority.ttlMs }

        val effectiveZoom = activeZoomRatio.coerceIn(0.5f, 4.0f)
        val effectiveFocalMm = baseFocalMm * effectiveZoom
        val hfovDeg = (baseHfovDeg / effectiveZoom).coerceIn(18f, 115f)
        val vfovDeg = hfovDeg * (frameHeightPx.toFloat() / frameWidthPx.coerceAtLeast(1))
        val lensRole = lensRoleLabel(effectiveZoom, effectiveFocalMm)

        return projectAnchorsToScreen(
            anchors = spatialAnchors,
            fusedAzimuthDeg = az,
            pitchDeg = imu.pitchDeg,
            hfovDeg = hfovDeg,
            vfovDeg = vfovDeg,
            effectiveFocalMm = effectiveFocalMm,
            lensRole = lensRole,
            defaultMethod = "IMU Gyro+Mag Lock"
        )
    }

    fun estimateSceneDepth(
        yoloBoxes: List<NormalizedBox>,
        frameWidthPx: Int,
        frameHeightPx: Int,
        activeZoomRatio: Float,
        imu: ImuReading = ImuReading(),
        midasGrid: FloatArray? = null,
        frameBitmap: Bitmap? = null
    ): List<DepthObjectEstimate> {
        val now = System.currentTimeMillis()
        val az = updateFusedAzimuth(imu, now)
        spatialAnchors.removeAll { now - it.lastSeenMs > it.priority.ttlMs }

        val effectiveZoom = activeZoomRatio.coerceIn(0.5f, 4.0f)
        val effectiveFocalMm = baseFocalMm * effectiveZoom
        val hfovDeg = (baseHfovDeg / effectiveZoom).coerceIn(18f, 115f)
        val vfovDeg = hfovDeg * (frameHeightPx.toFloat() / frameWidthPx.coerceAtLeast(1))
        val lensRole = lensRoleLabel(effectiveZoom, effectiveFocalMm)

        val deduped = deduplicateDetections(yoloBoxes, hfovDeg)
        val prioritized = deduped.sortedWith(
            compareByDescending<NormalizedBox> { classifyPriority(it.label) == ObjectPriority.DYNAMIC }
                .thenByDescending { it.area }
        )

        val matchedAnchorIds = HashSet<Int>()
        val activeMethods = HashMap<Int, String>()

        prioritized.forEach { box ->
            val rawLabel = box.label.substringBefore(" (").trim().lowercase()
            val cleanLabel = box.label.substringBefore(" (").trim()
            val priority = classifyPriority(cleanLabel)
            val lrClipped = box.left < 0.03f || box.right > 0.97f
            val tbClipped = box.top < 0.03f || box.bottom > 0.97f

            val boxWidthPx = ((box.right - box.left) * frameWidthPx).coerceAtLeast(8f)
            val boxHeightPx = ((box.bottom - box.top) * frameHeightPx).coerceAtLeast(8f)
            val normW = (box.right - box.left).coerceAtLeast(0.02f)
            val normH = (box.bottom - box.top).coerceAtLeast(0.02f)

            val priorWidthM = OBJECT_WIDTH_PRIORS_M[rawLabel] ?: 0.35f
            val priorHeightM = OBJECT_HEIGHT_PRIORS_M[rawLabel]

            // 1. Pinhole Focal-Length Depth (prefer unclipped axis when close to camera)
            val widthDepthM = (effectiveFocalMm * priorWidthM * frameWidthPx) / (baseSensorWidthMm * boxWidthPx)
            val sensorH = baseSensorWidthMm * (frameHeightPx.toFloat() / frameWidthPx.coerceAtLeast(1))
            val heightDepthM = priorHeightM?.let { (effectiveFocalMm * it * frameHeightPx) / (sensorH * boxHeightPx) }
            var opticalDepthM = when {
                lrClipped && !tbClipped && heightDepthM != null -> heightDepthM
                tbClipped && !lrClipped -> widthDepthM
                heightDepthM != null -> widthDepthM * 0.55f + heightDepthM * 0.45f
                else -> widthDepthM
            }

            // 2. Ground-Plane Depression Geometry (when camera pitches down toward floor-resting objects)
            val depressionDeg = (box.bottom - 0.5f) * vfovDeg - imu.pitchDeg
            if (depressionDeg in 4f..65f && box.bottom < 0.95f) {
                val camHeightM = 0.85f
                val groundDistM = (camHeightM / tan(Math.toRadians(depressionDeg.toDouble())).toFloat()).coerceIn(0.3f, 8f)
                opticalDepthM = opticalDepthM * 0.78f + groundDistM * 0.22f
            }

            // 3. Neural MiDaS v2.1 Small ONNX Disparity Fusion (from ipslam reference)
            val midasDistM = midasGrid?.let { midasEstimator.sampleBoxMetricDepth(it, box) }
            if (midasDistM != null) {
                opticalDepthM = opticalDepthM * 0.55f + midasDistM * 0.45f
            }

            val objAzimuth = wrap360(az + (box.centerX - 0.5f) * hfovDeg)
            val objPitch = imu.pitchDeg - (box.centerY - 0.5f) * vfovDeg
            val shirtSig = if (rawLabel == "person" && frameBitmap != null) {
                PersonAppearanceMatcher.extractShirtSignature(frameBitmap, box)
            } else null

            // Match against existing spatial anchor (with Shirt Re-ID for people!)
            val candidateAnchors = spatialAnchors.filter { it.id !in matchedAnchorIds && isSameObjectClass(it.label, cleanLabel) }
            val existing = if (rawLabel == "person" && shirtSig != null) {
                candidateAnchors.maxByOrNull { anc ->
                    val shirtSim = anc.shirtSignature?.let { PersonAppearanceMatcher.cosineSimilarity(it, shirtSig.vector) } ?: 0.5f
                    val azDiff = abs(angleDiffDeg(anc.worldAzimuthDeg, objAzimuth))
                    val spatialBonus = (1f - (azDiff / 45f)).coerceIn(0f, 1f)
                    shirtSim * 0.72f + spatialBonus * 0.28f
                }?.takeIf { anc ->
                    val shirtSim = anc.shirtSignature?.let { PersonAppearanceMatcher.cosineSimilarity(it, shirtSig.vector) } ?: 0.7f
                    val azDiff = abs(angleDiffDeg(anc.worldAzimuthDeg, objAzimuth))
                    shirtSim >= 0.80f || (shirtSim >= 0.68f && azDiff < 18f)
                }
            } else {
                candidateAnchors
                    .minByOrNull { abs(angleDiffDeg(it.worldAzimuthDeg, objAzimuth)) + abs(it.worldPitchDeg - objPitch) }
                    ?.takeIf {
                        val azDiff = abs(angleDiffDeg(it.worldAzimuthDeg, objAzimuth))
                        val pitDiff = abs(it.worldPitchDeg - objPitch)
                        val tolAz = if (it.priority == ObjectPriority.STATIC) 24f else 18f
                        azDiff < tolAz && pitDiff < 20f
                    }
            }

            val anchor = if (existing != null) {
                val azDelta = abs(angleDiffDeg(objAzimuth, existing.worldAzimuthDeg))
                if (existing.priority == ObjectPriority.DYNAMIC || azDelta > 1.8f) {
                    val alpha = existing.priority.emaAlpha
                    existing.worldAzimuthDeg = wrap360(existing.worldAzimuthDeg + angleDiffDeg(objAzimuth, existing.worldAzimuthDeg) * alpha)
                    existing.worldPitchDeg = existing.worldPitchDeg * (1f - alpha) + objPitch * alpha
                }

                // Scale-Ratio Relative Depth: if object grows/shrinks as user moves closer or farther
                val prevArea = (existing.normWidth * existing.normHeight).coerceAtLeast(0.001f)
                val newArea = (normW * normH).coerceAtLeast(0.001f)
                val areaRatio = newArea / prevArea
                val scaleRatio = sqrt(areaRatio)
                val scaleChanged = abs(scaleRatio - 1f) > 0.06f

                val prevScale = prevScaleByAnchorId[existing.id]
                var method = if (existing.priority == ObjectPriority.DYNAMIC) "AI Dynamic Track" else "Verified IMU Lock"
                var fusedM = if (lrClipped && tbClipped) {
                    // Both axes clipped (very close!): scale previous distance down inversely with scaleRatio
                    (existing.distanceMeters / scaleRatio.coerceIn(0.85f, 1.45f)).coerceIn(0.18f, 12.0f)
                } else {
                    // Fuse relative scale-change depth with absolute optical pinhole depth
                    val relScaleDepth = (existing.distanceMeters / scaleRatio.coerceIn(0.65f, 1.55f)).coerceIn(0.18f, 12.0f)
                    if (scaleChanged) relScaleDepth * 0.55f + opticalDepthM.coerceIn(0.18f, 12.0f) * 0.45f
                    else opticalDepthM.coerceIn(0.18f, 12.0f)
                }

                if (prevScale != null && abs(prevScale.first - effectiveZoom) > 0.35f) {
                    val expectedW = prevScale.second * (effectiveZoom / prevScale.first.coerceAtLeast(0.5f))
                    val consistency = (expectedW / normW).coerceIn(0.75f, 1.35f)
                    fusedM = (fusedM * (0.7f + 0.3f * consistency)).coerceIn(0.18f, 12.0f)
                    method = "Multi-Lens AR"
                }
                if (existing.id == fixatedAnchorId) {
                    prevScaleByAnchorId[existing.id] = effectiveZoom to normW
                }

                val depthDelta = fusedM - existing.distanceMeters
                val dtSec = ((now - existing.lastSeenMs) / 1000f).coerceAtLeast(0.1f)
                val speedMps = depthDelta / dtSec
                existing.motionState = when {
                    speedMps < -0.18f -> "Moving Closer"
                    speedMps > 0.18f -> "Moving Farther"
                    existing.priority == ObjectPriority.STATIC -> "Locked"
                    else -> "Steady"
                }

                // Boost responsiveness whenever user moves closer/farther
                val dAlpha = if (scaleChanged || abs(depthDelta) > 0.12f) 0.58f else existing.priority.emaAlpha
                existing.distanceMeters = existing.distanceMeters * (1f - dAlpha) + fusedM * dAlpha
                existing.sampleCount++
                existing.verifiedStaticLock = existing.priority == ObjectPriority.STATIC &&
                    !scaleChanged &&
                    existing.sampleCount >= 2 &&
                    abs(depthDelta) < 0.25f

                existing.normWidth = existing.normWidth * 0.5f + normW * 0.5f
                existing.normHeight = existing.normHeight * 0.5f + normH * 0.5f
                existing.confidence = box.confidence
                existing.lastSeenMs = now
                if (shirtSig != null) {
                    val oldSig = existing.shirtSignature
                    if (oldSig != null && oldSig.size == shirtSig.vector.size) {
                        for (i in oldSig.indices) oldSig[i] = oldSig[i] * 0.7f + shirtSig.vector[i] * 0.3f
                    } else {
                        existing.shirtSignature = shirtSig.vector
                    }
                    existing.appearanceTag = shirtSig.descriptor
                }
                activeMethods[existing.id] = if (shirtSig != null) "Shirt Re-ID (${shirtSig.descriptor})" else if (scaleChanged) "Scale+Focal Depth" else method
                existing
            } else {
                val newId = nextAnchorId++
                val clampedM = opticalDepthM.coerceIn(0.20f, 12.0f)
                SpatialAnchor(
                    id = newId,
                    label = cleanLabel,
                    priority = priority,
                    worldAzimuthDeg = objAzimuth,
                    worldPitchDeg = objPitch,
                    distanceMeters = clampedM,
                    normWidth = normW,
                    normHeight = normH,
                    confidence = box.confidence,
                    lastSeenMs = now,
                    motionState = if (priority == ObjectPriority.DYNAMIC) "Tracking" else "Locking...",
                    shirtSignature = shirtSig?.vector,
                    appearanceTag = shirtSig?.descriptor
                ).also {
                    spatialAnchors.add(it)
                    activeMethods[newId] = if (shirtSig != null) "Shirt Re-ID (${shirtSig.descriptor})"
                    else if (priority == ObjectPriority.DYNAMIC) "AI Dynamic Lock" else "New IMU Lock"
                }
            }
            matchedAnchorIds.add(anchor.id)
        }

        updateHumanFixation(matchedAnchorIds, az, imu.pitchDeg, hfovDeg, vfovDeg, now)

        return projectAnchorsToScreen(
            anchors = spatialAnchors,
            fusedAzimuthDeg = az,
            pitchDeg = imu.pitchDeg,
            hfovDeg = hfovDeg,
            vfovDeg = vfovDeg,
            effectiveFocalMm = effectiveFocalMm,
            lensRole = lensRole,
            methodMap = activeMethods
        )
    }

    private fun updateHumanFixation(
        visibleIds: Set<Int>,
        fusedAzimuthDeg: Float,
        pitchDeg: Float,
        hfovDeg: Float,
        vfovDeg: Float,
        now: Long
    ) {
        val candidates = spatialAnchors
            .filter { it.id in visibleIds }
            .sortedWith(
                compareByDescending<SpatialAnchor> { it.priority == ObjectPriority.DYNAMIC }
                    .thenBy { it.verifiedStaticLock } // unverified static objects before already-verified ones
                    .thenBy { it.distanceMeters }
            )
        if (candidates.isEmpty()) {
            _requestedFocusPoint.value = null
            if (_lensMode.value == DepthLensMode.AUTO_HUMAN) {
                _requestedZoom.value = 1.0f
            }
            return
        }

        val manualId = _lockedTargetAnchorId.value
        val lockedCandidate = if (manualId != null) {
            candidates.firstOrNull { it.id == manualId } ?: spatialAnchors.firstOrNull { it.id == manualId }
        } else null

        if (lockedCandidate != null) {
            fixatedAnchorId = lockedCandidate.id
            lastFixationSwitchMs = now
        } else {
            if (manualId != null && spatialAnchors.none { it.id == manualId }) {
                _lockedTargetAnchorId.value = null
            }
            val currentStillVisible = candidates.firstOrNull { it.id == fixatedAnchorId }
            if (currentStillVisible == null || now - lastFixationSwitchMs >= 1300L) {
                val curIdx = candidates.indexOfFirst { it.id == fixatedAnchorId }
                val nextIdx = if (curIdx >= 0) (curIdx + 1) % candidates.size else 0
                fixatedAnchorId = candidates[nextIdx].id
                lastFixationSwitchMs = now
            }
        }

        val fixated = lockedCandidate ?: candidates.firstOrNull { it.id == fixatedAnchorId } ?: candidates.first()
        val cx = (0.5f + angleDiffDeg(fixated.worldAzimuthDeg, fusedAzimuthDeg) / hfovDeg).coerceIn(0.05f, 0.95f)
        val cy = (0.5f + (pitchDeg - fixated.worldPitchDeg) / vfovDeg).coerceIn(0.05f, 0.95f)
        _requestedFocusPoint.value = cx to cy

        // Individual target zoom when locked onto a specific object/person, or subtle auto-zoom otherwise
        if (_lensMode.value == DepthLensMode.AUTO_HUMAN) {
            val area = fixated.normWidth * fixated.normHeight
            val desiredZoom = if (lockedCandidate != null) {
                // Keep individually locked target comfortably framed (~22% area) for peak accuracy
                when {
                    area < 0.03f -> 2.8f
                    area < 0.08f -> 2.0f
                    area < 0.14f -> 1.45f
                    area > 0.55f && capabilities.isMultiLensSupported -> 0.6f
                    else -> 1.0f
                }
            } else {
                when {
                    !fixated.verifiedStaticLock && area < 0.035f && capabilities.isMultiLensSupported -> 2.0f
                    else -> 1.0f
                }
            }
            _requestedZoom.value = desiredZoom
        }
    }

    private fun projectAnchorsToScreen(
        anchors: List<SpatialAnchor>,
        fusedAzimuthDeg: Float,
        pitchDeg: Float,
        hfovDeg: Float,
        vfovDeg: Float,
        effectiveFocalMm: Float,
        lensRole: String,
        defaultMethod: String = "IMU Gyro+Mag Lock",
        methodMap: Map<Int, String> = emptyMap()
    ): List<DepthObjectEstimate> {
        val out = ArrayList<DepthObjectEstimate>(anchors.size)
        for (a in anchors) {
            val dAz = angleDiffDeg(a.worldAzimuthDeg, fusedAzimuthDeg)
            val dPitch = pitchDeg - a.worldPitchDeg
            val projCx = 0.5f + dAz / hfovDeg
            val projCy = 0.5f + dPitch / vfovDeg
            if (projCx in -0.15f..1.15f && projCy in -0.15f..1.15f) {
                val hw = a.normWidth * 0.5f
                val hh = a.normHeight * 0.5f
                val box = NormalizedBox(
                    left = (projCx - hw).coerceIn(0f, 0.95f),
                    top = (projCy - hh).coerceIn(0f, 0.95f),
                    right = (projCx + hw).coerceIn(0.05f, 1f),
                    bottom = (projCy + hh).coerceIn(0.05f, 1f),
                    label = a.label,
                    confidence = a.confidence
                )
                out += DepthObjectEstimate(
                    label = a.label,
                    distanceMeters = a.distanceMeters,
                    focalLengthMm = effectiveFocalMm,
                    lensRole = lensRole,
                    method = methodMap[a.id] ?: defaultMethod,
                    isFixated = a.id == fixatedAnchorId,
                    box = box,
                    anchorId = a.id,
                    worldAzimuthDeg = a.worldAzimuthDeg,
                    worldPitchDeg = a.worldPitchDeg,
                    isImuLocked = true,
                    priority = a.priority.label,
                    motionState = a.motionState,
                    appearanceTag = a.appearanceTag
                )
            }
        }
        return out.sortedWith(
            compareByDescending<DepthObjectEstimate> { it.priority == "DYNAMIC" }
                .thenBy { it.distanceMeters }
        )
    }

    private fun deduplicateDetections(boxes: List<NormalizedBox>, hfovDeg: Float): List<NormalizedBox> {
        val sorted = boxes.sortedByDescending { it.confidence }
        val kept = ArrayList<NormalizedBox>(sorted.size)
        for (b in sorted) {
            val dup = kept.any { k ->
                isSameObjectClass(k.label, b.label) &&
                    (iou(k, b) > 0.35f || abs(k.centerX - b.centerX) * hfovDeg < 11f)
            }
            if (!dup) kept.add(b)
        }
        return kept
    }

    private fun iou(a: NormalizedBox, b: NormalizedBox): Float {
        val il = maxOf(a.left, b.left)
        val it = maxOf(a.top, b.top)
        val ir = minOf(a.right, b.right)
        val ib = minOf(a.bottom, b.bottom)
        val inter = (ir - il).coerceAtLeast(0f) * (ib - it).coerceAtLeast(0f)
        val union = a.area + b.area - inter
        return if (union > 1e-5f) inter / union else 0f
    }

    private fun isSameObjectClass(a: String, b: String): Boolean {
        val la = a.substringBefore(" (").trim().lowercase()
        val lb = b.substringBefore(" (").trim().lowercase()
        if (la == lb) return true
        val tvGroup = setOf("tv", "monitor", "laptop")
        return la in tvGroup && lb in tvGroup && (la == "tv" || lb == "tv")
    }

    private fun classifyPriority(label: String): ObjectPriority {
        val low = label.substringBefore(" (").trim().lowercase()
        return if (low in DYNAMIC_CLASSES) ObjectPriority.DYNAMIC else ObjectPriority.STATIC
    }

    private fun lensRoleLabel(zoom: Float, focalMm: Float): String = when {
        zoom < 0.85f -> "Ultra-Wide (${"%.1f".format(focalMm)}mm)"
        zoom > 1.6f -> "Telephoto (${"%.1f".format(focalMm)}mm)"
        else -> "Wide (${"%.1f".format(focalMm)}mm)"
    }

    private fun wrap360(deg: Float): Float {
        var d = deg % 360f
        if (d < 0f) d += 360f
        return d
    }

    private fun angleDiffDeg(target: Float, current: Float): Float {
        var diff = (target - current + 180f) % 360f - 180f
        if (diff < -180f) diff += 360f
        return diff
    }

    private fun inspectHardware(context: Context): MultiLensCapabilities {
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}"
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return MultiLensCapabilities(deviceName, false, null, emptyList(), 18f)

        val lenses = mutableListOf<PhysicalLensInfo>()
        var logicalBackId: String? = null
        var baselineMm = 18f

        try {
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                val isLogical = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps
                if (logicalBackId == null) logicalBackId = id

                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                val minDistM = if (minFocus != null && minFocus > 0f) 1f / minFocus else null

                if (isLogical && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    logicalBackId = id
                    val physIds = chars.physicalCameraIds
                    if (physIds.isNotEmpty()) {
                        for (pid in physIds) {
                            val pChars = runCatching { cm.getCameraCharacteristics(pid) }.getOrNull() ?: continue
                            val pFocals = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                            val pSize = pChars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                            val pMinFocus = pChars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                            val pMinM = if (pMinFocus != null && pMinFocus > 0f) 1f / pMinFocus else null
                            val pPose = pChars.get(CameraCharacteristics.LENS_POSE_TRANSLATION)
                            if (pPose != null && pPose.size >= 2) {
                                val distMm = sqrt(pPose[0] * pPose[0] + pPose[1] * pPose[1]) * 1000f
                                if (distMm > 2f) baselineMm = distMm
                            }
                            val f = pFocals?.firstOrNull() ?: 5.4f
                            val sw = pSize?.width ?: 6.4f
                            val hfov = Math.toDegrees(2.0 * atan((sw / (2.0 * f)))).toFloat()
                            lenses += PhysicalLensInfo(
                                cameraId = pid,
                                role = classifyLensRole(f),
                                focalLengthMm = f,
                                sensorWidthMm = sw,
                                hfovDeg = hfov,
                                minFocusDistanceM = pMinM
                            )
                        }
                        break
                    }
                }

                val f = focals?.firstOrNull() ?: 5.4f
                val sw = physSize?.width ?: 6.4f
                val hfov = Math.toDegrees(2.0 * atan((sw / (2.0 * f)))).toFloat()
                lenses += PhysicalLensInfo(
                    cameraId = id,
                    role = classifyLensRole(f),
                    focalLengthMm = f,
                    sensorWidthMm = sw,
                    hfovDeg = hfov,
                    minFocusDistanceM = minDistM
                )
            }
        } catch (_: Exception) {
        }

        val distinctLenses = lenses.distinctBy { "${it.role}_${it.focalLengthMm}" }.sortedBy { it.focalLengthMm }
        return MultiLensCapabilities(
            deviceName = deviceName,
            isMultiLensSupported = distinctLenses.size >= 2 || logicalBackId != null,
            logicalBackCameraId = logicalBackId,
            lenses = distinctLenses,
            stereoBaselineMm = baselineMm
        )
    }

    private fun classifyLensRole(focalMm: Float): String = when {
        focalMm < 3.2f -> "Ultra-Wide"
        focalMm > 6.4f -> "Telephoto"
        else -> "Wide"
    }

    companion object {
        private val DYNAMIC_CLASSES = setOf(
            "person", "dog", "cat", "bird", "bicycle", "motorcycle", "car", "bus", "truck", "sports ball"
        )

        private val OBJECT_WIDTH_PRIORS_M = mapOf(
            "person" to 0.48f,
            "chair" to 0.52f,
            "couch" to 1.65f,
            "bed" to 1.50f,
            "dining table" to 1.20f,
            "laptop" to 0.34f,
            "keyboard" to 0.44f,
            "mouse" to 0.065f,
            "tv" to 0.75f,
            "monitor" to 0.55f,
            "bottle" to 0.075f,
            "cup" to 0.085f,
            "cell phone" to 0.075f,
            "book" to 0.21f,
            "backpack" to 0.34f,
            "handbag" to 0.30f,
            "potted plant" to 0.32f,
            "bicycle" to 1.65f,
            "car" to 1.80f,
            "dog" to 0.45f,
            "cat" to 0.28f,
            "door" to 0.90f
        )

        private val OBJECT_HEIGHT_PRIORS_M = mapOf(
            "person" to 1.68f,
            "chair" to 0.85f,
            "bottle" to 0.24f,
            "cup" to 0.11f,
            "laptop" to 0.24f,
            "cell phone" to 0.155f,
            "backpack" to 0.46f
        )
    }
}
