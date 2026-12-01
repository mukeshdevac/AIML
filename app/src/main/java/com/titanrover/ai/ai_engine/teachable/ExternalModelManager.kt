
package com.titanrover.ai.ai_engine.teachable

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.titanrover.ai.ai_engine.NormalizedBox
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfRect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.CascadeClassifier
import org.pytorch.IValue
import org.pytorch.Module
import org.pytorch.torchvision.TensorImageUtils
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.UUID
import java.util.zip.ZipFile

enum class ExternalModelFormat {
    ONNX,
    TFLITE,
    PYTORCH,
    OPENCV_XML,
    TITAN_JSON
}

@Serializable
data class ImportedModelInfo(
    val id: String,
    val name: String,
    val format: ExternalModelFormat,
    val filePath: String,
    val inputWidth: Int = 112,
    val inputHeight: Int = 112,
    val isNchw: Boolean = true
)

/**
 * Imports and executes downloaded .onnx (e.g. OpenCV Zoo SFace / MobileFaceNet),
 * .tflite, and .json face models directly from phone storage.
 */
class ExternalModelManager(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val modelsDir = File(context.filesDir, "imported_models").apply { mkdirs() }
    private val indexFile = File(context.filesDir, "imported_models.json")

    private val _importedModels = MutableStateFlow(loadIndex())
    val importedModels: StateFlow<List<ImportedModelInfo>> = _importedModels.asStateFlow()

    private val _activeModel = MutableStateFlow<ImportedModelInfo?>(null)
    val activeModel: StateFlow<ImportedModelInfo?> = _activeModel.asStateFlow()

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var tfliteInterpreter: Interpreter? = null
    private var pytorchModule: Module? = null
    private var openCvCascade: CascadeClassifier? = null

    suspend fun importFromUri(uri: Uri): Result<ImportedModelInfo> = withContext(Dispatchers.IO) {
        try {
            val fileName = resolveDisplayName(uri) ?: "model_${System.currentTimeMillis()}"
            val lower = fileName.lowercase()
            val format = when {
                lower.endsWith(".onnx") -> ExternalModelFormat.ONNX
                lower.endsWith(".tflite") -> ExternalModelFormat.TFLITE
                lower.endsWith(".pth") || lower.endsWith(".pt") || lower.endsWith(".ptl") -> ExternalModelFormat.PYTORCH
                lower.endsWith(".xml") -> ExternalModelFormat.OPENCV_XML
                lower.endsWith(".json") -> ExternalModelFormat.TITAN_JSON
                else -> return@withContext Result.failure(
                    IllegalArgumentException("Unsupported file '$fileName'. Use .onnx, .tflite, .pth/.pt, .xml, or .json")
                )
            }

            val destFile = File(modelsDir, "${UUID.randomUUID().toString().take(6)}_$fileName")
            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return@withContext Result.failure(IllegalStateException("Unable to read selected file"))

            var inW = 112
            var inH = 112
            var nchw = true

            if (format == ExternalModelFormat.ONNX) {
                val env = OrtEnvironment.getEnvironment()
                val session = env.createSession(destFile.absolutePath, OrtSession.SessionOptions())
                val firstInput = session.inputInfo.values.firstOrNull()?.info as? TensorInfo
                val shape = firstInput?.shape
                if (shape != null && shape.size == 4) {
                    if (shape[1] == 3L) {
                        nchw = true
                        inH = shape[2].toInt().takeIf { it > 0 } ?: 112
                        inW = shape[3].toInt().takeIf { it > 0 } ?: 112
                    } else {
                        nchw = false
                        inH = shape[1].toInt().takeIf { it > 0 } ?: 112
                        inW = shape[2].toInt().takeIf { it > 0 } ?: 112
                    }
                }
                session.close()
            } else if (format == ExternalModelFormat.TFLITE) {
                val interp = Interpreter(destFile)
                val shape = interp.getInputTensor(0).shape()
                if (shape.size == 4) {
                    nchw = shape[1] == 3
                    if (nchw) {
                        inH = shape[2].coerceAtLeast(16)
                        inW = shape[3].coerceAtLeast(16)
                    } else {
                        inH = shape[1].coerceAtLeast(16)
                        inW = shape[2].coerceAtLeast(16)
                    }
                }
                interp.close()
            }

            val info = ImportedModelInfo(
                id = UUID.randomUUID().toString().take(8),
                name = fileName,
                format = format,
                filePath = destFile.absolutePath,
                inputWidth = inW,
                inputHeight = inH,
                isNchw = nchw
            )
            val updated = _importedModels.value + info
            _importedModels.value = updated
            persistIndex(updated)
            Result.success(info)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun activateModel(info: ImportedModelInfo?): Result<String> {
        closeRuntimes()
        if (info == null) {
            _activeModel.value = null
            return Result.success("Switched to Built-in OpenCV LBPH + HOG")
        }
        return try {
            when (info.format) {
                ExternalModelFormat.ONNX -> {
                    val env = OrtEnvironment.getEnvironment()
                    ortEnv = env
                    ortSession = env.createSession(info.filePath, OrtSession.SessionOptions())
                }
                ExternalModelFormat.TFLITE -> {
                    tfliteInterpreter = Interpreter(File(info.filePath))
                }
                ExternalModelFormat.PYTORCH -> {
                    if (!isTorchScriptArchive(info.filePath)) {
                        throw IllegalStateException(
                            "'${info.name}' is a raw PyTorch state_dict, not a TorchScript model. Export with torch.jit.trace(...).save() or torch.onnx.export()."
                        )
                    }
                    try {
                        pytorchModule = Module.load(info.filePath)
                    } catch (e: Exception) {
                        throw IllegalStateException(
                            "PyTorch load failed: ${e.message}",
                            e
                        )
                    }
                }
                ExternalModelFormat.OPENCV_XML -> {
                    if (!OpenCVLoader.initLocal()) {
                        throw IllegalStateException("OpenCV native init failed")
                    }
                    val cascade = CascadeClassifier(info.filePath)
                    if (cascade.empty()) {
                        throw IllegalStateException("Invalid OpenCV cascade XML: ${info.name}")
                    }
                    openCvCascade = cascade
                }
                ExternalModelFormat.TITAN_JSON -> Unit
            }
            _activeModel.value = info
            Result.success("Active model: ${info.name} (${info.inputWidth}x${info.inputHeight})")
        } catch (e: Exception) {
            _activeModel.value = null
            Result.failure(e)
        }
    }

    fun deleteModel(id: String) {
        val target = _importedModels.value.firstOrNull { it.id == id } ?: return
        if (_activeModel.value?.id == id) activateModel(null)
        try {
            File(target.filePath).delete()
        } catch (_: Exception) {
        }
        val updated = _importedModels.value.filterNot { it.id == id }
        _importedModels.value = updated
        persistIndex(updated)
    }

    /**
     * Runs inference with the active .onnx or .tflite model on a cropped face bitmap
     * and returns an L2-normalized embedding vector. Returns null if built-in mode is active.
     */
    fun extractExternalEmbedding(faceCrop: Bitmap): List<Float>? {
        val model = _activeModel.value ?: return null
        val w = model.inputWidth
        val h = model.inputHeight
        val scaled = Bitmap.createScaledBitmap(faceCrop, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== faceCrop) scaled.recycle()

        return try {
            when (model.format) {
                ExternalModelFormat.ONNX -> runOnnx(model, pixels, w, h)
                ExternalModelFormat.TFLITE -> runTflite(pixels, w, h)
                ExternalModelFormat.PYTORCH -> runPytorch(faceCrop, w, h)
                ExternalModelFormat.OPENCV_XML,
                ExternalModelFormat.TITAN_JSON -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun runPytorch(faceCrop: Bitmap, w: Int, h: Int): List<Float>? {
        val mod = pytorchModule ?: return null
        val scaled = Bitmap.createScaledBitmap(faceCrop, w, h, true)
        return try {
            val inputTensor = TensorImageUtils.bitmapToFloat32Tensor(
                scaled,
                TensorImageUtils.TORCHVISION_NORM_MEAN_RGB,
                TensorImageUtils.TORCHVISION_NORM_STD_RGB
            )
            val outTensor = mod.forward(IValue.from(inputTensor)).toTensor()
            FaceEmbeddingExtractor.l2Normalize(outTensor.dataAsFloatArray).toList()
        } finally {
            if (scaled !== faceCrop) scaled.recycle()
        }
    }

    private fun runOnnx(model: ImportedModelInfo, pixels: IntArray, w: Int, h: Int): List<Float>? {
        val env = ortEnv ?: return null
        val session = ortSession ?: return null
        val inputName = session.inputNames.firstOrNull() ?: return null

        val floatData = FloatArray(3 * h * w)
        if (model.isNchw) {
            val planeSize = w * h
            for (i in pixels.indices) {
                val c = pixels[i]
                floatData[i] = (Color.red(c) - 127.5f) / 128f
                floatData[planeSize + i] = (Color.green(c) - 127.5f) / 128f
                floatData[2 * planeSize + i] = (Color.blue(c) - 127.5f) / 128f
            }
        } else {
            for (i in pixels.indices) {
                val c = pixels[i]
                floatData[i * 3] = (Color.red(c) - 127.5f) / 128f
                floatData[i * 3 + 1] = (Color.green(c) - 127.5f) / 128f
                floatData[i * 3 + 2] = (Color.blue(c) - 127.5f) / 128f
            }
        }

        val shape = if (model.isNchw) longArrayOf(1, 3, h.toLong(), w.toLong()) else longArrayOf(1, h.toLong(), w.toLong(), 3)
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatData), shape)
        tensor.use { t ->
            session.run(mapOf(inputName to t)).use { results ->
                val outVal = results[0].value
                val rawVec = flattenOutput(outVal) ?: return null
                return FaceEmbeddingExtractor.l2Normalize(rawVec).toList()
            }
        }
    }

    private fun runTflite(pixels: IntArray, w: Int, h: Int): List<Float>? {
        val interp = tfliteInterpreter ?: return null
        val inBuf = ByteBuffer.allocateDirect(4 * 3 * w * h).order(ByteOrder.nativeOrder())
        for (i in pixels.indices) {
            val c = pixels[i]
            inBuf.putFloat((Color.red(c) - 127.5f) / 128f)
            inBuf.putFloat((Color.green(c) - 127.5f) / 128f)
            inBuf.putFloat((Color.blue(c) - 127.5f) / 128f)
        }
        inBuf.rewind()

        val outShape = interp.getOutputTensor(0).shape()
        val outSize = outShape.fold(1) { acc, d -> acc * d.coerceAtLeast(1) }
        val outBuf = ByteBuffer.allocateDirect(4 * outSize).order(ByteOrder.nativeOrder())
        interp.run(inBuf, outBuf)
        outBuf.rewind()

        val rawVec = FloatArray(outSize) { outBuf.float }
        return FaceEmbeddingExtractor.l2Normalize(rawVec).toList()
    }

    private fun flattenOutput(value: Any?): FloatArray? {
        return when (value) {
            is FloatArray -> value
            is Array<*> -> {
                val first = value.firstOrNull()
                when (first) {
                    is FloatArray -> first
                    is Array<*> -> flattenOutput(first)
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }

    fun detectWithOpenCvCascade(bitmap: Bitmap, roiRect: android.graphics.Rect? = null): List<NormalizedBox>? {
        val model = _activeModel.value ?: return null
        if (model.format != ExternalModelFormat.OPENCV_XML) return null
        val cascade = openCvCascade ?: return null

        val rgba = Mat()
        val gray = Mat()
        val rects = MatOfRect()
        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.equalizeHist(gray, gray)

            val fullW = bitmap.width.toFloat().coerceAtLeast(1f)
            val fullH = bitmap.height.toFloat().coerceAtLeast(1f)

            val rx = roiRect?.left?.coerceIn(0, bitmap.width - 1) ?: 0
            val ry = roiRect?.top?.coerceIn(0, bitmap.height - 1) ?: 0
            val rw = roiRect?.width()?.coerceIn(24, bitmap.width - rx) ?: bitmap.width
            val rh = roiRect?.height()?.coerceIn(24, bitmap.height - ry) ?: bitmap.height

            val searchMat = if (roiRect != null) {
                gray.submat(ry, ry + rh, rx, rx + rw)
            } else gray

            val minNeighbors = if (model.name.contains("eye", ignoreCase = true)) 5 else 4
            cascade.detectMultiScale(searchMat, rects, 1.15, minNeighbors, 0, Size(18.0, 18.0), Size())
            if (searchMat !== gray) searchMat.release()

            val tag = if (model.name.contains("eye", ignoreCase = true)) {
                "Eye"
            } else {
                model.name.substringBeforeLast('.').take(14)
            }
            rects.toArray().mapIndexed { idx, r ->
                val absX = rx + r.x
                val absY = ry + r.y
                NormalizedBox(
                    left = (absX / fullW).coerceIn(0f, 1f),
                    top = (absY / fullH).coerceIn(0f, 1f),
                    right = ((absX + r.width) / fullW).coerceIn(0f, 1f),
                    bottom = ((absY + r.height) / fullH).coerceIn(0f, 1f),
                    label = "$tag #${idx + 1}"
                )
            }
        } catch (_: Exception) {
            null
        } finally {
            rgba.release()
            gray.release()
            rects.release()
        }
    }

    private fun isTorchScriptArchive(filePath: String): Boolean {
        return try {
            ZipFile(filePath).use { zip ->
                val entries = zip.entries()
                var hasCodeOrBytecode = false
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    if (name.contains("/code/") || name.endsWith("bytecode.pkl")) {
                        hasCodeOrBytecode = true
                        break
                    }
                }
                hasCodeOrBytecode
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun closeRuntimes() {
        try { ortSession?.close() } catch (_: Exception) {}
        try { tfliteInterpreter?.close() } catch (_: Exception) {}
        try { pytorchModule?.destroy() } catch (_: Exception) {}
        ortSession = null
        tfliteInterpreter = null
        pytorchModule = null
        openCvCascade = null
    }

    private fun persistIndex(list: List<ImportedModelInfo>) {
        try { indexFile.writeText(json.encodeToString(list)) } catch (_: Exception) {}
    }

    private fun loadIndex(): List<ImportedModelInfo> {
        return try {
            if (indexFile.exists()) json.decodeFromString<List<ImportedModelInfo>>(indexFile.readText())
            else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }
}
