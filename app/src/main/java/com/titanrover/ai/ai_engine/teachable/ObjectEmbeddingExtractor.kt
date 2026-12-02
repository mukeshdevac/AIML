package com.titanrover.ai.ai_engine.teachable

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Fast, 100% offline visual feature extractor for custom object recognition.
 * Crops to the center object region (matching the Train AI center guide),
 * then computes a zero-mean L2-normalized descriptor (4x4 spatial RGB contrast +
 * 16-bin hue/saturation histogram + 8-bin gradient orientation histogram) so
 * unrelated backgrounds/objects have low cosine similarity (~0.0-0.45) instead of
 * false positives.
 */
object ObjectEmbeddingExtractor {

    private const val SIZE = 32
    const val FEATURE_VERSION = 2

    fun extract(bitmap: Bitmap, centerCropFraction: Float = 0.58f): List<Float> {
        val cropped = cropCenterSquare(bitmap, centerCropFraction)
        val scaled = if (cropped.width == SIZE && cropped.height == SIZE) {
            cropped
        } else {
            Bitmap.createScaledBitmap(cropped, SIZE, SIZE, true)
        }
        val pixels = IntArray(SIZE * SIZE)
        scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (scaled !== cropped && scaled !== bitmap) scaled.recycle()
        if (cropped !== bitmap) cropped.recycle()

        // 4x4 grid * 3 channels = 48 dims, + 16 hue bins + 8 edge orientation bins = 72 dims
        val feat = FloatArray(72)
        val gridCounts = IntArray(16)
        val hsv = FloatArray(3)
        val lum = FloatArray(SIZE * SIZE)

        for (y in 0 until SIZE) {
            val gy = (y * 4) / SIZE
            for (x in 0 until SIZE) {
                val gx = (x * 4) / SIZE
                val cell = gy * 4 + gx
                val c = pixels[y * SIZE + x]
                val r = Color.red(c) / 255f
                val g = Color.green(c) / 255f
                val b = Color.blue(c) / 255f

                feat[cell * 3] += r
                feat[cell * 3 + 1] += g
                feat[cell * 3 + 2] += b
                gridCounts[cell]++

                lum[y * SIZE + x] = 0.299f * r + 0.587f * g + 0.114f * b

                Color.RGBToHSV(Color.red(c), Color.green(c), Color.blue(c), hsv)
                if (hsv[1] > 0.12f && hsv[2] > 0.12f) {
                    val hBin = ((hsv[0] / 360f) * 16f).toInt().coerceIn(0, 15)
                    feat[48 + hBin] += hsv[1]
                }
            }
        }

        for (cell in 0 until 16) {
            val cnt = gridCounts[cell].coerceAtLeast(1).toFloat()
            feat[cell * 3] = feat[cell * 3] / cnt
            feat[cell * 3 + 1] = feat[cell * 3 + 1] / cnt
            feat[cell * 3 + 2] = feat[cell * 3 + 2] / cnt
        }

        // Mean-center each RGB channel across the 4x4 grid so global lighting/background
        // brightness doesn't inflate cosine similarity on empty frames
        for (ch in 0 until 3) {
            var chMean = 0f
            for (cell in 0 until 16) chMean += feat[cell * 3 + ch]
            chMean /= 16f
            for (cell in 0 until 16) feat[cell * 3 + ch] -= chMean
        }

        // Mean-center hue histogram (indices 48..63)
        val totalPx = (SIZE * SIZE).toFloat()
        var hueMean = 0f
        for (i in 48 until 64) {
            feat[i] /= totalPx
            hueMean += feat[i]
        }
        hueMean /= 16f
        for (i in 48 until 64) feat[i] -= hueMean

        // 8-bin gradient orientation histogram (indices 64..71)
        for (y in 1 until SIZE - 1) {
            for (x in 1 until SIZE - 1) {
                val gx = lum[y * SIZE + (x + 1)] - lum[y * SIZE + (x - 1)]
                val gy = lum[(y + 1) * SIZE + x] - lum[(y - 1) * SIZE + x]
                val mag = sqrt((gx * gx + gy * gy).toDouble()).toFloat()
                if (mag > 0.03f) {
                    var angle = atan2(gy.toDouble(), gx.toDouble())
                    if (angle < 0) angle += Math.PI * 2.0
                    val bin = ((angle / (Math.PI * 2.0)) * 8.0).toInt().coerceIn(0, 7)
                    feat[64 + bin] += mag
                }
            }
        }
        val edgeScale = totalPx * 0.25f
        var edgeMean = 0f
        for (i in 64 until 72) {
            feat[i] /= edgeScale
            edgeMean += feat[i]
        }
        edgeMean /= 8f
        for (i in 64 until 72) feat[i] -= edgeMean

        // L2 normalize
        var norm = 0f
        for (v in feat) norm += v * v
        val inv = 1f / sqrt(norm.toDouble()).toFloat().coerceAtLeast(1e-6f)
        for (i in feat.indices) feat[i] *= inv
        return feat.toList()
    }

    private fun cropCenterSquare(bitmap: Bitmap, fraction: Float): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val side = (minOf(w, h) * fraction.coerceIn(0.3f, 1f)).toInt().coerceAtLeast(16)
        val left = ((w - side) / 2).coerceIn(0, (w - side).coerceAtLeast(0))
        val top = ((h - side) / 2).coerceIn(0, (h - side).coerceAtLeast(0))
        return Bitmap.createBitmap(bitmap, left, top, side.coerceAtMost(w - left), side.coerceAtMost(h - top))
    }

    fun cosineSimilarity(a: List<Float>, b: List<Float>): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot.coerceIn(-1f, 1f)
    }
}
