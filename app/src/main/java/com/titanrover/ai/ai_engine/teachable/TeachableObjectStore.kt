package com.titanrover.ai.ai_engine.teachable

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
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
data class ObjectClassRecord(
    val id: String,
    val name: String,
    val embeddings: List<List<Float>> = emptyList(),
    val centroid: List<Float> = emptyList(),
    val weights: List<Float> = emptyList(),
    val bias: Float = 0f,
    val adaptiveThreshold: Float = 0.72f
)

@Serializable
data class TeachableObjectSnapshot(
    val isTrained: Boolean = false,
    val trainedAtMs: Long = 0L,
    val epochs: Int = 60,
    val finalLoss: Float = 0f,
    val finalAccuracyPct: Float = 0f,
    val featureVersion: Int = ObjectEmbeddingExtractor.FEATURE_VERSION,
    val classes: List<ObjectClassRecord> = emptyList()
)

@Serializable
data class SavedObjectModel(
    val id: String,
    val name: String,
    val savedAtMs: Long,
    val snapshot: TeachableObjectSnapshot
)

data class ObjectMatchResult(
    val label: String,
    val confidence: Float,
    val isKnown: Boolean
)

/**
 * Persistent on-device Teachable Object Model store.
 * Students capture/upload object samples, train a multi-class classifier with
 * configurable epochs and learning rate, save named models, and use each saved
 * model as its own block in Blockly.
 */
class TeachableObjectStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val storeFile = File(context.filesDir, "teachable_object_store.json")
    private val libraryFile = File(context.filesDir, "saved_object_models.json")

    private val _snapshot = MutableStateFlow(loadSnapshot())
    val snapshot: StateFlow<TeachableObjectSnapshot> = _snapshot.asStateFlow()

    private val _savedModels = MutableStateFlow(loadSavedModelsList())
    val savedModels: StateFlow<List<SavedObjectModel>> = _savedModels.asStateFlow()

    private val _trainingProgress = MutableStateFlow(TrainingProgress())
    val trainingProgress: StateFlow<TrainingProgress> = _trainingProgress.asStateFlow()

    val isTrained: Boolean
        get() = _snapshot.value.isTrained && _snapshot.value.classes.any { it.centroid.isNotEmpty() }

    private fun loadSnapshot(): TeachableObjectSnapshot {
        if (!storeFile.exists()) return TeachableObjectSnapshot()
        return try {
            json.decodeFromString<TeachableObjectSnapshot>(storeFile.readText())
        } catch (_: Exception) {
            TeachableObjectSnapshot()
        }
    }

    private fun loadSavedModelsList(): List<SavedObjectModel> {
        if (!libraryFile.exists()) return emptyList()
        return try {
            json.decodeFromString<List<SavedObjectModel>>(libraryFile.readText())
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persistLibrary(list: List<SavedObjectModel>) {
        _savedModels.value = list
        try {
            libraryFile.writeText(json.encodeToString(list))
        } catch (_: Exception) {
        }
    }

    private fun updateAndSave(next: TeachableObjectSnapshot) {
        _snapshot.value = next
        try {
            storeFile.writeText(json.encodeToString(next))
        } catch (_: Exception) {
        }
    }

    fun addClass(name: String): ObjectClassRecord {
        val clean = name.trim().ifEmpty { "Object ${_snapshot.value.classes.size + 1}" }
        val existing = _snapshot.value.classes.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        if (existing != null) return existing

        val rec = ObjectClassRecord(
            id = UUID.randomUUID().toString().take(8),
            name = clean
        )
        val cur = _snapshot.value
        updateAndSave(cur.copy(isTrained = false, classes = cur.classes + rec))
        return rec
    }

    fun removeClass(classId: String) {
        val cur = _snapshot.value
        updateAndSave(cur.copy(isTrained = false, classes = cur.classes.filterNot { it.id == classId }))
    }

    fun addSampleFromBitmap(classId: String, bitmap: Bitmap): Result<Int> {
        val emb = ObjectEmbeddingExtractor.extract(bitmap)
        val cur = _snapshot.value
        var newCount = 0
        val updated = cur.classes.map { cls ->
            if (cls.id == classId) {
                val list = (cls.embeddings + listOf(emb)).takeLast(40)
                newCount = list.size
                cls.copy(embeddings = list)
            } else {
                cls
            }
        }
        updateAndSave(cur.copy(isTrained = false, classes = updated))
        return Result.success(newCount)
    }

    suspend fun trainModel(epochs: Int = 60, learningRate: Float = 0.35f): Result<String> =
        withContext(Dispatchers.Default) {
            val cur = _snapshot.value
            val nonEmpty = cur.classes.filter { it.embeddings.isNotEmpty() }
            if (nonEmpty.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Add at least 1 object class with samples"))
            }
            val dim = nonEmpty.first().embeddings.first().size
            val k = nonEmpty.size

            val centroids = Array(k) { idx ->
                val list = nonEmpty[idx].embeddings
                val c = FloatArray(dim)
                for (e in list) {
                    for (d in 0 until dim) c[d] += e[d]
                }
                var norm = 0f
                val sampleCount = list.size.coerceAtLeast(1).toFloat()
                for (d in 0 until dim) {
                    c[d] = c[d] / sampleCount
                    norm += c[d] * c[d]
                }
                val inv = 1f / kotlin.math.sqrt(norm.toDouble()).toFloat().coerceAtLeast(1e-6f)
                for (d in 0 until dim) c[d] *= inv
                c
            }

            val weights = Array(k) { idx -> centroids[idx].copyOf() }
            val biases = FloatArray(k)
            val samples = nonEmpty.flatMapIndexed { idx, cls -> cls.embeddings.map { it to idx } }
            val total = samples.size.coerceAtLeast(1)

            var lastLoss = 0f
            var lastAcc = 0f

            for (ep in 1..epochs) {
                var lossSum = 0.0
                var correct = 0
                val gradW = Array(k) { FloatArray(dim) }
                val gradB = FloatArray(k)

                for ((x, label) in samples) {
                    val logits = FloatArray(k)
                    var maxLogit = Float.NEGATIVE_INFINITY
                    for (c in 0 until k) {
                        var dot = biases[c]
                        val w = weights[c]
                        for (d in 0 until dim) dot += w[d] * x[d]
                        logits[c] = dot
                        if (dot > maxLogit) maxLogit = dot
                    }

                    var sumExp = 0.0
                    val probs = FloatArray(k)
                    for (c in 0 until k) {
                        val e = exp((logits[c] - maxLogit).toDouble())
                        probs[c] = e.toFloat()
                        sumExp += e
                    }
                    for (c in 0 until k) probs[c] = (probs[c] / sumExp).toFloat()

                    var pred = 0
                    for (c in 1 until k) if (probs[c] > probs[pred]) pred = c
                    if (pred == label) correct++

                    lossSum -= ln(probs[label].toDouble().coerceAtLeast(1e-7))

                    for (c in 0 until k) {
                        val err = probs[c] - if (c == label) 1f else 0f
                        gradB[c] += err
                        val gw = gradW[c]
                        for (d in 0 until dim) gw[d] += err * x[d]
                    }
                }

                val lrStep = learningRate / total
                for (c in 0 until k) {
                    biases[c] -= lrStep * gradB[c]
                    val w = weights[c]
                    val gw = gradW[c]
                    for (d in 0 until dim) {
                        w[d] = w[d] * (1f - 1e-4f) - lrStep * gw[d]
                    }
                }

                lastLoss = (lossSum / total).toFloat()
                lastAcc = (correct * 100f) / total
                _trainingProgress.value = TrainingProgress(
                    isTraining = ep < epochs,
                    currentEpoch = ep,
                    totalEpochs = epochs,
                    loss = lastLoss,
                    accuracyPct = lastAcc
                )
                delay(16L)
            }

            val trainedMap = nonEmpty.mapIndexed { idx, cls ->
                val centList = centroids[idx].toList()
                val intraSims = cls.embeddings.map { ObjectEmbeddingExtractor.cosineSimilarity(it, centList) }
                val minIntra = intraSims.minOrNull() ?: 0.82f
                val adaptiveThresh = (minIntra - 0.12f).coerceIn(0.72f, 0.88f)
                cls.id to cls.copy(
                    centroid = centList,
                    weights = weights[idx].toList(),
                    bias = biases[idx],
                    adaptiveThreshold = adaptiveThresh
                )
            }.toMap()

            val updatedAll = cur.classes.map { cls -> trainedMap[cls.id] ?: cls }
            val next = TeachableObjectSnapshot(
                isTrained = true,
                trainedAtMs = System.currentTimeMillis(),
                epochs = epochs,
                finalLoss = lastLoss,
                finalAccuracyPct = lastAcc,
                featureVersion = ObjectEmbeddingExtractor.FEATURE_VERSION,
                classes = updatedAll
            )
            updateAndSave(next)
            Result.success("Trained $epochs epochs | Acc: ${lastAcc.toInt()}% | Loss: ${"%.3f".format(lastLoss)}")
        }

    fun classifyBitmap(bitmap: Bitmap): ObjectMatchResult {
        val snap = _snapshot.value
        val classes = snap.classes.filter { it.centroid.isNotEmpty() }
        if (classes.isEmpty()) {
            return ObjectMatchResult("Unknown", 0f, isKnown = false)
        }
        val embedding = ObjectEmbeddingExtractor.extract(bitmap)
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
            val centroidSim = ObjectEmbeddingExtractor.cosineSimilarity(embedding, cls.centroid)
            val topSampleSim = cls.embeddings
                .filter { it.size == embedding.size }
                .maxOfOrNull { ObjectEmbeddingExtractor.cosineSimilarity(embedding, it) } ?: centroidSim
            val sim = 0.5f * centroidSim + 0.5f * topSampleSim
            if (sim > bestSim) {
                bestSim = sim
                bestIdx = idx
            }
        }

        val bestClass = classes[bestIdx]
        val prob = softmaxProbs?.get(bestIdx) ?: 1f
        val secondProb = softmaxProbs?.filterIndexed { i, _ -> i != bestIdx }?.maxOrNull() ?: 0f
        val marginOk = softmaxProbs == null || (prob >= 0.55f && (prob - secondProb) >= 0.16f)
        // Single-class models need a stricter open-set threshold so empty backgrounds don't trigger
        val minRequired = if (classes.size == 1) 0.76f else 0.70f
        val threshold = bestClass.adaptiveThreshold.coerceAtLeast(minRequired)

        val conf = bestSim.coerceIn(0f, 1f)
        return if (bestSim >= threshold && marginOk) {
            ObjectMatchResult(bestClass.name, conf, isKnown = true)
        } else {
            ObjectMatchResult("Unknown", conf, isKnown = false)
        }
    }

    fun saveTrainedModelAs(modelName: String): Result<SavedObjectModel> {
        val cur = _snapshot.value
        if (!isTrained) {
            return Result.failure(IllegalStateException("Train the object model before saving"))
        }
        val clean = modelName.trim().ifEmpty { "Object Model ${_savedModels.value.size + 1}" }
        val existing = _savedModels.value.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        val saved = SavedObjectModel(
            id = existing?.id ?: UUID.randomUUID().toString().take(8),
            name = clean,
            savedAtMs = System.currentTimeMillis(),
            snapshot = cur
        )
        persistLibrary(_savedModels.value.filterNot { it.id == saved.id } + saved)
        return Result.success(saved)
    }

    fun loadSavedModel(modelId: String): Boolean {
        val target = _savedModels.value.firstOrNull { it.id == modelId } ?: return false
        updateAndSave(target.snapshot)
        return true
    }

    fun deleteSavedModel(modelId: String) {
        persistLibrary(_savedModels.value.filterNot { it.id == modelId })
    }

    fun downloadToLocalStorage(customName: String, modelId: String? = null): Result<String> {
        val targetSnap = if (modelId != null) {
            _savedModels.value.firstOrNull { it.id == modelId }?.snapshot
                ?: return Result.failure(IllegalStateException("Saved object model not found"))
        } else {
            _snapshot.value
        }
        if (!targetSnap.isTrained) {
            return Result.failure(IllegalStateException("Train the object model before downloading"))
        }
        val safeName = customName.trim().replace(Regex("[^A-Za-z0-9_\\-]"), "_")
            .ifEmpty { "titan_object_model" }
        val fileName = "$safeName.json"
        val jsonText = json.encodeToString(targetSnap)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TitanRover")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return Result.failure(IllegalStateException("MediaStore failed"))
                context.contentResolver.openOutputStream(uri)?.use { it.write(jsonText.toByteArray()) }
                Result.success("Downloaded to Downloads/TitanRover/$fileName")
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TitanRover")
                dir.mkdirs()
                val out = File(dir, fileName)
                out.writeText(jsonText)
                Result.success("Downloaded to ${out.absolutePath}")
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun exportToUri(uri: Uri, modelId: String? = null): Result<String> {
        val targetSnap = if (modelId != null) {
            _savedModels.value.firstOrNull { it.id == modelId }?.snapshot
                ?: return Result.failure(IllegalStateException("Saved object model not found"))
        } else {
            _snapshot.value
        }
        if (!targetSnap.isTrained) {
            return Result.failure(IllegalStateException("Train the object model before exporting"))
        }
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.encodeToString(targetSnap).toByteArray())
            } ?: return Result.failure(IllegalStateException("Unable to open destination file"))
            Result.success("Exported trained object model")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun importSnapshotJson(jsonText: String): Result<String> {
        return try {
            val snap = json.decodeFromString<TeachableObjectSnapshot>(jsonText)
            if (snap.classes.isEmpty()) {
                return Result.failure(IllegalArgumentException("No object classes found in model JSON"))
            }
            updateAndSave(snap)
            Result.success("Imported ${snap.classes.size} object classes")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
