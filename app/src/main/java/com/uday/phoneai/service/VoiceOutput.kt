package com.uday.phoneai.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/** Unified fast speech output using local Android TTS or cached Gemini TTS audio. */
class VoiceOutput(context: Context) : TextToSpeech.OnInitListener {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cacheDir = File(appContext.cacheDir, "tts_cache").apply { mkdirs() }
    private var tts: TextToSpeech? = null
    @Volatile var localTtsReady = false
        private set
    @Volatile var isSpeaking = false
        private set
    @Volatile private var activeTrack: AudioTrack? = null
    private var speechJob: Job? = null
    private var onCompleteCallback: (() -> Unit)? = null

    private val prefs by lazy { appContext.getSharedPreferences("phoneai", Context.MODE_PRIVATE) }

    companion object {
        const val DEFAULT_VOICE = "Charon"
        private val TTS_MODELS = listOf("gemini-3.8-flash-lite-tts", "gemini-2.5-flash-preview-tts")
        val AVAILABLE_VOICES = listOf(
            "Charon" to "Charon — Smooth & Calm (Jarvis style)",
            "Zephyr" to "Zephyr — Bright & Natural",
            "Aoede" to "Aoede — Warm & Clear",
            "Orus" to "Orus — Deep & Steady",
            "Fenrir" to "Fenrir — Crisp & Energetic",
            "Puck" to "Puck — Friendly & Light",
            "Kore" to "Kore — Classic"
        )
    }

    init {
        tts = TextToSpeech(appContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            localTtsReady = (tts?.setLanguage(Locale.getDefault()) ?: -1) >= TextToSpeech.LANG_AVAILABLE
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { isSpeaking = true }
                override fun onDone(utteranceId: String?) {
                    isSpeaking = false
                    onCompleteCallback?.invoke()
                }
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onError(utteranceId: String?) { isSpeaking = false }
            })
        }
    }

    fun speak(
        message: String,
        apiKey: String,
        enabled: Boolean = true,
        onError: ((String) -> Unit)? = null,
        onDone: (() -> Unit)? = null
    ) {
        stop()
        if (!enabled || message.isBlank()) {
            onDone?.invoke()
            return
        }
        onCompleteCallback = onDone
        if (localTtsReady) {
            tts?.speak(message.take(3500), TextToSpeech.QUEUE_FLUSH, null, "reply")
            return
        }
        val clean = message.take(450).trim()
        if (apiKey.isBlank()) {
            onCompleteCallback = null
            onDone?.invoke()
            return
        }
        val voiceName = prefs.getString("voice_name", DEFAULT_VOICE).orEmpty().ifBlank { DEFAULT_VOICE }
        isSpeaking = true
        speechJob = scope.launch {
            try {
                val (pcm, rate) = loadCached(voiceName, clean)
                    ?: try {
                        fetchAndCache(voiceName, clean, apiKey)
                    } catch (fetchErr: Exception) {
                        loadCached("Kore", clean) ?: throw fetchErr
                    }
                playPcm(pcm, rate)
                isSpeaking = false
                withContext(Dispatchers.Main) { onDone?.invoke() }
            } catch (e: Exception) {
                isSpeaking = false
                android.util.Log.e("SorzorTTS", "Voice '$voiceName' failed: ${e.message}", e)
                withContext(Dispatchers.Main) { onError?.invoke(e.message ?: "Speech failed") }
            }
        }
    }

    fun stop() {
        isSpeaking = false
        onCompleteCallback = null
        speechJob?.cancel()
        speechJob = null
        if (localTtsReady) {
            try { tts?.stop() } catch (_: Exception) {}
        }
        activeTrack?.let { track ->
            try { track.stop() } catch (_: Exception) {}
            try { track.release() } catch (_: Exception) {}
        }
        activeTrack = null
    }

    fun clearCache(): Long {
        val files = cacheDir.listFiles().orEmpty()
        val bytes = files.sumOf { it.length() }
        files.forEach { it.delete() }
        return bytes
    }

    fun cacheSizeKb(): Long =
        (cacheDir.listFiles()?.sumOf { it.length() } ?: 0L) / 1024L

    fun shutdown() {
        stop()
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
    }

    private fun cacheFiles(voiceName: String, text: String): Pair<File, File> {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$voiceName|$text".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        return File(cacheDir, "$digest.pcm") to File(cacheDir, "$digest.rate")
    }

    private fun loadCached(voiceName: String, text: String): Pair<ByteArray, Int>? {
        val (pcmFile, rateFile) = cacheFiles(voiceName, text)
        if (!pcmFile.exists() || !rateFile.exists()) return null
        val rate = rateFile.readText().trim().toIntOrNull() ?: 24000
        return pcmFile.readBytes() to rate
    }

    private fun fetchAndCache(voiceName: String, text: String, apiKey: String): Pair<ByteArray, Int> {
        val config = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put(
                        "prebuiltVoiceConfig",
                        JSONObject().put("voiceName", voiceName)
                    )
                )
            )
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))))
            .put("generationConfig", config)
            .toString()
            .toByteArray(Charsets.UTF_8)

        var lastError = "No TTS model responded."
        for (model in TTS_MODELS) {
            val connection = (URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", apiKey)
                connectTimeout = 10000
                readTimeout = 25000
                doOutput = true
            }
            try {
                connection.outputStream.use { it.write(payload) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val raw = stream.bufferedReader().use { it.readText() }
                if (code !in 200..299) {
                    val msg = try { JSONObject(raw).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                    lastError = "HTTP $code: ${msg ?: raw.take(150)}"
                    if (code in listOf(404, 429, 500, 502, 503, 504)) continue
                    throw IllegalStateException(lastError)
                }
                val response = JSONObject(raw)
                val parts = response.getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts")
                val inline = (0 until parts.length()).mapNotNull { parts.getJSONObject(it).optJSONObject("inlineData") }
                    .firstOrNull() ?: throw IllegalStateException("No audio returned")
                val pcm = Base64.decode(inline.getString("data"), Base64.DEFAULT)
                val rate = Regex("rate=(\\d+)").find(inline.optString("mimeType"))?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                if (pcm.isNotEmpty() && pcm.size < 2_500_000) {
                    trimCacheIfNeeded()
                    val (pcmFile, rateFile) = cacheFiles(voiceName, text)
                    pcmFile.writeBytes(pcm)
                    rateFile.writeText(rate.toString())
                }
                return pcm to rate
            } catch (e: java.io.IOException) {
                lastError = e.localizedMessage ?: "Network error"
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException(lastError)
    }

    private fun trimCacheIfNeeded() {
        val files = cacheDir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= 12 * 1024 * 1024) break
            total -= file.length()
            file.delete()
        }
    }

    private suspend fun playPcm(pcm: ByteArray, rate: Int) {
        if (pcm.isEmpty()) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size)
            .build()
        activeTrack = track
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            val durationMs = (pcm.size * 1000L / (rate * 2)).coerceAtMost(60000L) + 150
            delay(durationMs)
        } finally {
            if (activeTrack === track) activeTrack = null
            try { track.stop() } catch (_: Exception) {}
            try { track.release() } catch (_: Exception) {}
        }
    }
}
