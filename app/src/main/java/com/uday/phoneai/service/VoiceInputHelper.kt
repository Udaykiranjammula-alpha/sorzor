package com.uday.phoneai.service

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max

/**
 * High-accuracy voice input with adaptive noise floor, VOICE_RECOGNITION audio tuning,
 * clean MediaRecorder lifecycle, and optional "Hey Zor" hands-free wake filtering.
 */
class VoiceInputHelper(
    private val context: Context,
    private val scope: CoroutineScope,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onListeningStateChanged(listening: Boolean, status: String)
        fun onAudioLevel(level: Float)
        fun onTranscript(text: String)
        fun onVoicePlan(plan: VoicePlan)
        fun onVoiceError(message: String)
        fun onWakeIgnored() {}
    }

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { context.getSharedPreferences("phoneai", Context.MODE_PRIVATE) }
    private var speech: SpeechRecognizer? = null
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var tone: ToneGenerator? = null
    private var audioJob: Job? = null

    private var voiceStartedAt = 0L
    private var lastVoiceAt = 0L
    private var heardVoice = false
    private var speechFrames = 0
    private var noiseFloor = 500
    private var calibrationSamples = 0
    private var wakeOnlyMode = false
    private var historyProvider: () -> List<Pair<String, String>> = { emptyList() }

    val isRecording: Boolean
        get() = recorder != null

    private val voiceMonitor = object : Runnable {
        override fun run() {
            val mic = recorder ?: return
            val now = SystemClock.elapsedRealtime()
            val amp = try { mic.maxAmplitude } catch (_: Exception) { 0 }

            if (calibrationSamples < 4) {
                noiseFloor = ((noiseFloor * calibrationSamples) + amp) / (calibrationSamples + 1)
                calibrationSamples++
            }
            val threshold = if (wakeOnlyMode) {
                max(1600, (noiseFloor * 2.8f).toInt().coerceAtMost(4200))
            } else {
                max(950, (noiseFloor * 2.1f).toInt().coerceAtMost(3200))
            }
            callbacks.onAudioLevel((amp / 10000f).coerceIn(0f, 1f))

            val minFrames = if (wakeOnlyMode) 4 else 2
            if (amp > threshold) {
                speechFrames++
                if (speechFrames >= minFrames) {
                    heardVoice = true
                }
                lastVoiceAt = now
            } else if (!heardVoice) {
                speechFrames = 0
            }

            val elapsed = now - voiceStartedAt
            val silence = now - lastVoiceAt

            if (wakeOnlyMode && !heardVoice && elapsed >= 6500L) {
                restartWakeWindow()
                return
            }

            if (elapsed >= 15_000L || (heardVoice && silence >= 1350L && elapsed >= 1200L)) {
                stopRecordingAndProcess(force = false)
            } else {
                handler.postDelayed(this, 110L)
            }
        }
    }

    fun start(history: List<Pair<String, String>>, wakeOnly: Boolean = false) {
        if (recorder != null) {
            if (wakeOnlyMode && wakeOnly) return
            if (wakeOnlyMode && !wakeOnly) {
                cancel()
            } else {
                stopRecordingAndProcess(force = true)
                return
            }
        }
        audioJob?.cancel()
        audioJob = null
        historyProvider = { history }
        wakeOnlyMode = wakeOnly
        if (SpeechRecognizer.isRecognitionAvailable(context) && !wakeOnly) {
            startNativeRecognizer()
        } else {
            startFallbackRecorder()
        }
    }

    private fun startNativeRecognizer() {
        playCue(ToneGenerator.TONE_PROP_BEEP)
        speech?.destroy()
        speech = SpeechRecognizer.createSpeechRecognizer(context).also { recognizer ->
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    callbacks.onListeningStateChanged(true, "LISTENING…")
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    callbacks.onAudioLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    callbacks.onAudioLevel(0f)
                    callbacks.onListeningStateChanged(false, "ANALYZING…")
                }
                override fun onError(error: Int) {
                    callbacks.onAudioLevel(0f)
                    callbacks.onListeningStateChanged(false, "Signal lost ($error) — tap to retry")
                }
                override fun onResults(results: Bundle?) {
                    callbacks.onAudioLevel(0f)
                    callbacks.onListeningStateChanged(false, "Ready")
                    val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!words.isNullOrBlank()) callbacks.onTranscript(words)
                    else callbacks.onVoiceError("I didn't catch that.")
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            recognizer.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
                }
            )
        }
    }

    private fun startFallbackRecorder() {
        val key = prefs.getString("api_key", "").orEmpty()
        if (key.isBlank()) {
            callbacks.onVoiceError("Add a Gemini API key in Config to activate voice recognition on this ROM.")
            return
        }
        try {
            if (!wakeOnlyMode) playCue(ToneGenerator.TONE_PROP_BEEP)
            val file = File.createTempFile("voice-", ".m4a", context.cacheDir)
            val mic = createConfiguredRecorder(file)
            recordingFile = file
            recorder = mic
            voiceStartedAt = SystemClock.elapsedRealtime()
            lastVoiceAt = voiceStartedAt
            heardVoice = false
            speechFrames = 0
            noiseFloor = 500
            calibrationSamples = 0
            callbacks.onListeningStateChanged(
                true,
                if (wakeOnlyMode) "HANDS-FREE — SAY \"ZOR…\"" else "LISTENING — SPEAK"
            )
            handler.postDelayed(voiceMonitor, 110L)
        } catch (e: Exception) {
            cancel()
            callbacks.onVoiceError("Microphone error: ${e.localizedMessage}")
        }
    }

    private fun createConfiguredRecorder(file: File): MediaRecorder {
        val sources = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        var lastErr: Exception? = null
        for (source in sources) {
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            try {
                mr.setAudioSource(source)
                mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                mr.setAudioEncodingBitRate(96000)
                mr.setAudioSamplingRate(16000)
                mr.setOutputFile(file.absolutePath)
                mr.prepare()
                mr.start()
                return mr
            } catch (e: Exception) {
                lastErr = e
                try { mr.reset() } catch (_: Exception) {}
                try { mr.release() } catch (_: Exception) {}
            }
        }
        throw lastErr ?: IllegalStateException("Unable to open microphone")
    }

    private fun releaseRecorderSafely(mic: MediaRecorder, allowStop: Boolean) {
        val elapsed = SystemClock.elapsedRealtime() - voiceStartedAt
        if (allowStop && elapsed >= 450L) {
            try {
                mic.stop()
                mic.release()
                return
            } catch (_: Exception) {
                // Fall through to reset/release cleanly.
            }
        }
        try { mic.reset() } catch (_: Exception) {}
        try { mic.release() } catch (_: Exception) {}
    }

    private fun restartWakeWindow() {
        val mic = recorder ?: return
        handler.removeCallbacks(voiceMonitor)
        recorder = null
        releaseRecorderSafely(mic, allowStop = false)
        recordingFile?.delete()
        recordingFile = null
        if (wakeOnlyMode) {
            handler.postDelayed({ if (wakeOnlyMode && recorder == null) startFallbackRecorder() }, 100L)
        }
    }

    fun stopRecordingAndProcess(force: Boolean = true) {
        val mic = recorder ?: return
        handler.removeCallbacks(voiceMonitor)
        recorder = null
        callbacks.onAudioLevel(0f)
        val elapsed = SystemClock.elapsedRealtime() - voiceStartedAt
        if (!wakeOnlyMode) playCue(ToneGenerator.TONE_PROP_ACK)

        if (elapsed < 450L) {
            releaseRecorderSafely(mic, allowStop = false)
            recordingFile?.delete()
            recordingFile = null
            callbacks.onListeningStateChanged(false, "Ready")
            if (wakeOnlyMode) callbacks.onWakeIgnored()
            else callbacks.onVoiceError("Recording was too short. Hold or speak a little longer.")
            return
        }

        releaseRecorderSafely(mic, allowStop = true)
        val file = recordingFile ?: return
        recordingFile = null
        if ((!force && !heardVoice) || file.length() < 1200L) {
            file.delete()
            callbacks.onListeningStateChanged(false, if (wakeOnlyMode) "Ready" else "No speech detected — tap to speak")
            if (wakeOnlyMode) callbacks.onWakeIgnored()
            return
        }

        callbacks.onListeningStateChanged(false, "ANALYZING…")
        val key = prefs.getString("api_key", "").orEmpty()
        val history = historyProvider()
        val requireWake = wakeOnlyMode
        audioJob?.cancel()
        audioJob = scope.launch(Dispatchers.IO) {
            try {
                val audioB64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                val appsSummary = AppCatalog.promptSummary(context)
                val plan = GeminiClient.interpretAudio(
                    key = key,
                    audioBase64 = audioB64,
                    installedAppsSummary = appsSummary,
                    history = history,
                    requireWakeWord = requireWake
                )
                withContext(Dispatchers.Main) {
                    if (requireWake && !plan.addressedToZor) {
                        callbacks.onListeningStateChanged(false, "Ready")
                        callbacks.onWakeIgnored()
                    } else {
                        callbacks.onListeningStateChanged(false, "Ready")
                        callbacks.onVoicePlan(plan)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    callbacks.onListeningStateChanged(false, "Ready")
                    if (requireWake) callbacks.onWakeIgnored()
                    else callbacks.onVoiceError("Voice failed: ${e.localizedMessage}")
                }
            } finally {
                file.delete()
            }
        }
    }

    private fun playCue(toneType: Int) {
        if (!prefs.getBoolean("voice_cues", true)) return
        try {
            val tg = tone ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45).also { tone = it }
            tg.startTone(toneType, 80)
        } catch (_: Exception) {}
    }

    fun cancel() {
        wakeOnlyMode = false
        audioJob?.cancel()
        audioJob = null
        handler.removeCallbacks(voiceMonitor)
        callbacks.onAudioLevel(0f)
        try { speech?.cancel() } catch (_: Exception) {}
        recorder?.let { releaseRecorderSafely(it, allowStop = false) }
        recorder = null
        recordingFile?.delete()
        recordingFile = null
        callbacks.onListeningStateChanged(false, "Ready")
    }

    fun destroy() {
        cancel()
        try { speech?.destroy() } catch (_: Exception) {}
        speech = null
        try { tone?.release() } catch (_: Exception) {}
        tone = null
    }
}
