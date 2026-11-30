package com.uday.phoneai.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.uday.phoneai.R
import com.uday.phoneai.databinding.ActivityQuickAssistBinding
import com.uday.phoneai.service.AppCatalog
import com.uday.phoneai.service.CommandExecutor
import com.uday.phoneai.service.VoiceInputHelper
import com.uday.phoneai.service.VoiceOutput
import com.uday.phoneai.service.VoicePlan
import com.uday.phoneai.service.ZorBackgroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Translucent JARVIS Tactical HUD launched from the floating orb over any app. */
class QuickAssistActivity : AppCompatActivity() {
    private lateinit var binding: ActivityQuickAssistBinding
    private lateinit var voiceOutput: VoiceOutput
    private lateinit var voiceInput: VoiceInputHelper
    private lateinit var executor: CommandExecutor
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("phoneai", MODE_PRIVATE) }

    private var active = false
    private var pendingContactCommand: String? = null
    private var pendingCallNumber: String? = null
    private var pendingSms: Pair<String, String>? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else showReply("Microphone permission is needed to listen.")
    }
    private val contactPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pending = pendingContactCommand
        pendingContactCommand = null
        if (granted && pending != null) executor.submitText(pending)
        else showReply("Contact permission is needed to look up names.")
    }
    private val callPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val number = pendingCallNumber
        pendingCallNumber = null
        if (granted && number != null) executor.placeCallNow(number)
        else showReply("Call permission denied.")
    }
    private val smsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val sms = pendingSms
        pendingSms = null
        if (granted && sms != null) executor.sendSmsNow(sms.first, sms.second)
        else showReply("SMS permission denied.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityQuickAssistBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            binding.btnOverlayMic.visibility = if (imeVisible) View.GONE else View.VISIBLE
            ViewCompat.onApplyWindowInsets(v, insets)
        }

        lifecycleScope.launch(Dispatchers.IO) { AppCatalog.warmUp(this@QuickAssistActivity) }
        voiceOutput = VoiceOutput(this)

        executor = CommandExecutor(
            context = this,
            scope = lifecycleScope,
            callbacks = object : CommandExecutor.Callbacks {
                override fun onUserMessage(text: String) {
                    binding.tvOverlayResult.text = "You: $text"
                }

                override fun onStatus(status: String) {
                    binding.tvOverlayStatus.text = status
                    binding.overlayHud.setMode(
                        if (status.contains("SCAN") || status.contains("THINK"))
                            JarvisHudView.Mode.THINKING
                        else JarvisHudView.Mode.IDLE
                    )
                }

                override fun onReply(message: String) {
                    showReply(message)
                }

                override fun onLeaveForegroundForScreenAction() {
                    moveTaskToBack(true)
                }

                override fun onRequestContactsPermission(pendingCommand: String) {
                    pendingContactCommand = pendingCommand
                    contactPermission.launch(Manifest.permission.READ_CONTACTS)
                }

                override fun onConfirmCall(target: String, number: String) {
                    AlertDialog.Builder(this@QuickAssistActivity)
                        .setTitle("Confirm Voice Call")
                        .setMessage("Call $target at $number?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Call") { _, _ ->
                            pendingCallNumber = number
                            if (ContextCompat.checkSelfPermission(this@QuickAssistActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                                pendingCallNumber = null
                                executor.placeCallNow(number)
                            } else {
                                callPermission.launch(Manifest.permission.CALL_PHONE)
                            }
                        }
                        .show()
                }

                override fun onConfirmSms(recipient: String, number: String, body: String) {
                    AlertDialog.Builder(this@QuickAssistActivity)
                        .setTitle("Confirm SMS")
                        .setMessage("To: $recipient ($number)\n\n$body")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Send") { _, _ ->
                            pendingSms = number to body
                            if (ContextCompat.checkSelfPermission(this@QuickAssistActivity, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                                pendingSms = null
                                executor.sendSmsNow(number, body)
                            } else {
                                smsPermission.launch(Manifest.permission.SEND_SMS)
                            }
                        }
                        .show()
                }
            }
        )

        voiceInput = VoiceInputHelper(
            context = this,
            scope = lifecycleScope,
            callbacks = object : VoiceInputHelper.Callbacks {
                override fun onListeningStateChanged(listening: Boolean, status: String) {
                    binding.tvOverlayStatus.text = status
                    binding.overlayHud.setMode(
                        when {
                            listening -> JarvisHudView.Mode.LISTENING
                            status.contains("ANALYZ") -> JarvisHudView.Mode.THINKING
                            else -> JarvisHudView.Mode.IDLE
                        }
                    )
                    binding.btnOverlayMic.text = if (listening && voiceInput.isRecording) "STOP & TRANSMIT" else getString(R.string.tap_to_speak)
                }

                override fun onAudioLevel(level: Float) {
                    binding.overlayHud.setAudioLevel(level)
                }

                override fun onTranscript(text: String) {
                    executor.submitText(text)
                }

                override fun onVoicePlan(plan: VoicePlan) {
                    executor.executeVoicePlan(plan)
                }

                override fun onVoiceError(message: String) {
                    showReply(message)
                }
            }
        )

        binding.overlayBackdrop.setOnClickListener { finish() }
        binding.btnCloseOverlay.setOnClickListener { finish() }
        binding.btnExpandMain.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            finish()
        }
        binding.overlayHud.setOnClickListener { startListening() }
        binding.btnOverlayMic.setOnClickListener { startListening() }
        binding.btnOverlayGo.setOnClickListener { submitTyped() }
        binding.etOverlayCommand.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) {
                submitTyped()
                true
            } else {
                false
            }
        }

        binding.btnHudScan.setOnClickListener { runHudAction("describe screen") }
        binding.btnHudHome.setOnClickListener { runHudAction("go home") }
        binding.btnHudBack.setOnClickListener { runHudAction("go back") }
        binding.btnHudSwipe.setOnClickListener { runHudAction("scroll down") }
        binding.btnHudShot.setOnClickListener { runHudAction("take screenshot") }
    }

    override fun onResume() {
        super.onResume()
        active = true
        ZorBackgroundService.pauseForForegroundUi(this)
        if (intent.getBooleanExtra("start_listening", false)) {
            intent.removeExtra("start_listening")
            handler.postDelayed({ if (active) startListening() }, 220)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (active && intent.getBooleanExtra("start_listening", false)) {
            intent.removeExtra("start_listening")
            handler.postDelayed({ if (active) startListening() }, 220)
        }
    }

    override fun onPause() {
        active = false
        voiceInput.cancel()
        ZorBackgroundService.resumeAfterForegroundUi(this)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        executor.cleanup()
        voiceInput.destroy()
        voiceOutput.shutdown()
        super.onDestroy()
    }

    private fun runHudAction(command: String) {
        voiceOutput.stop()
        executor.submitText(command)
    }

    private fun submitTyped() {
        val text = binding.etOverlayCommand.text.toString().trim()
        if (text.isEmpty()) return
        binding.etOverlayCommand.text?.clear()
        voiceOutput.stop()
        executor.submitText(text)
    }

    private fun startListening() {
        if (!active) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        voiceOutput.stop()
        voiceInput.start(executor.historySnapshot())
    }

    private fun showReply(message: String) {
        binding.tvOverlayResult.text = message
        val speakEnabled = prefs.getBoolean("speak_replies", true)
        val key = prefs.getString("api_key", "").orEmpty()
        if (speakEnabled && key.isNotBlank()) {
            binding.overlayHud.setMode(JarvisHudView.Mode.SPEAKING)
            binding.tvOverlayStatus.text = "SPEAKING"
        } else {
            binding.overlayHud.setMode(JarvisHudView.Mode.IDLE)
            binding.tvOverlayStatus.text = "STANDBY"
        }
        voiceOutput.speak(
            message,
            key,
            enabled = speakEnabled,
            onError = {
                binding.overlayHud.setMode(JarvisHudView.Mode.IDLE)
                binding.tvOverlayStatus.text = "STANDBY (VOICE LIMIT)"
            }
        ) {
            binding.overlayHud.setMode(JarvisHudView.Mode.IDLE)
            binding.tvOverlayStatus.text = "STANDBY"
            val autoListen = prefs.getBoolean("auto_listen", false)
            if (autoListen && active && !message.startsWith("Voice failed:") && !message.startsWith("AI request failed:")) {
                handler.postDelayed({ if (active) startListening() }, 350)
            }
        }
    }
}
