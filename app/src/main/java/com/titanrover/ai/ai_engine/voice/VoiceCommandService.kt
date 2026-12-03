package com.titanrover.ai.ai_engine.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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

enum class VoiceEngineMode {
    MOONSHINE_TINY,
    GOOGLE_SPEECH
}

/**
 * Streaming Voice Command service supporting Moonshine Tiny ONNX and Android Google SpeechRecognizer (en-IN).
 */
class VoiceCommandService(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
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
    private var speechRecognizer: SpeechRecognizer? = null
    @Volatile
    private var googleActive = false
    @Volatile
    private var currentMode: VoiceEngineMode = VoiceEngineMode.MOONSHINE_TINY
    @Volatile
    private var googleLang: String = "en-IN"

    @SuppressLint("MissingPermission")
    fun startListening(
        @Suppress("UNUSED_PARAMETER") continuousMode: Boolean = true,
        mode: VoiceEngineMode = VoiceEngineMode.MOONSHINE_TINY
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        _lastCommand.value = ""
        if (_isListening.value && currentMode == mode && (listenJob != null || googleActive)) {
            return
        }
        stopListening()
        currentMode = mode
        if (mode == VoiceEngineMode.GOOGLE_SPEECH) {
            startGoogleSpeech()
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

    private fun startGoogleSpeech() {
        googleActive = true
        googleLang = "en-IN"
        _isListening.value = true
        mainHandler.postDelayed({
            if (!googleActive) return@postDelayed
            val avail = SpeechRecognizer.isRecognitionAvailable(context)
            android.util.Log.i("TitanVoice", "startGoogleSpeech avail=$avail")
            if (!avail) {
                googleActive = false
                startListening(true, VoiceEngineMode.MOONSHINE_TINY)
                return@postDelayed
            }
            createAndStartGoogleRecognizer()
        }, 120L)
    }

    private fun createAndStartGoogleRecognizer() {
        if (!googleActive) return
        runCatching { speechRecognizer?.destroy() }
        val googleTtsComponent = ComponentName(
            "com.google.android.tts",
            "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService"
        )
        val hasGoogleTts = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getServiceInfo(googleTtsComponent, 0) != null
        }.getOrDefault(false)
        val recognizer = if (hasGoogleTts) {
            android.util.Log.i("TitanVoice", "Using GoogleTTSRecognitionService")
            SpeechRecognizer.createSpeechRecognizer(context, googleTtsComponent)
        } else {
            android.util.Log.i("TitanVoice", "Using default SpeechRecognizer")
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                android.util.Log.i("TitanVoice", "Google onReadyForSpeech ($googleLang)")
                _liveLevel.value = 0.12f
            }
            override fun onBeginningOfSpeech() {
                _liveLevel.value = 0.25f
            }
            override fun onRmsChanged(rmsdB: Float) {
                _liveLevel.value = ((rmsdB + 2f) / 10f).coerceIn(0.06f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                _liveLevel.value = 0.05f
            }
            override fun onError(error: Int) {
                android.util.Log.w("TitanVoice", "Google onError=$error (lang=$googleLang)")
                if (!googleActive) return
                if ((error == 12 || error == 13) && googleLang == "en-IN") {
                    googleLang = "en-US"
                    scheduleGoogleRestart(150L, recreate = true)
                    return
                }
                val delayMs = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 500L else 200L
                scheduleGoogleRestart(
                    delayMs,
                    recreate = (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT)
                )
            }
            override fun onResults(results: Bundle?) {
                val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim()?.lowercase().orEmpty()
                android.util.Log.i("TitanVoice", "Google onResults='$best'")
                if (best.isNotEmpty()) {
                    _lastCommand.value = best
                }
                if (googleActive) scheduleGoogleRestart(100L, recreate = false)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim()?.lowercase().orEmpty()
                if (partial.isNotEmpty()) {
                    android.util.Log.i("TitanVoice", "Google onPartial='$partial'")
                    _lastCommand.value = partial
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        beginGoogleRecognize(recognizer)
    }

    private fun beginGoogleRecognize(recognizer: SpeechRecognizer) {
        if (!googleActive) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, googleLang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, googleLang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
        }
        runCatching { recognizer.startListening(intent) }
            .onFailure {
                android.util.Log.e("TitanVoice", "Google startListening failed", it)
                if (googleActive) scheduleGoogleRestart(350L, recreate = true)
            }
    }

    private fun scheduleGoogleRestart(delayMs: Long, recreate: Boolean) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (!googleActive) return@postDelayed
            if (recreate || speechRecognizer == null) {
                createAndStartGoogleRecognizer()
            } else {
                beginGoogleRecognize(speechRecognizer!!)
            }
        }, delayMs)
    }

    fun stopListening() {
        googleActive = false
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            runCatching {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            }
            speechRecognizer = null
        }
        listenJob?.cancel()
        listenJob = null
        _isListening.value = false
        _liveLevel.value = 0f
        _lastCommand.value = ""
    }

    fun destroy() {
        stopListening()
        moonshine.close()
        scope.cancel()
    }
}
