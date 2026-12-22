package com.uday.phoneai.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.uday.phoneai.R
import com.uday.phoneai.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Persistent foreground microphone service that listens for "Hey Zor" across all apps
 * and executes commands and multi-step ScreenTaskAgent tasks in the background.
 */
class ZorBackgroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("phoneai", MODE_PRIVATE) }

    private lateinit var voiceOutput: VoiceOutput
    private lateinit var voiceInput: VoiceInputHelper
    private lateinit var executor: CommandExecutor

    @Volatile private var pausedForUi = false
    @Volatile private var taskBusy = false

    companion object {
        private const val CHANNEL_ID = "zor_bg_channel"
        private const val NOTIF_ID = 4041
        private const val ACTION_STOP = "com.uday.phoneai.ACTION_STOP_BG"
        private const val ACTION_PAUSE_UI = "com.uday.phoneai.ACTION_PAUSE_UI"
        private const val ACTION_RESUME_UI = "com.uday.phoneai.ACTION_RESUME_UI"

        @Volatile var isRunning = false
            private set

        fun start(context: Context) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return
            }
            val intent = Intent(context, ZorBackgroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ZorBackgroundService::class.java))
        }

        fun pauseForForegroundUi(context: Context) {
            if (!isRunning) return
            context.startService(Intent(context, ZorBackgroundService::class.java).setAction(ACTION_PAUSE_UI))
        }

        fun resumeAfterForegroundUi(context: Context) {
            val enabled = context.getSharedPreferences("phoneai", MODE_PRIVATE).getBoolean("hands_free_zor", false)
            if (!enabled) return
            if (isRunning) {
                context.startService(Intent(context, ZorBackgroundService::class.java).setAction(ACTION_RESUME_UI))
            } else {
                start(context)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        serviceScope.launch(Dispatchers.IO) { AppCatalog.warmUp(this@ZorBackgroundService) }
        voiceOutput = VoiceOutput(this)

        executor = CommandExecutor(
            context = this,
            scope = serviceScope,
            callbacks = object : CommandExecutor.Callbacks {
                override fun onUserMessage(text: String) {
                    PhoneAccessibilityService.instance?.showTaskBanner("Zor: \"$text\"") {
                        executor.cleanup()
                        taskBusy = false
                        scheduleRearm(300L)
                    }
                }

                override fun onStatus(status: String) {
                    updateNotification("Zor: $status")
                }

                override fun onReply(message: String) {
                    taskBusy = false
                    updateNotification(message.take(90))
                    PhoneAccessibilityService.instance?.showTaskBanner("Zor: ${message.take(70)}")
                    PhoneAccessibilityService.instance?.hideTaskBanner(delayMs = 2400L)
                    val speakEnabled = prefs.getBoolean("speak_replies", true)
                    val key = "" // Replies use local speech only.
                    voiceOutput.speak(
                        message,
                        key,
                        enabled = speakEnabled,
                        onError = { scheduleRearm(450L) }
                    ) {
                        scheduleRearm(450L)
                    }
                    if (!speakEnabled || key.isBlank()) {
                        scheduleRearm(450L)
                    }
                }

                override fun onLeaveForegroundForScreenAction() {
                    // Already running in background over the target app.
                }

                override fun onRequestContactsPermission(pendingCommand: String) {
                    openMainPrompt()
                }

                override fun onConfirmCall(target: String, number: String) {
                    startActivity(
                        Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:${android.net.Uri.encode(number)}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    onReply("Dialer opened for $target.")
                }

                override fun onConfirmSms(recipient: String, number: String, body: String) {
                    val intent = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:${android.net.Uri.encode(number)}"))
                        .putExtra("sms_body", body)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    onReply("Message draft opened for $recipient.")
                }
            }
        )

        voiceInput = VoiceInputHelper(
            context = this,
            scope = serviceScope,
            callbacks = object : VoiceInputHelper.Callbacks {
                override fun onListeningStateChanged(listening: Boolean, status: String) {
                    PhoneAccessibilityService.instance?.setOrbListening(listening)
                }

                override fun onAudioLevel(level: Float) {}

                override fun onTranscript(text: String) {
                    taskBusy = true
                    executor.submitText(text)
                }

                override fun onVoicePlan(plan: VoicePlan) {
                    taskBusy = true
                    executor.executeVoicePlan(plan)
                }

                override fun onVoiceError(message: String) {
                    if (message.startsWith("Offline speech unavailable")) {
                        stopSelf()
                        return
                    }
                    taskBusy = false
                    scheduleRearm(600L)
                }

                override fun onWakeIgnored() {
                    taskBusy = false
                    scheduleRearm(180L)
                }
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.edit().putBoolean("hands_free_zor", false).apply()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_UI -> {
                pausedForUi = true
                handler.removeCallbacksAndMessages(null)
                voiceInput.cancel()
                voiceOutput.stop()
                PhoneAccessibilityService.instance?.setOrbListening(false)
                return START_STICKY
            }
            ACTION_RESUME_UI -> {
                pausedForUi = false
                scheduleRearm(250L)
                return START_STICKY
            }
        }

        val notification = buildNotification("Listening in background — say \"Hey Zor…\"")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        pausedForUi = false
        scheduleRearm(200L)
        return START_STICKY
    }

    private fun scheduleRearm(delayMs: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (!isRunning || pausedForUi || taskBusy || voiceOutput.isSpeaking) return@postDelayed
            if (!prefs.getBoolean("hands_free_zor", false)) {
                stopSelf()
                return@postDelayed
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                stopSelf()
                return@postDelayed
            }
            voiceInput.start(wakeOnly = true)
        }, delayMs)
    }

    private fun openMainPrompt() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Sorzor Background Voice",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps Zor listening for voice commands across all apps."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(content: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIF_ID, buildNotification(content))
    }

    private fun buildNotification(content: String): Notification {
        val openPending = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this,
            2,
            Intent(this, ZorBackgroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sorzor_notif)
            .setContentTitle("Sorzor Active")
            .setContentText(content)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        PhoneAccessibilityService.instance?.setOrbListening(false)
        executor.cleanup()
        voiceInput.destroy()
        voiceOutput.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
