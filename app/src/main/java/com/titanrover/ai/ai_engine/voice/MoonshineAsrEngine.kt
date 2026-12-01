package com.titanrover.ai.ai_engine.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * On-device offline speech recognition using Useful Sensors' Moonshine Tiny (quantized ONNX).
 * - Encoder: encoder_model_quantized.onnx (16kHz PCM float32 -> encoder_hidden_states)
 * - Decoder: decoder_model_quantized.onnx (autoregressive greedy decoding -> token IDs)
 */
class MoonshineAsrEngine(private val context: Context) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private var encoderSession: OrtSession? = null
    private var decoderSession: OrtSession? = null
    private var vocabById: Array<String> = emptyArray()

    @Volatile
    var isReady: Boolean = false
        private set

    fun init() {
        if (isReady) return
        try {
            val dir = File(context.cacheDir, "moonshine").apply { mkdirs() }
            val encFile = copyAssetIfNeeded("models/moonshine/encoder_model_quantized.onnx", File(dir, "enc.onnx"))
            val decFile = copyAssetIfNeeded("models/moonshine/decoder_model_quantized.onnx", File(dir, "dec.onnx"))
            val tokFile = copyAssetIfNeeded("models/moonshine/tokenizer.json", File(dir, "tokenizer.json"))

            vocabById = loadVocab(tokFile)

            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
            }
            encoderSession = env.createSession(encFile.absolutePath, opts)
            decoderSession = env.createSession(decFile.absolutePath, opts)
            isReady = true
            Log.i("MoonshineASR", "Moonshine Tiny ONNX initialized (vocab=${vocabById.size})")
        } catch (e: Exception) {
            Log.e("MoonshineASR", "Failed to initialize Moonshine Tiny ONNX", e)
            isReady = false
        }
    }

    fun transcribe(pcm16k: FloatArray): String {
        val enc = encoderSession ?: return ""
        val dec = decoderSession ?: return ""
        if (!isReady || pcm16k.size < 1600) return ""

        val audioShape = longArrayOf(1L, pcm16k.size.toLong())
        val encInputName = enc.inputNames.firstOrNull() ?: "input_values"

        return try {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(pcm16k), audioShape).use { audioTensor ->
                enc.run(mapOf(encInputName to audioTensor)).use { encOut ->
                    val hiddenVal = encOut[0].value
                    @Suppress("UNCHECKED_CAST")
                    val hiddenArr = hiddenVal as? Array<Array<FloatArray>> ?: return ""
                    val seqLen = hiddenArr[0].size
                    val hidDim = hiddenArr[0].firstOrNull()?.size ?: 288
                    val flatHidden = FloatArray(seqLen * hidDim)
                    for (t in 0 until seqLen) {
                        hiddenArr[0][t].copyInto(flatHidden, t * hidDim)
                    }

                    val hiddenShape = longArrayOf(1L, seqLen.toLong(), hidDim.toLong())
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(flatHidden), hiddenShape).use { hiddenTensor ->
                        val decInputIdsName = dec.inputNames.firstOrNull { it.contains("input_ids") } ?: "input_ids"
                        val decHiddenName = dec.inputNames.firstOrNull { it.contains("encoder") } ?: "encoder_hidden_states"

                        val tokens = mutableListOf(BOS_ID)
                        val maxTokens = 20
                        for (step in 0 until maxTokens) {
                            val idArray = LongArray(tokens.size) { i -> tokens[i].toLong() }
                            val idShape = longArrayOf(1L, tokens.size.toLong())
                            val nextId = OnnxTensor.createTensor(env, LongBuffer.wrap(idArray), idShape).use { idTensor ->
                                dec.run(
                                    mapOf(
                                        decInputIdsName to idTensor,
                                        decHiddenName to hiddenTensor
                                    )
                                ).use { decOut ->
                                    @Suppress("UNCHECKED_CAST")
                                    val logits = decOut[0].value as? Array<Array<FloatArray>> ?: return@use EOS_ID
                                    val lastLogits = logits[0].lastOrNull() ?: return@use EOS_ID
                                    argmax(lastLogits)
                                }
                            }
                            if (nextId == EOS_ID || nextId == 0) break
                            tokens.add(nextId)
                        }
                        decodeTokens(tokens)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("MoonshineASR", "Transcribe failed", e)
            ""
        }
    }

    private fun decodeTokens(tokens: List<Int>): String {
        val sb = StringBuilder()
        for (id in tokens) {
            if (id <= 2 || id >= vocabById.size) continue
            sb.append(vocabById[id].replace('\u2581', ' '))
        }
        return sb.toString().trim().lowercase()
    }

    private fun argmax(arr: FloatArray): Int {
        var bestIdx = 0
        var bestVal = Float.NEGATIVE_INFINITY
        for (i in arr.indices) {
            if (arr[i] > bestVal) {
                bestVal = arr[i]
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun loadVocab(file: File): Array<String> {
        val root = JSONObject(file.readText())
        val vocabObj = root.getJSONObject("model").getJSONObject("vocab")
        val arr = Array(32768) { "" }
        val keys = vocabObj.keys()
        while (keys.hasNext()) {
            val tok = keys.next()
            val id = vocabObj.optInt(tok, -1)
            if (id in arr.indices) {
                arr[id] = tok
            }
        }
        return arr
    }

    private fun copyAssetIfNeeded(assetPath: String, dest: File): File {
        if (!dest.exists() || dest.length() == 0L) {
            context.assets.open(assetPath).use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return dest
    }

    fun close() {
        try { encoderSession?.close() } catch (_: Exception) {}
        try { decoderSession?.close() } catch (_: Exception) {}
        encoderSession = null
        decoderSession = null
        isReady = false
    }

    companion object {
        private const val BOS_ID = 1
        private const val EOS_ID = 2
    }
}
