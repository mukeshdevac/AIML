package com.titanrover.ai.ai_engine.yolo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.titanrover.ai.ai_engine.NormalizedBox
import java.io.File
import java.nio.FloatBuffer

/**
 * Ultralytics YOLO26n (320x320, NMS-free [1, 300, 6] ONNX) 80-class COCO detector.
 * Runs 100% offline via ONNX Runtime Android with letterbox aspect preservation.
 */
class Yolo26Detector(context: Context) {

    private val inputSize = 320
    private val confThreshold = 0.38f

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession by lazy {
        val modelFile = File(context.cacheDir, "yolo26n.onnx")
        if (!modelFile.exists()) {
            context.assets.open("models/yolo26n.onnx").use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
        }
        env.createSession(modelFile.absolutePath, opts)
    }

    private val inputName: String by lazy { session.inputNames.first() }
    private val floatBuffer = FloatArray(3 * inputSize * inputSize)
    private val pixels = IntArray(inputSize * inputSize)

    fun detect(bitmap: Bitmap): List<NormalizedBox> {
        val srcW = bitmap.width.toFloat().coerceAtLeast(1f)
        val srcH = bitmap.height.toFloat().coerceAtLeast(1f)
        val scale = minOf(inputSize / srcW, inputSize / srcH)
        val newW = (srcW * scale).toInt().coerceAtLeast(1)
        val newH = (srcH * scale).toInt().coerceAtLeast(1)
        val padX = (inputSize - newW) / 2f
        val padY = (inputSize - newH) / 2f

        val letterboxed = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(letterboxed)
        canvas.drawColor(Color.rgb(114, 114, 114))
        val resized = Bitmap.createScaledBitmap(bitmap, newW, newH, true)
        canvas.drawBitmap(resized, padX, padY, null)
        if (resized !== bitmap) resized.recycle()

        letterboxed.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        letterboxed.recycle()

        val plane = inputSize * inputSize
        for (i in pixels.indices) {
            val c = pixels[i]
            floatBuffer[i] = Color.red(c) / 255f
            floatBuffer[plane + i] = Color.green(c) / 255f
            floatBuffer[2 * plane + i] = Color.blue(c) / 255f
        }

        val shape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatBuffer), shape)
        val boxes = mutableListOf<NormalizedBox>()

        try {
            tensor.use { t ->
                session.run(mapOf(inputName to t)).use { results ->
                    @Suppress("UNCHECKED_CAST")
                    val output = results[0].value as? Array<Array<FloatArray>> ?: return emptyList()
                    val dets = output.firstOrNull() ?: return emptyList()

                    for (det in dets) {
                        if (det.size < 6) continue
                        val conf = det[4]
                        if (conf < confThreshold) continue

                        val clsId = det[5].toInt().coerceIn(0, COCO_LABELS.lastIndex)
                        val x1 = ((det[0] - padX) / scale) / srcW
                        val y1 = ((det[1] - padY) / scale) / srcH
                        val x2 = ((det[2] - padX) / scale) / srcW
                        val y2 = ((det[3] - padY) / scale) / srcH

                        val left = x1.coerceIn(0f, 1f)
                        val top = y1.coerceIn(0f, 1f)
                        val right = x2.coerceIn(left, 1f)
                        val bottom = y2.coerceIn(top, 1f)
                        if (right - left < 0.02f || bottom - top < 0.02f) continue

                        boxes.add(
                            NormalizedBox(
                                left = left,
                                top = top,
                                right = right,
                                bottom = bottom,
                                label = "${COCO_LABELS[clsId]} (${(conf * 100).toInt()}%)",
                                confidence = conf
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        return boxes
    }

    fun close() {
        try {
            session.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        val COCO_LABELS = listOf(
            "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat",
            "traffic light", "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat",
            "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe", "backpack",
            "umbrella", "handbag", "tie", "suitcase", "frisbee", "skis", "snowboard", "sports ball",
            "kite", "baseball bat", "baseball glove", "skateboard", "surfboard", "tennis racket",
            "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
            "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake",
            "chair", "couch", "potted plant", "bed", "dining table", "toilet", "tv", "laptop",
            "mouse", "remote", "keyboard", "cell phone", "microwave", "oven", "toaster", "sink",
            "refrigerator", "book", "clock", "vase", "scissors", "teddy bear", "hair drier",
            "toothbrush"
        )
    }
}
