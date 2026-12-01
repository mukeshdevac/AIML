package com.titanrover.ai.ai_engine.depth

import android.graphics.Bitmap
import android.graphics.Color
import com.titanrover.ai.ai_engine.NormalizedBox
import kotlin.math.abs
import kotlin.math.sqrt

data class ShirtSignature(
    val descriptor: String, // e.g. "Blue Striped", "Black Solid"
    val vector: FloatArray  // L2-normalized 44-dim HSV + pattern + 4x4 torso layout
)

/**
 * Ultra-fast (< 1ms) Person Re-ID extractor using torso shirt color, pattern (Solid/Striped/Patterned),
 * and 4x4 spatial color layout so tracked people keep consistent IDs across movement and occlusion.
 */
object PersonAppearanceMatcher {

    fun extractShirtSignature(bitmap: Bitmap, personBox: NormalizedBox): ShirtSignature? {
        val bw = (personBox.right - personBox.left) * bitmap.width
        val bh = (personBox.bottom - personBox.top) * bitmap.height
        if (bw < 16f || bh < 24f) return null

        // Torso / shirt ROI: middle 56% width, 20%..56% height of person box
        val x0 = ((personBox.left + (personBox.right - personBox.left) * 0.22f) * bitmap.width).toInt().coerceIn(0, bitmap.width - 2)
        val x1 = ((personBox.right - (personBox.right - personBox.left) * 0.22f) * bitmap.width).toInt().coerceIn(x0 + 2, bitmap.width)
        val y0 = ((personBox.top + (personBox.bottom - personBox.top) * 0.20f) * bitmap.height).toInt().coerceIn(0, bitmap.height - 2)
        val y1 = ((personBox.top + (personBox.bottom - personBox.top) * 0.56f) * bitmap.height).toInt().coerceIn(y0 + 2, bitmap.height)

        val roiW = x1 - x0
        val roiH = y1 - y0
        val gridN = 8 // sample 8x8 = 64 pixels in torso
        val stepX = (roiW / gridN).coerceAtLeast(1)
        val stepY = (roiH / gridN).coerceAtLeast(1)

        val hueHist = FloatArray(12)
        val neutralHist = FloatArray(3) // black, gray, white
        val gridLuma = Array(gridN) { FloatArray(gridN) }
        val spatial4x4 = FloatArray(16) // 4x4 hue/luma summary
        var count = 0
        var sumSat = 0f
        var sumVal = 0f
        val hsv = FloatArray(3)

        var gy = 0
        var py = y0
        while (py < y1 && gy < gridN) {
            var gx = 0
            var px = x0
            while (px < x1 && gx < gridN) {
                val c = bitmap.getPixel(px, py)
                Color.colorToHSV(c, hsv)
                val h = hsv[0] // 0..360
                val s = hsv[1] // 0..1
                val v = hsv[2] // 0..1
                val luma = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
                gridLuma[gy][gx] = luma

                if (s < 0.18f || v < 0.18f) {
                    when {
                        v < 0.26f -> neutralHist[0] += 1f
                        v > 0.72f && s < 0.20f -> neutralHist[2] += 1f
                        else -> neutralHist[1] += 1f
                    }
                } else {
                    val hBin = ((h / 30f).toInt()).coerceIn(0, 11)
                    hueHist[hBin] += 1f
                }

                val cell = (gy / 2) * 4 + (gx / 2)
                if (cell in spatial4x4.indices) {
                    spatial4x4[cell] += luma
                }
                sumSat += s
                sumVal += v
                count++
                gx++
                px += stepX
            }
            gy++
            py += stepY
        }
        if (count == 0) return null

        // Pattern detection via horizontal vs vertical texture gradients
        var dxSum = 0f
        var dySum = 0f
        var gradCount = 0
        for (y in 0 until gridN - 1) {
            for (x in 0 until gridN - 1) {
                dxSum += abs(gridLuma[y][x + 1] - gridLuma[y][x])
                dySum += abs(gridLuma[y + 1][x] - gridLuma[y][x])
                gradCount++
            }
        }
        val avgDx = dxSum / gradCount.coerceAtLeast(1)
        val avgDy = dySum / gradCount.coerceAtLeast(1)
        val patternName = when {
            avgDx < 0.045f && avgDy < 0.045f -> "Solid"
            abs(avgDx - avgDy) > 0.035f -> "Striped"
            avgDx > 0.085f && avgDy > 0.085f -> "Patterned"
            else -> "Textured"
        }

        val colorName = dominantColorName(hueHist, neutralHist)
        val vec = FloatArray(12 + 3 + 16 + 2)
        for (i in 0 until 12) vec[i] = hueHist[i] / count
        for (i in 0 until 3) vec[12 + i] = neutralHist[i] / count
        for (i in 0 until 16) vec[15 + i] = spatial4x4[i] / 4f
        vec[31] = (avgDx * 4f).coerceIn(0f, 1f)
        vec[32] = (avgDy * 4f).coerceIn(0f, 1f)

        var normSq = 0f
        for (v in vec) normSq += v * v
        val norm = sqrt(normSq).coerceAtLeast(1e-6f)
        for (i in vec.indices) vec[i] /= norm

        return ShirtSignature(descriptor = "$colorName $patternName", vector = vec)
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot.coerceIn(0f, 1f)
    }

    private fun dominantColorName(hueHist: FloatArray, neutralHist: FloatArray): String {
        val maxNeutralIdx = neutralHist.indices.maxByOrNull { neutralHist[it] } ?: 0
        val maxNeutral = neutralHist[maxNeutralIdx]
        val maxHueIdx = hueHist.indices.maxByOrNull { hueHist[it] } ?: 0
        val maxHue = hueHist[maxHueIdx]

        if (maxNeutral > maxHue * 1.15f) {
            return when (maxNeutralIdx) {
                0 -> "Black"
                2 -> "White"
                else -> "Gray"
            }
        }
        val deg = maxHueIdx * 30 + 15
        return when {
            deg < 22 || deg >= 335 -> "Red"
            deg < 48 -> "Orange"
            deg < 75 -> "Yellow"
            deg < 165 -> "Green"
            deg < 200 -> "Cyan"
            deg < 258 -> "Blue"
            deg < 300 -> "Purple"
            else -> "Pink"
        }
    }
}
