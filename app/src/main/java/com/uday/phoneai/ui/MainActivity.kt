package com.uday.phoneai.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.uday.phoneai.R
import com.uday.phoneai.databinding.ActivityMainBinding
import com.uday.phoneai.service.AppCatalog
import com.uday.phoneai.service.CommandExecutor
import com.uday.phoneai.service.PhoneAccessibilityService
import com.uday.phoneai.service.VoiceInputHelper
import com.uday.phoneai.service.VoiceOutput
import com.uday.phoneai.service.VoicePlan
import com.uday.phoneai.service.ZorBackgroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var voiceOutput: VoiceOutput
    private lateinit var voiceInput: VoiceInputHelper
    private lateinit var executor: CommandExecutor
    private val chatAdapter = ChatAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("phoneai", MODE_PRIVATE) }

    private var active = false
    private var torchOn = false
    private var pendingContactCommand: String? = null
    private var pendingCallNumber: String? = null
    private var pendingSms: Pair<String, String>? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else reply("Microphone permission is needed to listen.")
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }
    private val contactPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pending = pendingContactCommand
        pendingContactCommand = null
        if (granted && pending != null) executor.submitText(pending)
        else reply("Contact permission is needed to look up names. You can use a phone number instead.")
    }
    private val callPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val number = pendingCallNumber
        pendingCallNumber = null
        if (granted && number != null) executor.placeCallNow(number) else reply("Call permission denied.")
    }
    private val smsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val message = pendingSms
        pendingSms = null
        if (granted && message != null) executor.sendSmsNow(message.first, message.second) else reply("SMS permission denied.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.rvChat.adapter = chatAdapter
        seedWelcomeCard()

        var wasKeyboardOpen = false
        binding.root.viewTreeObserver.addOnGlobalLayoutListener {
            val imeOpen = binding.root.height in 1 until (resources.displayMetrics.heightPixels * 0.72f).toInt()
            if (imeOpen != wasKeyboardOpen) {
                wasKeyboardOpen = imeOpen
                val vis = if (imeOpen) View.GONE else View.VISIBLE
                binding.jarvisHud.visibility = vis
                binding.quickChipsScroll.visibility = vis
                binding.btnMic.visibility = vis
                if (imeOpen && chatAdapter.itemCount > 0) {
                    binding.rvChat.post { binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1) }
                }
            }
        }

        lifecycleScope.launch(Dispatchers.IO) { AppCatalog.warmUp(this@MainActivity) }
        voiceOutput = VoiceOutput(this)

        executor = CommandExecutor(
            context = this,
            scope = lifecycleScope,
            callbacks = object : CommandExecutor.Callbacks {
                override fun onUserMessage(text: String) {
                    appendBubble(isUser = true, text = text)
                }

                override fun onStatus(status: String) {
                    binding.tvStatusBar.text = status
                    binding.jarvisHud.setMode(
                        if (status.contains("SCAN") || status.contains("THINK") || status.contains("ROOT"))
                            JarvisHudView.Mode.THINKING
                        else JarvisHudView.Mode.IDLE
                    )
                }

                override fun onReply(message: String) {
                    reply(message)
                }

                override fun onLeaveForegroundForScreenAction() {
                    moveTaskToBack(true)
                }

                override fun onRequestContactsPermission(pendingCommand: String) {
                    pendingContactCommand = pendingCommand
                    contactPermission.launch(Manifest.permission.READ_CONTACTS)
                }

                override fun onConfirmCall(target: String, number: String) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Confirm Voice Call")
                        .setMessage("Call $target at $number?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Call") { _, _ ->
                            pendingCallNumber = number
                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                                pendingCallNumber = null
                                executor.placeCallNow(number)
                            } else {
                                callPermission.launch(Manifest.permission.CALL_PHONE)
                            }
                        }
                        .show()
                }

                override fun onConfirmSms(recipient: String, number: String, body: String) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Confirm SMS")
                        .setMessage("To: $recipient ($number)\n\n$body")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Send") { _, _ ->
                            pendingSms = number to body
                            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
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
                    binding.tvStatusBar.text = status
                    binding.jarvisHud.setMode(
                        when {
                            listening -> JarvisHudView.Mode.LISTENING
                            status.contains("ANALYZ") -> JarvisHudView.Mode.THINKING
                            else -> JarvisHudView.Mode.IDLE
                        }
                    )
                    binding.btnMic.text = if (listening && voiceInput.isRecording) "STOP & SEND" else getString(R.string.tap_to_speak)
                }

                override fun onAudioLevel(level: Float) {
                    binding.jarvisHud.setAudioLevel(level)
                }

                override fun onTranscript(text: String) {
                    executor.submitText(text)
                }

                override fun onVoicePlan(plan: VoicePlan) {
                    executor.executeVoicePlan(plan)
                }

                override fun onVoiceError(message: String) {
                    reply(message)
                }

                override fun onWakeIgnored() {
                    binding.jarvisHud.setMode(JarvisHudView.Mode.IDLE)
                    if (active && !voiceOutput.isSpeaking && prefs.getBoolean("hands_free_zor", false)) {
                        handler.postDelayed({ if (active && !voiceOutput.isSpeaking) startWakeListening() }, 250)
                    }
                }
            }
        )

        binding.btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.btnClearChat.setOnClickListener {
            voiceOutput.stop()
            binding.jarvisHud.setMode(JarvisHudView.Mode.IDLE)
            chatAdapter.resetWith(
                listOf(
                    ChatEntry(
                        isUser = false,
                        text = "Log cleared. Tap the core or say \"Hey Zor\" whenever you're ready.",
                        timeLabel = nowTime()
                    )
                )
            )
        }
        binding.jarvisHud.setOnClickListener { startListening() }
        binding.btnMic.setOnClickListener { startListening() }
        binding.btnSend.setOnClickListener { submitTyped() }
        binding.etCommand.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) {
                submitTyped()
                true
            } else {
                false
            }
        }

        binding.chipHandsFree.setOnClickListener {
            val next = !prefs.getBoolean("hands_free_zor", false)
            prefs.edit().putBoolean("hands_free_zor", next).apply()
            updateHandsFreeChip()
            if (next) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                startWakeListening()
            } else {
                voiceInput.cancel()
                ZorBackgroundService.stop(this)
            }
        }
        binding.chipScanScreen.setOnClickListener { runChip("describe screen") }
        binding.chipReadScreen.setOnClickListener { runChip("read screen") }
        binding.chipNotifications.setOnClickListener { runChip("read notifications") }
        binding.chipFlashlight.setOnClickListener {
            torchOn = !torchOn
            runChip(if (torchOn) "flashlight on" else "flashlight off")
        }
        binding.chipBattery.setOnClickListener { runChip("battery") }
        binding.chipCheckRoot.setOnClickListener { runChip("check root") }
    }

    private fun seedWelcomeCard() {
        chatAdapter.resetWith(
            listOf(
                ChatEntry(
                    isUser = false,
                    text = "Systems online. Say \"Hey Zor\" or tap the core:\n" +
                        "• Open apps & complete multi-step tasks on screen\n" +
                        "• Scan UI, swipe, call, message, torch, or ask anything",
                    timeLabel = nowTime()
                )
            )
        )
    }

    override fun onResume() {
        super.onResume()
        active = true
        ZorBackgroundService.pauseForForegroundUi(this)
        updateHandsFreeChip()
        refreshTelemetry()
        handler.postDelayed({
            refreshTelemetry()
            launchVoiceIfRequested()
            if (active && !voiceInput.isRecording && prefs.getBoolean("hands_free_zor", false)) {
                startWakeListening()
            }
        }, 280)
        handler.postDelayed({ if (active) refreshTelemetry() }, 900)
    }

    private fun updateHandsFreeChip() {
        val on = prefs.getBoolean("hands_free_zor", false)
        binding.chipHandsFree.text = if (on) "Zor Wake: On" else "Zor Wake: Off"
        binding.chipHandsFree.setBackgroundResource(if (on) R.drawable.jarvis_chip_active_bg else R.drawable.jarvis_chip_bg)
        binding.chipHandsFree.setTextColor(
            ContextCompat.getColor(this, if (on) R.color.accent_listening else R.color.accent_primary)
        )
    }

    private fun startWakeListening() {
        if (!active || voiceOutput.isSpeaking || !prefs.getBoolean("hands_free_zor", false)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        voiceInput.start(executor.historySnapshot(), wakeOnly = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (active) handler.postDelayed({ launchVoiceIfRequested() }, 200)
    }

    override fun onPause() {
        active = false
        voiceInput.cancel()
        if (!executor.isTaskRunning) {
            ZorBackgroundService.resumeAfterForegroundUi(this)
        }
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        executor.cleanup()
        voiceInput.destroy()
        voiceOutput.shutdown()
        super.onDestroy()
    }

    private fun refreshTelemetry() {
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val linked = PhoneAccessibilityService.instance != null
        binding.tvTimeChip.text = nowTime()
        binding.tvPowerChip.text = "PWR ${if (pct in 0..100) "$pct%" else "--"}"
        binding.tvScreenChip.text = if (linked) "● SCREEN LINKED" else "○ SCREEN OFFLINE"
        binding.tvScreenChip.setTextColor(
            ContextCompat.getColor(this, if (linked) R.color.status_ok else R.color.status_warn)
        )
        if (!voiceInput.isRecording) {
            binding.tvStatusBar.text = if (!linked) {
                "Enable Whole-Screen Control in Config to tap & scan other apps"
            } else {
                "Ready • Tap core or say \"Hey Zor\""
            }
        }
    }

    private fun nowTime(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    private fun launchVoiceIfRequested() {
        if (!active || !intent.getBooleanExtra("start_listening", false)) return
        intent.removeExtra("start_listening")
        startListening()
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

    private fun submitTyped() {
        val text = binding.etCommand.text.toString().trim()
        if (text.isEmpty()) return
        binding.etCommand.text?.clear()
        binding.etCommand.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
            ?.hideSoftInputFromWindow(binding.etCommand.windowToken, 0)
        voiceOutput.stop()
        executor.submitText(text)
    }

    private fun runChip(command: String) {
        voiceOutput.stop()
        executor.submitText(command)
    }

    private fun appendBubble(isUser: Boolean, text: String) {
        chatAdapter.add(ChatEntry(isUser = isUser, text = text, timeLabel = nowTime()))
        binding.rvChat.post {
            binding.rvChat.scrollToPosition((chatAdapter.itemCount - 1).coerceAtLeast(0))
        }
    }

    private fun reply(message: String) {
        appendBubble(isUser = false, text = message)
        val speakEnabled = prefs.getBoolean("speak_replies", true)
        val key = prefs.getString("api_key", "").orEmpty()
        if (speakEnabled && key.isNotBlank()) {
            binding.jarvisHud.setMode(JarvisHudView.Mode.SPEAKING)
            binding.tvStatusBar.text = "Speaking…"
        } else {
            binding.jarvisHud.setMode(JarvisHudView.Mode.IDLE)
            binding.tvStatusBar.text = "Ready"
        }
        voiceOutput.speak(
            message,
            key,
            enabled = speakEnabled,
            onError = {
                binding.jarvisHud.setMode(JarvisHudView.Mode.IDLE)
                binding.tvStatusBar.text = "Ready (voice quota limit)"
                resumeAfterReply(message)
            }
        ) {
            binding.jarvisHud.setMode(JarvisHudView.Mode.IDLE)
            binding.tvStatusBar.text = "Ready"
            resumeAfterReply(message)
        }
    }

    private fun resumeAfterReply(message: String) {
        if (message.startsWith("Voice failed:") || message.startsWith("AI request failed:")) return
        val autoListen = prefs.getBoolean("auto_listen", false)
        val handsFree = prefs.getBoolean("hands_free_zor", false)
        if (!active) {
            if (handsFree) ZorBackgroundService.resumeAfterForegroundUi(this)
            return
        }
        when {
            autoListen -> handler.postDelayed({ if (active) startListening() }, 350)
            handsFree -> handler.postDelayed({ if (active) startWakeListening() }, 350)
        }
    }
}
