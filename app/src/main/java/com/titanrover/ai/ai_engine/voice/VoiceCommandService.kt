package com.titanrover.ai.ai_engine.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Offline streaming Voice Command service powered by Moonshine Tiny ONNX (16kHz PCM + VAD).
 */
class VoiceCommandService(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val moonshine = MoonshineAsrEngine(context)

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _lastCommand = MutableStateFlow("")
    val lastCommand: StateFlow<String> = _lastCommand.asStateFlow()

    private val _liveLevel = MutableStateFlow(0f)
    val liveLevel: StateFlow<Float> = _liveLevel.asStateFlow()

    @Volatile
    var customAudioClassifier: ((FloatArray) -> String?)? = null

    private var listenJob: Job? = null

    @SuppressLint("MissingPermission")
    fun startListening(@Suppress("UNUSED_PARAMETER") continuousMode: Boolean = true) {
        if (listenJob != null) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val sampleRate = 16000
        val chunkSamples = 800 // 50ms chunks for fast VAD response
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(chunkSamples * 2)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return
        }

        _isListening.value = true
        listenJob = scope.launch {
            moonshine.init()
            val pcmBuf = ShortArray(chunkSamples)
            val speechBuffer = ArrayList<Float>((sampleRate * 1.6f).toInt())
            var inSpeech = false
            var silenceChunks = 0

            try {
                recorder.startRecording()
                while (isActive) {
                    val read = recorder.read(pcmBuf, 0, pcmBuf.size)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = pcmBuf[i].toDouble() / Short.MAX_VALUE
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / read).toFloat()
                    _liveLevel.value = (rms * 6f).coerceIn(0f, 1f)

                    if (rms > 0.022f) {
                        inSpeech = true
                        silenceChunks = 0
                    } else if (inSpeech) {
                        silenceChunks++
                    }

                    if (inSpeech) {
                        for (i in 0 until read) {
                            speechBuffer.add(pcmBuf[i].toFloat() / Short.MAX_VALUE)
                        }
                    }

                    val maxReached = speechBuffer.size >= (sampleRate * 1.6f).toInt() // 1.6s max utterance
                    val endOfUtterance = inSpeech && (silenceChunks >= 3 || maxReached)
                    if (endOfUtterance) {
                        if (speechBuffer.size >= 3200) { // >= 200ms of speech
                            val samples = speechBuffer.toFloatArray()
                            val custom = customAudioClassifier
                            val text = if (custom != null) {
                                custom(samples).orEmpty()
                            } else {
                                moonshine.transcribe(samples)
                            }
                            if (text.isNotEmpty()) {
                                _lastCommand.value = text
                            }
                        }
                        speechBuffer.clear()
                        inSpeech = false
                        silenceChunks = 0
                    }
                }
            } catch (_: Exception) {
            } finally {
                _isListening.value = false
                try { recorder.stop() } catch (_: Exception) {}
                recorder.release()
            }
        }
    }

    fun clearCommand() {
        _lastCommand.value = ""
    }

    fun stopListening() {
        listenJob?.cancel()
        listenJob = null
        _isListening.value = false
        _liveLevel.value = 0f
    }

    fun destroy() {
        stopListening()
        moonshine.close()
        scope.cancel()
    }
}
