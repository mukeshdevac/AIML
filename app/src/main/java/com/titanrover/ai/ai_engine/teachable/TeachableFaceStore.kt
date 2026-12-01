package com.titanrover.ai.ai_engine.teachable

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import kotlin.math.exp
import kotlin.math.ln

@Serializable
data class FaceClassRecord(
    val id: String,
    val name: String,
    val embeddings: List<List<Float>> = emptyList(),
    val centroid: List<Float> = emptyList(),
    val weights: List<Float> = emptyList(),
    val bias: Float = 0f,
    val adaptiveThreshold: Float = 0.72f
)

@Serializable
data class TeachableModelSnapshot(
    val isTrained: Boolean = false,
    val trainedAtMs: Long = 0L,
    val epochs: Int = 60,
    val finalLoss: Float = 0f,
    val finalAccuracyPct: Float = 0f,
    val classes: List<FaceClassRecord> = emptyList()
)

@Serializable
data class SavedFaceModel(
    val id: String,
    val name: String,
    val savedAtMs: Long,
    val snapshot: TeachableModelSnapshot
)

data class TrainingProgress(
    val isTraining: Boolean = false,
    val currentEpoch: Int = 0,
    val totalEpochs: Int = 60,
    val loss: Float = 0f,
    val accuracyPct: Float = 0f
)

data class FaceMatchResult(
    val label: String,
    val confidence: Float,
    val isKnown: Boolean
)

/**
 * Neural Softmax + OpenCV LBPH/HOG/Landmark hybrid face trainer with open-set Unknown rejection
 * and a persistent library of named saved models.
 */
class TeachableFaceStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val storeFile = File(context.filesDir, "teachable_faces.json")
    private val libraryFile = File(context.filesDir, "saved_face_models.json")

    private val _snapshot = MutableStateFlow(loadFromDisk())
    val snapshot: StateFlow<TeachableModelSnapshot> = _snapshot.asStateFlow()

    private val _savedModels = MutableStateFlow(loadSavedModels())
    val savedModels: StateFlow<List<SavedFaceModel>> = _savedModels.asStateFlow()

    private val _trainingProgress = MutableStateFlow(TrainingProgress())
    val trainingProgress: StateFlow<TrainingProgress> = _trainingProgress.asStateFlow()

    val isTrained: Boolean
        get() = _snapshot.value.isTrained && _snapshot.value.classes.any { it.centroid.isNotEmpty() }

    fun addClass(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val cur = _snapshot.value
        val next = cur.copy(
            isTrained = false,
            classes = cur.classes + FaceClassRecord(
                id = UUID.randomUUID().toString().take(8),
                name = clean
            )
        )
        updateAndSave(next)
    }

    fun removeClass(classId: String) {
        val cur = _snapshot.value
        val nextClasses = cur.classes.filterNot { it.id == classId }
        val next = cur.copy(
            isTrained = cur.isTrained && nextClasses.any { it.centroid.isNotEmpty() },
            classes = nextClasses
        )
        updateAndSave(next)
    }

    suspend fun addSampleFromBytes(classId: String, jpegBytes: ByteArray): Result<String> =
        withContext(Dispatchers.Default) {
            val fullBmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
                ?: return@withContext Result.failure(IllegalArgumentException("Invalid image bytes"))
            val centerSquareBmp = cropCenterSquare(fullBmp, 0.62f)
            if (centerSquareBmp !== fullBmp) fullBmp.recycle()
            try {
                addSampleFromBitmap(classId, centerSquareBmp)
            } finally {
                centerSquareBmp.recycle()
            }
        }

    private fun cropCenterSquare(bitmap: Bitmap, fraction: Float): Bitmap {
        val side = (minOf(bitmap.width, bitmap.height) * fraction).toInt().coerceAtLeast(32)
        val left = ((bitmap.width - side) / 2).coerceIn(0, (bitmap.width - 1).coerceAtLeast(0))
        val top = ((bitmap.height - side) / 2).coerceIn(0, (bitmap.height - 1).coerceAtLeast(0))
        val w = side.coerceAtMost(bitmap.width - left)
        val h = side.coerceAtMost(bitmap.height - top)
        return Bitmap.createBitmap(bitmap, left, top, w, h)
    }

    suspend fun addSamplesFromUris(classId: String, uris: List<Uri>): Pair<Int, Int> =
        withContext(Dispatchers.IO) {
            var added = 0
            var failed = 0
            for (uri in uris) {
                try {
                    val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                    if (bmp != null) {
                        val res = addSampleFromBitmap(classId, bmp)
                        bmp.recycle()
                        if (res.isSuccess) added++ else failed++
                    } else {
                        failed++
                    }
                } catch (_: Exception) {
                    failed++
                }
            }
            added to failed
        }

    private fun addSampleFromBitmap(classId: String, bitmap: Bitmap): Result<String> {
        val embResult = FaceEmbeddingExtractor.detectAndExtract(bitmap)
        if (embResult.isFailure) return Result.failure(embResult.exceptionOrNull()!!)

        val emb = embResult.getOrThrow()
        val cur = _snapshot.value
        val updatedClasses = cur.classes.map { cls ->
            if (cls.id == classId) {
                cls.copy(embeddings = cls.embeddings + listOf(emb))
            } else cls
        }
        updateAndSave(cur.copy(isTrained = false, classes = updatedClasses))
        return Result.success("Sample added")
    }

    suspend fun trainModel(epochs: Int = 60, learningRate: Float = 0.35f): Result<String> =
        withContext(Dispatchers.Default) {
            val cur = _snapshot.value
            val nonEmpty = cur.classes.filter { it.embeddings.isNotEmpty() }
            if (nonEmpty.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Add at least 1 face sample before training"))
            }

            val numClasses = nonEmpty.size
            val dim = nonEmpty.first().embeddings.first().size
            val weights = Array(numClasses) { FloatArray(dim) }
            val biases = FloatArray(numClasses)
            val centroids = Array(numClasses) { cIdx ->
                val sum = FloatArray(dim)
                for (vec in nonEmpty[cIdx].embeddings) {
                    for (d in 0 until minOf(dim, vec.size)) sum[d] += vec[d]
                }
                FaceEmbeddingExtractor.l2Normalize(sum)
            }

            val samples = mutableListOf<Pair<Int, List<Float>>>()
            nonEmpty.forEachIndexed { cIdx, cls ->
                cls.embeddings.forEach { vec -> samples.add(cIdx to vec) }
            }

            val l2Decay = 0.0005f
            var lastLoss = 0f
            var lastAcc = 100f

            for (ep in 1..epochs) {
                samples.shuffle()
                var epochLoss = 0f
                var correct = 0

                for ((targetIdx, x) in samples) {
                    val logits = FloatArray(numClasses)
                    var maxLogit = Float.NEGATIVE_INFINITY
                    for (c in 0 until numClasses) {
                        var dot = biases[c]
                        val w = weights[c]
                        for (d in 0 until minOf(dim, x.size)) dot += w[d] * x[d]
                        logits[c] = dot
                        if (dot > maxLogit) maxLogit = dot
                    }

                    val probs = FloatArray(numClasses)
                    var sumExp = 0f
                    for (c in 0 until numClasses) {
                        val e = exp((logits[c] - maxLogit).toDouble()).toFloat()
                        probs[c] = e
                        sumExp += e
                    }
                    var predIdx = 0
                    for (c in 0 until numClasses) {
                        probs[c] /= sumExp.coerceAtLeast(1e-6f)
                        if (probs[c] > probs[predIdx]) predIdx = c
                    }
                    if (predIdx == targetIdx) correct++
                    epochLoss += -ln(probs[targetIdx].coerceAtLeast(1e-6f))

                    val lr = learningRate * (1f - 0.5f * (ep.toFloat() / epochs))
                    for (c in 0 until numClasses) {
                        val grad = probs[c] - (if (c == targetIdx) 1f else 0f)
                        val w = weights[c]
                        for (d in 0 until minOf(dim, x.size)) {
                            w[d] -= lr * (grad * x[d] + l2Decay * w[d])
                        }
                        biases[c] -= lr * grad
                    }
                }

                lastLoss = epochLoss / samples.size.coerceAtLeast(1)
                lastAcc = (correct * 100f) / samples.size.coerceAtLeast(1)

                _trainingProgress.value = TrainingProgress(
                    isTraining = ep < epochs,
                    currentEpoch = ep,
                    totalEpochs = epochs,
                    loss = lastLoss,
                    accuracyPct = lastAcc
                )
                delay(16L)
            }

            // Compute per-class adaptive threshold from intra-class cosine similarity
            val trainedMap = nonEmpty.mapIndexed { idx, cls ->
                val centList = centroids[idx].toList()
                val intraSims = cls.embeddings.map { FaceEmbeddingExtractor.cosineSimilarity(it, centList) }
                val minIntra = intraSims.minOrNull() ?: 0.80f
                val adaptiveThresh = (minIntra - 0.12f).coerceIn(0.68f, 0.84f)
                cls.id to cls.copy(
                    centroid = centList,
                    weights = weights[idx].toList(),
                    bias = biases[idx],
                    adaptiveThreshold = adaptiveThresh
                )
            }.toMap()

            val updatedAll = cur.classes.map { cls -> trainedMap[cls.id] ?: cls }
            val next = TeachableModelSnapshot(
                isTrained = true,
                trainedAtMs = System.currentTimeMillis(),
                epochs = epochs,
                finalLoss = lastLoss,
                finalAccuracyPct = lastAcc,
                classes = updatedAll
            )
            updateAndSave(next)
            Result.success("Trained $epochs epochs | Acc: ${lastAcc.toInt()}% | Loss: ${"%.3f".format(lastLoss)}")
        }

    /**
     * Open-set classification: requires BOTH high cosine similarity to the class manifold
     * AND neural softmax confidence (when multi-class), rejecting different people as Unknown.
     */
    fun classifyEmbedding(embedding: List<Float>): FaceMatchResult {
        val classes = _snapshot.value.classes.filter { it.centroid.isNotEmpty() }
        if (classes.isEmpty()) {
            return FaceMatchResult("Face", 0f, isKnown = false)
        }

        val hasWeights = classes.all { it.weights.size == embedding.size }
        val softmaxProbs = if (hasWeights && classes.size > 1) {
            val logits = FloatArray(classes.size)
            var maxLogit = Float.NEGATIVE_INFINITY
            classes.forEachIndexed { idx, cls ->
                var dot = cls.bias
                for (d in embedding.indices) dot += cls.weights[d] * embedding[d]
                logits[idx] = dot
                if (dot > maxLogit) maxLogit = dot
            }
            var sumExp = 0f
            val exps = FloatArray(classes.size) { i ->
                val e = exp((logits[i] - maxLogit).toDouble()).toFloat()
                sumExp += e
                e
            }
            FloatArray(classes.size) { i -> exps[i] / sumExp.coerceAtLeast(1e-6f) }
        } else null

        var bestIdx = 0
        var bestSim = -1f
        classes.forEachIndexed { idx, cls ->
            val centroidSim = FaceEmbeddingExtractor.cosineSimilarity(embedding, cls.centroid)
            val topSampleSim = cls.embeddings
                .filter { it.size == embedding.size }
                .maxOfOrNull { FaceEmbeddingExtractor.cosineSimilarity(embedding, it) } ?: centroidSim
            val sim = 0.5f * centroidSim + 0.5f * topSampleSim
            if (sim > bestSim) {
                bestSim = sim
                bestIdx = idx
            }
        }

        val bestClass = classes[bestIdx]
        val prob = softmaxProbs?.get(bestIdx) ?: 1f
        val secondProb = softmaxProbs?.filterIndexed { i, _ -> i != bestIdx }?.maxOrNull() ?: 0f
        val marginOk = softmaxProbs == null || (prob >= 0.60f && (prob - secondProb) >= 0.18f)
        val threshold = bestClass.adaptiveThreshold.coerceAtLeast(0.68f)

        val conf = bestSim.coerceIn(0f, 1f)
        return if (bestSim >= threshold && marginOk) {
            FaceMatchResult(bestClass.name, conf, isKnown = true)
        } else {
            FaceMatchResult("Unknown", conf, isKnown = false)
        }
    }

    fun saveTrainedModelAs(modelName: String): Result<SavedFaceModel> {
        val cur = _snapshot.value
        if (!isTrained) {
            return Result.failure(IllegalStateException("Train the model before saving"))
        }
        val clean = modelName.trim().ifEmpty { "Face Model ${_savedModels.value.size + 1}" }
        val saved = SavedFaceModel(
            id = UUID.randomUUID().toString().take(8),
            name = clean,
            savedAtMs = System.currentTimeMillis(),
            snapshot = cur
        )
        val updated = _savedModels.value + saved
        _savedModels.value = updated
        persistSavedModels(updated)
        return Result.success(saved)
    }

    fun loadSavedModel(modelId: String): Boolean {
        val found = _savedModels.value.firstOrNull { it.id == modelId } ?: return false
        updateAndSave(found.snapshot)
        return true
    }

    fun deleteSavedModel(modelId: String) {
        val updated = _savedModels.value.filterNot { it.id == modelId }
        _savedModels.value = updated
        persistSavedModels(updated)
    }

    fun importSnapshotJson(jsonText: String): Result<String> {
        return try {
            val imported = json.decodeFromString<TeachableModelSnapshot>(jsonText)
            updateAndSave(imported)
            Result.success("Imported ${imported.classes.size} classes")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun exportSnapshotJson(modelId: String? = null): Result<Pair<String, String>> {
        val (name, snap) = if (modelId != null) {
            val found = _savedModels.value.firstOrNull { it.id == modelId }
                ?: return Result.failure(IllegalArgumentException("Saved model not found"))
            found.name to found.snapshot
        } else {
            if (!isTrained) return Result.failure(IllegalStateException("Train the model before downloading"))
            val defaultName = _snapshot.value.classes.joinToString("_") { it.name }.ifBlank { "titan_face_model" }
            defaultName to _snapshot.value
        }
        val safeName = name.trim().replace(Regex("""[^a-zA-Z0-9_-]+"""), "_").trim('_').ifEmpty { "titan_face_model" }
        return Result.success("${safeName}.json" to json.encodeToString(snap))
    }

    fun downloadToLocalStorage(customName: String = "", modelId: String? = null): Result<String> {
        val (defaultFileName, jsonContent) = exportSnapshotJson(modelId).getOrElse { return Result.failure(it) }
        val fileName = if (customName.isNotBlank()) {
            val safe = customName.trim().replace(Regex("""[^a-zA-Z0-9_-]+"""), "_").trim('_')
            if (safe.isNotEmpty()) "${safe}.json" else defaultFileName
        } else defaultFileName

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TitanRoverAI")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return Result.failure(IllegalStateException("Could not create file in Downloads"))
                resolver.openOutputStream(uri)?.use { it.write(jsonContent.toByteArray(Charsets.UTF_8)) }
                    ?: return Result.failure(IllegalStateException("Could not write to Downloads"))
                Result.success("Downloaded to Downloads/TitanRoverAI/$fileName")
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TitanRoverAI").apply { mkdirs() }
                val outFile = File(dir, fileName)
                outFile.writeText(jsonContent)
                Result.success("Downloaded to ${outFile.absolutePath}")
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun exportToUri(uri: Uri, modelId: String? = null): Result<String> {
        val (fileName, jsonContent) = exportSnapshotJson(modelId).getOrElse { return Result.failure(it) }
        return try {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(jsonContent.toByteArray(Charsets.UTF_8))
            } ?: return Result.failure(IllegalStateException("Cannot open destination URI"))
            Result.success("Saved $fileName to local storage")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun updateAndSave(next: TeachableModelSnapshot) {
        _snapshot.value = next
        try {
            storeFile.writeText(json.encodeToString(next))
        } catch (_: Exception) {
        }
    }

    private fun loadFromDisk(): TeachableModelSnapshot {
        return try {
            if (storeFile.exists()) {
                json.decodeFromString<TeachableModelSnapshot>(storeFile.readText())
            } else {
                TeachableModelSnapshot()
            }
        } catch (_: Exception) {
            TeachableModelSnapshot()
        }
    }

    private fun persistSavedModels(list: List<SavedFaceModel>) {
        try {
            libraryFile.writeText(json.encodeToString(list))
        } catch (_: Exception) {
        }
    }

    private fun loadSavedModels(): List<SavedFaceModel> {
        return try {
            if (libraryFile.exists()) {
                json.decodeFromString<List<SavedFaceModel>>(libraryFile.readText())
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
