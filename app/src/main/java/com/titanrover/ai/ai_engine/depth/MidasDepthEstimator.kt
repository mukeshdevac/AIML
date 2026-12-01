package com.titanrover.ai.ai_engine.depth

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.titanrover.ai.ai_engine.NormalizedBox
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * On-device Neural Depth Estimator using `midas_v21_small_256.onnx` (from ipslam reference).
 * Outputs a dense 256x256 relative disparity grid and extracts robust median object disparity
 * for metric fusion with Multi-Lens + YOLO26 + IMU anchors.
 */
class MidasDepthEstimator(private val context: Context) {

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var inputName: String = "input_image"
    private val inputSize = 256

    @Volatile
    var isReady: Boolean = false
        private set

    fun ensureLoaded(): Boolean {
        if (session != null) return true
        return try {
            val outFile = File(context.filesDir, "midas_v21_small_256.onnx")
            if (!outFile.exists() || outFile.length() == 0L) {
                context.assets.open("models/midas_v21_small_256.onnx").use { inp ->
                    outFile.outputStream().use { out -> inp.copyTo(out) }
                }
            }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                setMemoryPatternOptimization(false)
            }
            val s = env.createSession(outFile.absolutePath, opts)
            inputName = s.inputNames.firstOrNull() ?: "input_image"
            session = s
            isReady = true
            Log.i("MidasDepth", "Loaded midas_v21_small_256.onnx! input=$inputName")
            true
        } catch (e: Exception) {
            Log.e("MidasDepth", "Failed to load MiDaS ONNX", e)
            isReady = false
            false
        }
    }

    /**
     * Runs MiDaS on [bitmap] and returns a FloatArray of size 256*256 containing
     * normalized disparity [0f = far .. 1f = very close].
     */
    fun inferNormalizedDisparityGrid(bitmap: Bitmap): FloatArray? {
        if (!ensureLoaded()) return null
        val ort = session ?: return null

        val scaled = Bitmap.createScaledBitmap(bitmap, inputSize, inputSize, true)
        val pixels = IntArray(inputSize * inputSize)
        scaled.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        if (scaled !== bitmap) scaled.recycle()

        // NCHW ImageNet-normalized float buffer (matches depth_estimation_node.py)
        val planeSize = inputSize * inputSize
        val inputBuf = FloatBuffer.allocate(3 * planeSize)
        val meanR = 0.485f; val meanG = 0.456f; val meanB = 0.406f
        val stdR = 0.229f; val stdG = 0.224f; val stdB = 0.225f

        for (i in 0 until planeSize) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF) / 255f
            val g = ((px shr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            inputBuf.put(i, (r - meanR) / stdR)
            inputBuf.put(planeSize + i, (g - meanG) / stdG)
            inputBuf.put(2 * planeSize + i, (b - meanB) / stdB)
        }
        inputBuf.rewind()

        val tensor = OnnxTensor.createTensor(env, inputBuf, longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong()))
        return try {
            val res = ort.run(mapOf(inputName to tensor))
            val outTensor = res.get(0) as OnnxTensor
            val fb = outTensor.floatBuffer
            val raw = FloatArray(minOf(planeSize, fb.remaining()))
            fb.get(raw)
            res.close()

            var minV = Float.POSITIVE_INFINITY
            var maxV = Float.NEGATIVE_INFINITY
            for (v in raw) {
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val range = max(maxV - minV, 1e-6f)
            FloatArray(raw.size) { i -> ((raw[i] - minV) / range).coerceIn(0f, 1f) }
        } catch (e: Exception) {
            Log.e("MidasDepth", "MiDaS inference error", e)
            null
        } finally {
            tensor.close()
        }
    }

    /**
     * Samples the central 60% of [box] on the 256x256 normalized disparity grid [0..1]
     * and converts it to a metric estimate (0.30m .. 5.50m) using the depth_estimation_node.py
     * inverse-disparity affine curve.
     */
    fun sampleBoxMetricDepth(grid: FloatArray, box: NormalizedBox): Float {
        val cx0 = ((box.left + (box.right - box.left) * 0.2f) * inputSize).toInt().coerceIn(0, inputSize - 1)
        val cx1 = ((box.right - (box.right - box.left) * 0.2f) * inputSize).toInt().coerceIn(cx0 + 1, inputSize)
        val cy0 = ((box.top + (box.bottom - box.top) * 0.2f) * inputSize).toInt().coerceIn(0, inputSize - 1)
        val cy1 = ((box.bottom - (box.bottom - box.top) * 0.2f) * inputSize).toInt().coerceIn(cy0 + 1, inputSize)

        val samples = ArrayList<Float>()
        val stepY = max(1, (cy1 - cy0) / 8)
        val stepX = max(1, (cx1 - cx0) / 8)
        var y = cy0
        while (y < cy1) {
            var x = cx0
            while (x < cx1) {
                val idx = y * inputSize + x
                if (idx in grid.indices) samples.add(grid[idx])
                x += stepX
            }
            y += stepY
        }
        if (samples.isEmpty()) return 2.0f
        samples.sort()
        val medianDisp = samples[samples.size / 2] // 0 = far, 1 = very close
        // Matches depth_estimation_node.py: near=0.3m, far=5.5m with mild gamma for indoor sensitivity
        val minM = 0.28f
        val maxM = 5.50f
        return (maxM - medianDisp * (maxM - minM)).coerceIn(minM, maxM)
    }

    fun close() {
        session?.close()
        session = null
    }
}
