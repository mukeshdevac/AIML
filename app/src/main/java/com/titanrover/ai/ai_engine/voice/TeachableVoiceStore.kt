package com.titanrover.ai.ai_engine.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.titanrover.ai.ai_engine.teachable.FaceEmbeddingExtractor
import com.titanrover.ai.ai_engine.teachable.TrainingProgress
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

@Serializable
data class VoiceClassRecord(
    val id: String,
    val name: String,
    val embeddings: List<List<Float>> = emptyList(),
    val centroid: List<Float> = emptyList(),
    val weights: List<Float> = emptyList(),
    val bias: Float = 0f
)

@Serializable
data class TeachableVoiceSnapshot(
    val isTrained: Boolean = false,
    val epochs: Int = 60,
    val finalAccuracyPct: Float = 0f,
    val classes: List<VoiceClassRecord> = emptyList()
)

data class VoiceMatchResult(
    val label: String,
    val confidence: Float,
    val isKnown: Boolean
)

/**
 * Teachable Audio / Voice Command Trainer:
 * Captures 1.2s 16kHz mic clips, extracts 32-dim spectral-band + ZCR + envelope embeddings,
 * and trains neural softmax weights over epochs.
 */
class TeachableVoiceStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val storeFile = File(context.filesDir, "teachable_voice.json")

    private val _snapshot = MutableStateFlow(loadFromDisk())
    val snapshot: StateFlow<TeachableVoiceSnapshot> = _snapshot.asStateFlow()

    private val _trainingProgress = MutableStateFlow(TrainingProgress())
    val trainingProgress: StateFlow<TrainingProgress> = _trainingProgress.asStateFlow()

    val isTrained: Boolean
        get() = _snapshot.value.isTrained && _snapshot.value.classes.any { it.centroid.isNotEmpty() }

    fun addClass(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val cur = _snapshot.value
        updateAndSave(
            cur.copy(
                isTrained = false,
                classes = cur.classes + VoiceClassRecord(
                    id = UUID.randomUUID().toString().take(8),
                    name = clean
                )
            )
        )
    }

    fun removeClass(classId: String) {
        val cur = _snapshot.value
        val next = cur.classes.filterNot { it.id == classId }
        updateAndSave(cur.copy(isTrained = cur.isTrained && next.any { it.centroid.isNotEmpty() }, classes = next))
    }

    @SuppressLint("MissingPermission")
    suspend fun recordSampleForClass(classId: String, durationMs: Long = 1200L): Result<String> =
        withContext(Dispatchers.IO) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return@withContext Result.failure(IllegalStateException("Microphone permission required"))
            }

            val sampleRate = 16000
            val totalSamples = ((sampleRate * durationMs) / 1000L).toInt()
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@withContext Result.failure(IllegalStateException("Mic init failed"))
            }

            val floatSamples = FloatArray(totalSamples)
            val shortBuf = ShortArray(1600)
            var offset = 0
            try {
                recorder.startRecording()
                while (offset < totalSamples) {
                    val read = recorder.read(shortBuf, 0, minOf(shortBuf.size, totalSamples - offset))
                    if (read > 0) {
                        for (i in 0 until read) {
                            floatSamples[offset + i] = shortBuf[i].toFloat() / Short.MAX_VALUE
                        }
                        offset += read
                    }
                }
            } finally {
                try { recorder.stop() } catch (_: Exception) {}
                recorder.release()
            }

            val emb = extractAudioEmbedding(floatSamples)
            val cur = _snapshot.value
            val updated = cur.classes.map { cls ->
                if (cls.id == classId) cls.copy(embeddings = cls.embeddings + listOf(emb)) else cls
            }
            updateAndSave(cur.copy(isTrained = false, classes = updated))
            Result.success("Recorded ${(durationMs / 1000f)}s voice sample")
        }

    suspend fun trainModel(epochs: Int = 60, learningRate: Float = 0.35f): Result<String> =
        withContext(Dispatchers.Default) {
            val cur = _snapshot.value
            val nonEmpty = cur.classes.filter { it.embeddings.isNotEmpty() }
            if (nonEmpty.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Record at least 1 voice sample first"))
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

            var lastLoss = 0f
            var lastAcc = 100f
            for (ep in 1..epochs) {
                samples.shuffle()
                var epLoss = 0f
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
                    epLoss += -ln(probs[targetIdx].coerceAtLeast(1e-6f))

                    val lr = learningRate * (1f - 0.5f * (ep.toFloat() / epochs))
                    for (c in 0 until numClasses) {
                        val grad = probs[c] - (if (c == targetIdx) 1f else 0f)
                        val w = weights[c]
                        for (d in 0 until minOf(dim, x.size)) {
                            w[d] -= lr * (grad * x[d] + 0.0005f * w[d])
                        }
                        biases[c] -= lr * grad
                    }
                }
                lastLoss = epLoss / samples.size.coerceAtLeast(1)
                lastAcc = (correct * 100f) / samples.size.coerceAtLeast(1)
                _trainingProgress.value = TrainingProgress(
                    isTraining = ep < epochs,
                    currentEpoch = ep,
                    totalEpochs = epochs,
                    loss = lastLoss,
                    accuracyPct = lastAcc
                )
                delay(14L)
            }

            val trainedMap = nonEmpty.mapIndexed { idx, cls ->
                cls.id to cls.copy(
                    centroid = centroids[idx].toList(),
                    weights = weights[idx].toList(),
                    bias = biases[idx]
                )
            }.toMap()
            val updatedAll = cur.classes.map { cls -> trainedMap[cls.id] ?: cls }
            updateAndSave(
                TeachableVoiceSnapshot(
                    isTrained = true,
                    epochs = epochs,
                    finalAccuracyPct = lastAcc,
                    classes = updatedAll
                )
            )
            Result.success("Trained $epochs epochs | Acc: ${lastAcc.toInt()}% | Loss: ${"%.3f".format(lastLoss)}")
        }

    fun classifyAudio(pcm16k: FloatArray): VoiceMatchResult {
        val classes = _snapshot.value.classes.filter { it.centroid.isNotEmpty() }
        if (classes.isEmpty()) return VoiceMatchResult("Untrained", 0f, false)

        val emb = extractAudioEmbedding(pcm16k)
        var bestIdx = 0
        var bestSim = -1f
        classes.forEachIndexed { idx, cls ->
            val sim = FaceEmbeddingExtractor.cosineSimilarity(emb, cls.centroid)
            if (sim > bestSim) {
                bestSim = sim
                bestIdx = idx
            }
        }
        return if (bestSim >= 0.72f) {
            VoiceMatchResult(classes[bestIdx].name, bestSim.coerceIn(0f, 1f), true)
        } else {
            VoiceMatchResult("Unknown", bestSim.coerceIn(0f, 1f), false)
        }
    }

    /**
     * Extracts a 32-dim zero-mean L2-normalized audio signature:
     * - 16 temporal RMS energy bins across the utterance
     * - 8 DFT frequency band energies (200Hz..6kHz)
     * - 8 temporal Zero-Crossing Rate (ZCR) bins
     */
    fun extractAudioEmbedding(samples: FloatArray): List<Float> {
        val feat = FloatArray(32)
        val n = samples.size.coerceAtLeast(16)

        // 16 temporal RMS envelope bins
        val binLen = (n / 16).coerceAtLeast(1)
        for (b in 0 until 16) {
            val start = b * binLen
            val end = minOf(n, start + binLen)
            var sumSq = 0f
            for (i in start until end) sumSq += samples[i] * samples[i]
            feat[b] = ln(1f + 100f * (sumSq / (end - start).coerceAtLeast(1)))
        }

        // 8 DFT frequency bands on center window (256 samples)
        val winN = minOf(256, n)
        val off = (n - winN) / 2
        val targetFreqs = floatArrayOf(250f, 500f, 900f, 1400f, 2000f, 2800f, 3800f, 5000f)
        for (k in targetFreqs.indices) {
            val omega = (2.0 * Math.PI * targetFreqs[k]) / 16000.0
            var re = 0.0
            var im = 0.0
            for (i in 0 until winN) {
                val s = samples[off + i].toDouble()
                re += s * cos(omega * i)
                im -= s * sin(omega * i)
            }
            feat[16 + k] = ln(1.0 + re * re + im * im).toFloat()
        }

        // 8 Zero-Crossing Rate bins
        val zLen = (n / 8).coerceAtLeast(2)
        for (b in 0 until 8) {
            val start = b * zLen
            val end = minOf(n, start + zLen)
            var zcr = 0
            for (i in start + 1 until end) {
                if ((samples[i] >= 0f) != (samples[i - 1] >= 0f)) zcr++
            }
            feat[24 + b] = zcr.toFloat() / (end - start).coerceAtLeast(1)
        }

        var mean = 0f
        for (v in feat) mean += v
        mean /= feat.size
        val centered = FloatArray(feat.size) { i -> feat[i] - mean }
        return FaceEmbeddingExtractor.l2Normalize(centered).toList()
    }

    private fun updateAndSave(next: TeachableVoiceSnapshot) {
        _snapshot.value = next
        try {
            storeFile.writeText(json.encodeToString(next))
        } catch (_: Exception) {
        }
    }

    private fun loadFromDisk(): TeachableVoiceSnapshot {
        return try {
            if (storeFile.exists()) json.decodeFromString<TeachableVoiceSnapshot>(storeFile.readText())
            else TeachableVoiceSnapshot()
        } catch (_: Exception) {
            TeachableVoiceSnapshot()
        }
    }
}
