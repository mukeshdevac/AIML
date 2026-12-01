package com.titanrover.ai.ai_engine.gesture

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.titanrover.ai.ai_engine.NormalizedBox
import kotlin.math.hypot

enum class HandGesture(val label: String, val fingerCount: Int) {
    NONE("No Hand", -1),
    FIST("Fist (0)", 0),
    ONE_FINGER("1 Finger", 1),
    TWO_FINGERS("2 Fingers", 2),
    THREE_FINGERS("3 Fingers", 3),
    FOUR_FINGERS("4 Fingers", 4),
    FIVE_FINGERS("5 Fingers", 5)
}

data class GestureDetectionResult(
    val gesture: HandGesture,
    val confidence: Float,
    val handBox: NormalizedBox? = null,
    val landmarks: List<Pair<Float, Float>> = emptyList()
)

/**
 * Google MediaPipe 21-Landmark Hand & Finger Counter:
 * - Uses Delegate.CPU for universal Android compatibility
 * - Works across any lighting, skin tone, background, and hand rotation
 */
object HandGestureDetector {

    @Volatile
    private var landmarker: HandLandmarker? = null
    @Volatile
    var initError: String? = null
        private set

    private val recentGestures = ArrayDeque<HandGesture>(3)

    fun init(context: Context) {
        if (landmarker != null) return
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("models/hand_landmarker.task")
                .setDelegate(Delegate.CPU)
                .build()
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.30f)
                .setMinHandPresenceConfidence(0.30f)
                .build()
            landmarker = HandLandmarker.createFromOptions(context, options)
            initError = null
            Log.i("HandGesture", "MediaPipe HandLandmarker initialized successfully")
        } catch (e: Exception) {
            initError = e.message ?: e.javaClass.simpleName
            Log.e("HandGesture", "MediaPipe HandLandmarker init failed", e)
        }
    }

    fun detect(bitmap: Bitmap, @Suppress("UNUSED_PARAMETER") excludeBoxes: List<NormalizedBox> = emptyList()): GestureDetectionResult {
        val lm = landmarker ?: return GestureDetectionResult(HandGesture.NONE, 0f)
        val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        return try {
            val mpImage = BitmapImageBuilder(argb).build()
            val result: HandLandmarkerResult = lm.detect(mpImage)
            val hand = result.landmarks().firstOrNull()
            if (hand == null || hand.size < 21) {
                return smoothResult(HandGesture.NONE, 0f, null)
            }

            fun d(a: Int, b: Int): Float =
                hypot(hand[a].x() - hand[b].x(), hand[a].y() - hand[b].y())

            var fingers = 0
            // Thumb: tip (4) vs IP (3) relative to pinky MCP (17)
            if (d(4, 17) > d(3, 17) * 1.15f) fingers++
            // Index (8 vs 6), Middle (12 vs 10), Ring (16 vs 14), Pinky (20 vs 18) relative to wrist (0)
            if (d(8, 0) > d(6, 0) * 1.15f) fingers++
            if (d(12, 0) > d(10, 0) * 1.15f) fingers++
            if (d(16, 0) > d(14, 0) * 1.15f) fingers++
            if (d(20, 0) > d(18, 0) * 1.15f) fingers++

            var minX = 1f; var minY = 1f; var maxX = 0f; var maxY = 0f
            for (pt in hand) {
                if (pt.x() < minX) minX = pt.x()
                if (pt.y() < minY) minY = pt.y()
                if (pt.x() > maxX) maxX = pt.x()
                if (pt.y() > maxY) maxY = pt.y()
            }
            val pad = 0.03f
            val box = NormalizedBox(
                left = (minX - pad).coerceIn(0f, 1f),
                top = (minY - pad).coerceIn(0f, 1f),
                right = (maxX + pad).coerceIn(0f, 1f),
                bottom = (maxY + pad).coerceIn(0f, 1f),
                label = ""
            )

            val gesture = when (fingers.coerceIn(0, 5)) {
                0 -> HandGesture.FIST
                1 -> HandGesture.ONE_FINGER
                2 -> HandGesture.TWO_FINGERS
                3 -> HandGesture.THREE_FINGERS
                4 -> HandGesture.FOUR_FINGERS
                else -> HandGesture.FIVE_FINGERS
            }
            val score = result.handedness().firstOrNull()?.firstOrNull()?.score() ?: 0.92f
            val pts = hand.map { it.x() to it.y() }
            smoothResult(gesture, score, box, pts)
        } catch (e: Exception) {
            Log.e("HandGesture", "MediaPipe detect error", e)
            GestureDetectionResult(HandGesture.NONE, 0f)
        } finally {
            if (argb !== bitmap) argb.recycle()
        }
    }

    private fun smoothResult(
        raw: HandGesture,
        conf: Float,
        box: NormalizedBox?,
        pts: List<Pair<Float, Float>> = emptyList()
    ): GestureDetectionResult {
        if (recentGestures.size >= 2) recentGestures.removeFirst()
        recentGestures.addLast(raw)
        val stable = recentGestures.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: raw
        val labeledBox = if (stable != HandGesture.NONE) box?.copy(label = "Hand: ${stable.label}") else null
        return GestureDetectionResult(stable, conf, labeledBox, if (stable != HandGesture.NONE) pts else emptyList())
    }

    fun close() {
        try {
            landmarker?.close()
        } catch (_: Exception) {
        }
        landmarker = null
    }
}
