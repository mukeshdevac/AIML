package com.titanrover.ai.ai_engine.teachable

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Discriminative OpenCV-style face feature extractor:
 * 1. Histogram-equalized 32x32 grayscale face patch
 * 2. Zero-mean LBPH (4x4 grid, 16 bins = 256 dims)
 * 3. Zero-mean Sobel HOG (4x4 grid, 8 bins = 128 dims)
 * 4. Scale-invariant ML Kit facial landmark geometry ratios (12 dims)
 * Zero-mean centering ensures different faces do NOT share high baseline cosine similarity.
 */
object FaceEmbeddingExtractor {

    @Volatile
    var externalModelManager: ExternalModelManager? = null

    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setMinFaceSize(0.10f)
            .build()
    )

    fun detectAndExtract(bitmap: Bitmap): Result<List<Float>> {
        return try {
            val input = InputImage.fromBitmap(bitmap, 0)
            val faces = Tasks.await(detector.process(input))
            val primary = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                ?: return Result.failure(IllegalStateException("No face detected in image"))

            Result.success(extractFromCrop(bitmap, primary.boundingBox, primary))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun extractFromCrop(bitmap: Bitmap, boundingBox: Rect, face: Face? = null): List<Float> {
        val left = boundingBox.left.coerceIn(0, (bitmap.width - 1).coerceAtLeast(0))
        val top = boundingBox.top.coerceIn(0, (bitmap.height - 1).coerceAtLeast(0))
        val right = boundingBox.right.coerceIn(left + 1, bitmap.width.coerceAtLeast(left + 1))
        val bottom = boundingBox.bottom.coerceIn(top + 1, bitmap.height.coerceAtLeast(top + 1))

        val crop = Bitmap.createBitmap(bitmap, left, top, (right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1))
        externalModelManager?.extractExternalEmbedding(crop)?.let { extEmb ->
            if (crop !== bitmap) crop.recycle()
            return extEmb
        }
        val sz = 32
        val scaled = Bitmap.createScaledBitmap(crop, sz, sz, true)
        val pixels = IntArray(sz * sz)
        scaled.getPixels(pixels, 0, sz, 0, 0, sz, sz)

        // 1. Grayscale + Histogram Equalization
        val rawGray = IntArray(sz * sz)
        val hist = IntArray(256)
        for (i in pixels.indices) {
            val c = pixels[i]
            val lum = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c))
                .toInt().coerceIn(0, 255)
            rawGray[i] = lum
            hist[lum]++
        }
        val cdf = IntArray(256)
        var acc = 0
        for (i in 0 until 256) {
            acc += hist[i]
            cdf[i] = (acc * 255) / (sz * sz)
        }
        val eqGray = IntArray(sz * sz) { i -> cdf[rawGray[i]] }

        // 2. Zero-mean LBPH (4x4 spatial cells, 16-bin quantized LBP = 256 dims)
        val lbph = FloatArray(16 * 16)
        val offsets = arrayOf(
            -1 to -1, 0 to -1, 1 to -1, 1 to 0,
            1 to 1, 0 to 1, -1 to 1, -1 to 0
        )
        for (y in 1 until sz - 1) {
            val cy = (y * 4) / sz
            for (x in 1 until sz - 1) {
                val cx = (x * 4) / sz
                val center = eqGray[y * sz + x]
                var code = 0
                for (bit in 0 until 8) {
                    val (dx, dy) = offsets[bit]
                    if (eqGray[(y + dy) * sz + (x + dx)] >= center) {
                        code = code or (1 shl bit)
                    }
                }
                val bin = (code * 16) / 256
                lbph[(cy * 4 + cx) * 16 + bin] += 1f
            }
        }
        val normLbph = zeroMeanL2(lbph)

        // 3. Zero-mean Sobel HOG (4x4 cells, 8 orientation bins = 128 dims)
        val hog = FloatArray(16 * 8)
        for (y in 1 until sz - 1) {
            val cy = (y * 4) / sz
            for (x in 1 until sz - 1) {
                val cx = (x * 4) / sz
                val gx = (eqGray[y * sz + (x + 1)] - eqGray[y * sz + (x - 1)]).toFloat()
                val gy = (eqGray[(y + 1) * sz + x] - eqGray[(y - 1) * sz + x]).toFloat()
                val mag = hypot(gx, gy)
                val angle = (atan2(gy, gx) + PI).toFloat()
                val bin = ((angle / (2f * PI.toFloat())) * 8f).toInt().coerceIn(0, 7)
                hog[(cy * 4 + cx) * 8 + bin] += mag
            }
        }
        val normHog = zeroMeanL2(hog)

        // 4. Zero-mean normalized pixel intensity patch (16x16 = 256 dims) for facial structure
        val small16 = Bitmap.createScaledBitmap(crop, 16, 16, true)
        val p16 = IntArray(256)
        small16.getPixels(p16, 0, 16, 0, 0, 16, 16)
        val patch = FloatArray(256) { i ->
            val c = p16[i]
            (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
        }
        val normPatch = zeroMeanL2(patch)

        // 5. Facial Landmark Geometry Ratios (12 dims)
        val geom = extractLandmarkGeometry(face, boundingBox)

        val combined = FloatArray(normLbph.size + normHog.size + normPatch.size + geom.size)
        var offset = 0
        normLbph.copyInto(combined, offset); offset += normLbph.size
        normHog.copyInto(combined, offset); offset += normHog.size
        normPatch.copyInto(combined, offset); offset += normPatch.size
        geom.copyInto(combined, offset)

        if (crop !== bitmap) crop.recycle()
        if (scaled !== crop) scaled.recycle()
        if (small16 !== crop) small16.recycle()

        return l2Normalize(combined).toList()
    }

    private fun extractLandmarkGeometry(face: Face?, box: Rect): FloatArray {
        val out = FloatArray(12)
        if (face == null) return out
        val w = box.width().toFloat().coerceAtLeast(1f)
        val h = box.height().toFloat().coerceAtLeast(1f)
        val cx = box.exactCenterX()
        val cy = box.exactCenterY()

        val pts = listOf(
            face.getLandmark(FaceLandmark.LEFT_EYE)?.position,
            face.getLandmark(FaceLandmark.RIGHT_EYE)?.position,
            face.getLandmark(FaceLandmark.NOSE_BASE)?.position,
            face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position,
            face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position,
            face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position
        )
        pts.forEachIndexed { i, p ->
            if (p != null) {
                out[i * 2] = (p.x - cx) / w
                out[i * 2 + 1] = (p.y - cy) / h
            }
        }
        return zeroMeanL2(out)
    }

    private fun zeroMeanL2(vec: FloatArray): FloatArray {
        var sum = 0f
        for (v in vec) sum += v
        val mean = sum / vec.size.coerceAtLeast(1)
        val centered = FloatArray(vec.size) { i -> vec[i] - mean }
        return l2Normalize(centered)
    }

    fun l2Normalize(vec: FloatArray): FloatArray {
        var sq = 0f
        for (v in vec) sq += v * v
        val norm = sqrt(sq).coerceAtLeast(1e-6f)
        return FloatArray(vec.size) { i -> vec[i] / norm }
    }

    fun cosineSimilarity(a: List<Float>, b: List<Float>): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot.coerceIn(-1f, 1f)
    }
}
