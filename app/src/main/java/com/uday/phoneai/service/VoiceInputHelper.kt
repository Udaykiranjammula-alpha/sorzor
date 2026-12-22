package com.uday.phoneai.service

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import java.util.Locale

/** On-device speech only. Never send audio to the text provider. */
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

    private val prefs by lazy { context.getSharedPreferences("phoneai", Context.MODE_PRIVATE) }
    private var speech: SpeechRecognizer? = null
    private var tone: ToneGenerator? = null
    private var generation = 0
    var isRecording = false
        private set

    fun start(wakeOnly: Boolean = false) {
        if (isRecording) {
            if (!wakeOnly) speech?.stopListening()
            return
        }
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            callbacks.onVoiceError("Offline speech unavailable. Install an on-device speech service or type a command.")
            return
        }
        val current = ++generation
        if (!wakeOnly) playCue(ToneGenerator.TONE_PROP_BEEP)
        speech?.destroy()
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        speech = recognizer
        isRecording = true
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (current == generation) callbacks.onListeningStateChanged(true, "Listening on device")
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(db: Float) {
                if (current == generation) callbacks.onAudioLevel(((db + 2f) / 12f).coerceIn(0f, 1f))
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                if (current != generation) return
                cancel()
                if (wakeOnly) callbacks.onWakeIgnored()
                else callbacks.onVoiceError("Offline speech error $error. Check the installed language or type a command.")
            }
            override fun onResults(results: Bundle?) {
                if (current != generation) return
                val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                cancel()
                val wake = Regex("""^hey\s+zor[,!.?\s]+""", RegexOption.IGNORE_CASE)
                if (wakeOnly && !wake.containsMatchIn(words)) return callbacks.onWakeIgnored()
                val command = if (wakeOnly) words.replaceFirst(wake, "").trim() else words
                if (command.isNotBlank()) callbacks.onTranscript(command)
                else if (wakeOnly) callbacks.onWakeIgnored()
                else callbacks.onVoiceError("No command detected.")
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        })
    }

    private fun playCue(toneType: Int) {
        if (!prefs.getBoolean("voice_cues", true)) return
        try {
            val tg = tone ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45).also { tone = it }
            tg.startTone(toneType, 80)
        } catch (_: Exception) {}
    }

    fun cancel() {
        generation++
        isRecording = false
        speech?.cancel()
        callbacks.onAudioLevel(0f)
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
