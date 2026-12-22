package com.uday.phoneai.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.uday.phoneai.databinding.ActivitySettingsBinding
import com.uday.phoneai.service.GeminiClient
import com.uday.phoneai.service.PhoneAccessibilityService
import com.uday.phoneai.service.VoiceOutput
import com.uday.phoneai.service.ZorBackgroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private var voiceOutput: VoiceOutput? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        voiceOutput = VoiceOutput(this)

        val prefs = getSharedPreferences("phoneai", MODE_PRIVATE)
        val speech = SpeechRecognizer.isRecognitionAvailable(this)
        val voices = packageManager.queryIntentServices(Intent("android.intent.action.TTS_SERVICE"), 0).isNotEmpty()
        binding.tvVoiceAvailability.text =
            "Phone speech recognition: ${if (speech) "available" else "using fast Gemini voice"}. " +
            "Phone speech output: ${if (voices) "available" else "using cached Gemini voice"}."

        binding.switchCloudText.isChecked = prefs.getBoolean("cloud_text", false)
        fun updateOnlineActions(enabled: Boolean) {
            binding.btnTestApiKey.isEnabled = enabled
            binding.btnPreviewVoice.isEnabled = enabled
        }
        updateOnlineActions(binding.switchCloudText.isChecked)
        binding.switchCloudText.setOnCheckedChangeListener { _, enabled ->
            prefs.edit().putBoolean("cloud_text", enabled).apply()
            updateOnlineActions(enabled)
        }
        binding.etApiKey.setText(prefs.getString("api_key", ""))
        binding.switchSpeakReplies.isChecked = prefs.getBoolean("speak_replies", true)
        binding.switchAutoListen.isChecked = prefs.getBoolean("auto_listen", false)
        binding.switchHandsFree.isChecked = prefs.getBoolean("hands_free_zor", false)
        binding.switchVoiceCues.isChecked = prefs.getBoolean("voice_cues", true)
        binding.switchBubble.isChecked = prefs.getBoolean("show_bubble", true)
        binding.switchAutoListen.text = "Listen again after a spoken reply (while open)"

        val voiceLabels = VoiceOutput.AVAILABLE_VOICES.map { it.second }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, voiceLabels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerVoice.adapter = adapter
        val savedVoice = prefs.getString("voice_name", VoiceOutput.DEFAULT_VOICE) ?: VoiceOutput.DEFAULT_VOICE
        val initialIdx = VoiceOutput.AVAILABLE_VOICES.indexOfFirst { it.first.equals(savedVoice, true) }.coerceAtLeast(0)
        binding.spinnerVoice.setSelection(initialIdx)

        updateCacheLabel()

        binding.btnPreviewVoice.setOnClickListener {
            val selected = selectedVoiceId()
            val key = binding.etApiKey.text.toString().trim()
            if (key.isEmpty()) {
                binding.tvApiStatus.text = "Enter a Gemini API key to preview voices."
                return@setOnClickListener
            }
            prefs.edit().putString("voice_name", selected).apply()
            binding.tvApiStatus.text = "Playing $selected voice…"
            voiceOutput?.speak(
                "Systems online. I am Sorzor, ready for your command.",
                key,
                enabled = true,
                onError = { err -> binding.tvApiStatus.text = "Voice error: $err" }
            ) {
                runOnUiThread {
                    binding.tvApiStatus.text = "Voice $selected works!"
                    updateCacheLabel()
                }
            }
        }

        binding.btnSaveSettings.setOnClickListener {
            prefs.edit()
                .putBoolean("cloud_text", binding.switchCloudText.isChecked)
                .putString("api_key", binding.etApiKey.text.toString().trim())
                .putString("voice_name", selectedVoiceId())
                .putBoolean("speak_replies", binding.switchSpeakReplies.isChecked)
                .putBoolean("auto_listen", binding.switchAutoListen.isChecked)
                .putBoolean("hands_free_zor", binding.switchHandsFree.isChecked)
                .putBoolean("voice_cues", binding.switchVoiceCues.isChecked)
                .putBoolean("show_bubble", binding.switchBubble.isChecked)
                .apply()
            PhoneAccessibilityService.instance?.syncBubble()
            if (!binding.switchHandsFree.isChecked) {
                ZorBackgroundService.stop(this)
            }
            finish()
        }

        binding.btnClearTtsCache.setOnClickListener {
            val clearedKb = (voiceOutput?.clearCache() ?: 0L) / 1024L
            binding.tvApiStatus.text = "Cleared ${clearedKb} KB of cached voice audio."
            updateCacheLabel()
        }

        binding.btnTestApiKey.setOnClickListener { testApiKey() }
        binding.btnEnableAccessibility.setOnClickListener { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        binding.btnEnableNotifications.setOnClickListener { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
        binding.btnSetDefaultAssistant.setOnClickListener { openSettings(Settings.ACTION_VOICE_INPUT_SETTINGS) }
    }

    override fun onDestroy() {
        voiceOutput?.shutdown()
        voiceOutput = null
        super.onDestroy()
    }

    private fun selectedVoiceId(): String {
        val idx = binding.spinnerVoice.selectedItemPosition.coerceIn(0, VoiceOutput.AVAILABLE_VOICES.lastIndex)
        return VoiceOutput.AVAILABLE_VOICES[idx].first
    }

    private fun updateCacheLabel() {
        val kb = voiceOutput?.cacheSizeKb() ?: 0L
        binding.btnClearTtsCache.text = "Clear cached voice audio (${kb} KB used)"
    }

    private fun testApiKey() {
        val key = binding.etApiKey.text.toString().trim()
        if (key.isEmpty()) {
            binding.tvApiStatus.text = "Enter a Gemini API key first."
            return
        }
        binding.tvApiStatus.text = "Testing connection…"
        binding.btnTestApiKey.isEnabled = false
        lifecycleScope.launch(Dispatchers.IO) {
            val result = try {
                val contents = JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Reply OK"))))
                GeminiClient.generateText(key, contents)
                "Gemini connection works. Tap Save Settings."
            } catch (e: Exception) {
                "Connection failed: ${e.localizedMessage}"
            }
            withContext(Dispatchers.Main) {
                binding.tvApiStatus.text = result
                binding.btnTestApiKey.isEnabled = binding.switchCloudText.isChecked
            }
        }
    }

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
