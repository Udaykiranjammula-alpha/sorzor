package com.uday.phoneai.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Unified command router: instant offline actions + autonomous multi-step ScreenTaskAgent. */
class CommandExecutor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onUserMessage(text: String)
        fun onStatus(status: String)
        fun onReply(message: String)
        fun onLeaveForegroundForScreenAction()
        fun onRequestContactsPermission(pendingCommand: String)
        fun onConfirmCall(target: String, number: String)
        fun onConfirmSms(recipient: String, number: String, body: String)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val conversation = ArrayDeque<Pair<String, String>>()
    private val prefs by lazy { context.getSharedPreferences("phoneai", Context.MODE_PRIVATE) }
    private val taskAgent = ScreenTaskAgent(context, scope)
    val isTaskRunning: Boolean
        get() = taskAgent.isRunning
    var lastReply: String = ""
        private set

    fun historySnapshot(): List<Pair<String, String>> = conversation.toList()

    fun submitText(raw: String) {
        val stripped = raw.trim()
            .replace(Regex("^(?:hey|ok|okay|hi|yo)?\\s*(?:zor|sorzor|jarvis)\\b[,:\\s-]*", RegexOption.IGNORE_CASE), "")
            .trim()
        val command = stripped.trimEnd('.', '!', '?', '。', '！', '？').trim()
        if (command.isEmpty()) {
            if (raw.trim().isNotEmpty()) finish("Yes? I am listening.")
            return
        }
        callbacks.onUserMessage(raw.trim())

        val lower = command.lowercase(Locale.ROOT).trimEnd('.', '!', '?')
            .replace("turn on the flashlight", "turn on flashlight")
            .replace("turn off the flashlight", "turn off flashlight")
        // Multi-step or in-app tasks go straight to the autonomous live-screen task agent.
        if (looksLikeMultiStepTask(lower)) {
            runAutonomousTask(command)
            return
        }

        when {
            lower == "open camera" -> finish(DeviceController.openCamera(context))
            lower == "battery" || lower == "battery level" || lower == "how much battery" ->
                finish(DeviceController.batteryStatus(context))
            lower == "time" || lower == "what time is it" || lower == "current time" ->
                finish(DeviceController.currentTime())
            lower == "date" || lower == "what is the date" || lower == "today's date" ->
                finish(DeviceController.currentDate())
            lower == "flashlight on" || lower == "turn on flashlight" || lower == "torch on" || lower == "turn on torch" ->
                finish(DeviceController.setFlashlight(context, true))
            lower == "flashlight off" || lower == "turn off flashlight" || lower == "torch off" || lower == "turn off torch" ->
                finish(DeviceController.setFlashlight(context, false))
            lower == "volume up" -> finish(DeviceController.adjustVolume(context, AudioManager.ADJUST_RAISE))
            lower == "volume down" || lower == "lower the volume" -> finish(DeviceController.adjustVolume(context, AudioManager.ADJUST_LOWER))
            lower == "mute" || lower == "mute volume" -> finish(DeviceController.adjustVolume(context, AudioManager.ADJUST_MUTE))
            lower == "unmute" || lower == "unmute volume" -> finish(DeviceController.adjustVolume(context, AudioManager.ADJUST_UNMUTE))
            lower == "silent mode" || lower == "set silent" -> finish(DeviceController.setRingerMode(context, AudioManager.RINGER_MODE_SILENT, "silent"))
            lower == "vibrate mode" || lower == "set vibrate" -> finish(DeviceController.setRingerMode(context, AudioManager.RINGER_MODE_VIBRATE, "vibrate"))
            lower == "ring mode" || lower == "normal mode" -> finish(DeviceController.setRingerMode(context, AudioManager.RINGER_MODE_NORMAL, "ring"))
            lower == "play music" || lower == "pause music" || lower == "play pause" ->
                finish(DeviceController.mediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "Playback toggled."))
            lower == "next song" || lower == "next track" ->
                finish(DeviceController.mediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT, "Skipped to next track."))
            lower == "previous song" || lower == "previous track" ->
                finish(DeviceController.mediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Went to previous track."))
            lower == "go home" || lower == "home" -> navigation(PhoneAccessibilityService.HOME, "Going home.")
            lower == "go back" || lower == "back" -> navigation(PhoneAccessibilityService.BACK, "Going back.")
            lower == "recent apps" || lower == "recents" || lower == "open recents" ->
                navigation(PhoneAccessibilityService.RECENTS, "Opening recent apps.")
            lower == "open notifications" || lower == "notification shade" || lower == "pull down notifications" ->
                navigation(PhoneAccessibilityService.NOTIFICATIONS, "Opening notifications.")
            lower == "quick settings" || lower == "open quick settings" ->
                navigation(PhoneAccessibilityService.QUICK_SETTINGS, "Opening quick settings.")
            lower == "take screenshot" || lower == "screenshot" -> {
                onPreviousScreen {
                    val ok = PhoneAccessibilityService.instance?.takeScreenshotAction() == true
                    finish(if (ok) "Screenshot captured." else "Screenshot requires screen access on Android 9+.")
                }
            }
            lower == "screen off" || lower == "lock screen" -> {
                if (PhoneAccessibilityService.instance?.lockScreenAction() == true) {
                    finish("Screen locked.")
                } else {
                    rootAction(RootController.Action.SCREEN_OFF)
                }
            }
            lower == "read screen" -> onPreviousScreen {
                finish(PhoneAccessibilityService.instance?.readScreen() ?: "Enable screen access in Setup first.")
            }
            lower == "what's on my screen" || lower == "describe screen" || lower == "describe my screen" || lower == "scan screen" ->
                runAutonomousTask(command)
            lower.startsWith("swipe ") -> {
                val dir = lower.removePrefix("swipe ").trim()
                onPreviousScreen {
                    val ok = PhoneAccessibilityService.instance?.swipeDirection(dir) == true
                    finish(if (ok) "Swiped $dir." else "Couldn't swipe $dir.")
                }
            }
            lower.startsWith("tap at ") || lower.startsWith("click at ") -> {
                val coords = Regex("(\\d+)\\D+(\\d+)").find(lower)
                if (coords == null) {
                    finish("Say coordinates, for example: tap at 360 720.")
                } else {
                    val x = coords.groupValues[1].toFloat()
                    val y = coords.groupValues[2].toFloat()
                    onPreviousScreen {
                        val ok = PhoneAccessibilityService.instance?.dispatchTap(x, y) == true
                        finish(if (ok) "Tapped at ${x.toInt()}, ${y.toInt()}." else "Gesture failed.")
                    }
                }
            }
            lower in setOf("tap center", "click center", "tap top left", "tap top right", "tap bottom left", "tap bottom right", "click top right", "click top left") -> {
                onPreviousScreen {
                    val ok = PhoneAccessibilityService.instance?.tapZone(lower) == true
                    finish(if (ok) "Tapped zone." else "Gesture failed.")
                }
            }
            lower.startsWith("tap ") || lower.startsWith("click ") || lower.startsWith("press ") -> {
                val label = command.substringAfter(' ').trim()
                onPreviousScreen {
                    val directOk = PhoneAccessibilityService.instance?.tap(label) == true
                    if (directOk) {
                        finish("Tapped $label.")
                    } else {
                        runAutonomousTask(command, leaveForeground = false)
                    }
                }
            }
            lower.startsWith("type ") || lower.startsWith("write ") -> {
                val text = command.substringAfter(' ').trim()
                onPreviousScreen {
                    val ok = PhoneAccessibilityService.instance?.typeText(text, submit = false) == true
                    finish(if (ok) "Typed $text." else "No editable text box found on screen.")
                }
            }
            lower == "scroll down" || lower == "scroll up" -> {
                val down = lower == "scroll down"
                onPreviousScreen {
                    val ok = PhoneAccessibilityService.instance?.scroll(down) == true
                    finish(if (ok) "Scrolled ${if (down) "down" else "up"}." else "I couldn't scroll this screen.")
                }
            }
            lower == "read notifications" ->
                finish(PhoneNotificationListener.instance?.readNotifications() ?: "Enable notification access in Setup first.")
            lower == "check root" -> rootCheck()
            lower == "turn on wifi" || lower == "wifi on" -> rootAction(RootController.Action.WIFI_ON)
            lower == "turn off wifi" || lower == "wifi off" -> rootAction(RootController.Action.WIFI_OFF)
            lower == "turn on mobile data" || lower == "mobile data on" -> rootAction(RootController.Action.DATA_ON)
            lower == "turn off mobile data" || lower == "mobile data off" -> rootAction(RootController.Action.DATA_OFF)
            lower == "turn on bluetooth" || lower == "bluetooth on" -> rootAction(RootController.Action.BT_ON)
            lower == "turn off bluetooth" || lower == "bluetooth off" -> rootAction(RootController.Action.BT_OFF)
            lower == "repeat" || lower == "say that again" -> finish(lastReply.ifBlank { "Nothing to repeat yet." })
            lower.startsWith("open ") && DeviceController.settingsActionFor(lower) != null -> {
                val (action, label) = DeviceController.settingsActionFor(lower)!!
                finish(DeviceController.openSettingsScreen(context, action, label))
            }
            lower.startsWith("open ") || lower.startsWith("launch ") -> openApp(command.substringAfter(' ').trim())
            lower.startsWith("search web for ") -> finish(DeviceController.searchWeb(context, command.substring(15).trim()))
            lower.startsWith("navigate to ") -> finish(DeviceController.navigate(context, command.substring(12).trim()))
            lower.startsWith("set timer for ") -> finish(DeviceController.setTimer(context, lower.removePrefix("set timer for ")))
            lower.startsWith("set alarm for ") -> finish(DeviceController.setAlarm(context, lower.removePrefix("set alarm for ")))
            lower.startsWith("place call ") -> confirmCall(command.substring(11).trim())
            lower.startsWith("send text to ") -> confirmSms(command)
            lower.startsWith("call ") -> startDial(command.substringAfter(' ').trim())
            lower.startsWith("text ") -> startText(command.substringAfter(' ').trim())
            else -> askAi(command)
        }
    }

    private fun looksLikeMultiStepTask(lower: String): Boolean {
        if (lower.contains(" and ") || lower.contains(" then ")) {
            val taskVerbs = listOf("open ", "launch ", "tap ", "click ", "press ", "type ", "write ", "search ", "turn ", "enable ", "disable ", "play ", "scroll ", "swipe ", "calculate ", "find ", "check ", "set ", "send ", "message ", "reply ")
            if (taskVerbs.any { lower.contains(it) }) return true
        }
        if (lower.startsWith("in ") && (lower.contains(" search ") || lower.contains(" play ") || lower.contains(" open ") || lower.contains(" tap ") || lower.contains(" turn "))) {
            return true
        }
        if (lower.startsWith("turn on ") && !lower.contains("wifi") && !lower.contains("mobile data") && !lower.contains("bluetooth") && !lower.contains("flashlight") && !lower.contains("torch")) {
            return true
        }
        if (lower.startsWith("turn off ") && !lower.contains("wifi") && !lower.contains("mobile data") && !lower.contains("bluetooth") && !lower.contains("flashlight") && !lower.contains("torch")) {
            return true
        }
        if (lower.startsWith("calculate ") || lower.startsWith("play ") || lower.startsWith("search youtube ")) {
            return true
        }
        return false
    }

    /** Executes a single-call Gemini VoicePlan, routing multi-step or visual goals to ScreenTaskAgent. */
    fun executeVoicePlan(plan: VoicePlan) {
        if (plan.heard.isNotBlank()) {
            callbacks.onUserMessage(plan.heard)
            conversation.addLast("user" to plan.heard)
            while (conversation.size > 12) conversation.removeFirst()
        }
        if (plan.actions.isEmpty()) {
            val reply = plan.reply.ifBlank { "I didn't catch that." }
            conversation.addLast("model" to reply)
            finish(reply)
            return
        }
        if (plan.actions.size > 1 || plan.actions.first().type.equals("task_agent", true) || plan.actions.first().type.equals("screen_agent", true)) {
            val goal = plan.actions.firstOrNull()?.target?.takeIf { it.isNotBlank() } ?: plan.heard
            runAutonomousTask(goal)
            return
        }
        executeSinglePlannedAction(plan.actions.first(), plan.reply, plan.heard)
    }

    private fun executeSinglePlannedAction(action: PlannedAction, suggestedReply: String, heard: String) {
        val type = action.type.lowercase(Locale.ROOT)
        val target = action.target
        when (type) {
            "open_app" -> {
                val launched = AppCatalog.launch(context, target)
                finish(if (launched != null) suggestedReply.ifBlank { "Opening ${launched.label}." } else "I couldn't find $target installed.")
            }
            "tap" -> onPreviousScreen {
                val ok = PhoneAccessibilityService.instance?.tap(target) == true
                if (ok) finish(suggestedReply.ifBlank { "Tapped $target." })
                else runAutonomousTask(heard.ifBlank { "tap $target" }, leaveForeground = false)
            }
            "tap_zone" -> onPreviousScreen {
                val ok = PhoneAccessibilityService.instance?.tapZone(target) == true
                finish(if (ok) suggestedReply.ifBlank { "Tapped $target." } else "Gesture failed.")
            }
            "type_text" -> onPreviousScreen {
                val ok = PhoneAccessibilityService.instance?.typeText(target, submit = action.submit) == true
                finish(if (ok) suggestedReply.ifBlank { "Typed $target." } else "No editable field found on screen.")
            }
            "swipe" -> onPreviousScreen {
                val ok = PhoneAccessibilityService.instance?.swipeDirection(target) == true
                finish(if (ok) suggestedReply.ifBlank { "Swiped $target." } else "Swipe failed.")
            }
            "scroll" -> onPreviousScreen {
                val down = !target.equals("up", ignoreCase = true)
                val ok = PhoneAccessibilityService.instance?.scroll(down) == true
                finish(if (ok) suggestedReply.ifBlank { "Scrolled ${if (down) "down" else "up"}." } else "I couldn't scroll this screen.")
            }
            "go_home" -> navigation(PhoneAccessibilityService.HOME, suggestedReply.ifBlank { "Going home." })
            "go_back" -> navigation(PhoneAccessibilityService.BACK, suggestedReply.ifBlank { "Going back." })
            "recents" -> navigation(PhoneAccessibilityService.RECENTS, suggestedReply.ifBlank { "Opening recent apps." })
            "notifications_panel" -> navigation(PhoneAccessibilityService.NOTIFICATIONS, suggestedReply.ifBlank { "Opening notifications." })
            "quick_settings" -> navigation(PhoneAccessibilityService.QUICK_SETTINGS, suggestedReply.ifBlank { "Opening quick settings." })
            "screenshot" -> onPreviousScreen {
                val ok = PhoneAccessibilityService.instance?.takeScreenshotAction() == true
                finish(if (ok) "Screenshot captured." else "Screenshot unavailable.")
            }
            "lock_screen" -> {
                if (PhoneAccessibilityService.instance?.lockScreenAction() == true) finish("Screen locked.")
                else rootAction(RootController.Action.SCREEN_OFF)
            }
            "read_screen" -> onPreviousScreen {
                finish(PhoneAccessibilityService.instance?.readScreen() ?: "Enable screen access in Setup first.")
            }
            "read_notifications" -> finish(PhoneNotificationListener.instance?.readNotifications() ?: "Enable notification access in Setup first.")
            "battery" -> finish(DeviceController.batteryStatus(context))
            "time" -> finish(DeviceController.currentTime())
            "date" -> finish(DeviceController.currentDate())
            "flashlight" -> finish(DeviceController.setFlashlight(context, !target.equals("off", true)))
            "volume" -> {
                val dir = when (target.lowercase(Locale.ROOT)) {
                    "down" -> AudioManager.ADJUST_LOWER
                    "mute" -> AudioManager.ADJUST_MUTE
                    "unmute" -> AudioManager.ADJUST_UNMUTE
                    else -> AudioManager.ADJUST_RAISE
                }
                finish(DeviceController.adjustVolume(context, dir))
            }
            "ringer" -> {
                val (mode, label) = when (target.lowercase(Locale.ROOT)) {
                    "silent" -> AudioManager.RINGER_MODE_SILENT to "silent"
                    "vibrate" -> AudioManager.RINGER_MODE_VIBRATE to "vibrate"
                    else -> AudioManager.RINGER_MODE_NORMAL to "ring"
                }
                finish(DeviceController.setRingerMode(context, mode, label))
            }
            "media" -> {
                val (code, msg) = when (target.lowercase(Locale.ROOT)) {
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT to "Skipped to next track."
                    "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS to "Went to previous track."
                    else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "Playback toggled."
                }
                finish(DeviceController.mediaKey(context, code, msg))
            }
            "call" -> startDial(target)
            "place_call" -> confirmCall(target)
            "sms_draft" -> startText(if (action.extra.isNotBlank()) "$target saying ${action.extra}" else target)
            "send_sms" -> confirmSms("send text to $target saying ${action.extra}")
            "timer" -> finish(DeviceController.setTimer(context, target))
            "alarm" -> finish(DeviceController.setAlarm(context, target))
            "search_web" -> finish(DeviceController.searchWeb(context, target))
            "search_youtube" -> runAutonomousTask("open Browser and search YouTube for $target")
            "navigate" -> finish(DeviceController.navigate(context, target))
            "root_wifi" -> rootAction(if (target.equals("off", true)) RootController.Action.WIFI_OFF else RootController.Action.WIFI_ON)
            "root_data" -> rootAction(if (target.equals("off", true)) RootController.Action.DATA_OFF else RootController.Action.DATA_ON)
            "root_bluetooth" -> rootAction(if (target.equals("off", true)) RootController.Action.BT_OFF else RootController.Action.BT_ON)
            "root_check" -> rootCheck()
            "settings" -> {
                val pair = DeviceController.settingsActionFor(target.lowercase(Locale.ROOT))
                    ?: (Settings.ACTION_SETTINGS to "Settings")
                finish(DeviceController.openSettingsScreen(context, pair.first, pair.second))
            }
            else -> finish(suggestedReply.ifBlank { "Done." })
        }
    }

    private fun runAutonomousTask(goal: String, leaveForeground: Boolean = true) {
        if (!prefs.getBoolean("cloud_screen", false)) {
            finish("Screen sharing is disabled. Use a local command instead.")
            return
        }
        if (PhoneAccessibilityService.instance == null) {
            finish("Enable Sorzor Whole-Screen Control in Config first.")
            return
        }
        val key = prefs.getString("api_key", "").orEmpty()
        if (leaveForeground && !goal.trim().lowercase(Locale.ROOT).matches(Regex("^(?:open|launch|in)\\s+.+"))) {
            callbacks.onLeaveForegroundForScreenAction()
        }
        taskAgent.runTask(
            goal = goal,
            apiKey = key,
            onStatus = { status -> callbacks.onStatus(status) },
            onComplete = { result -> finish(result) }
        )
    }

    private fun navigation(action: Int, message: String) {
        if (PhoneAccessibilityService.instance?.performGlobalAction(action) == true) finish(message)
        else finish("Enable screen access in Config first.")
    }

    private fun onPreviousScreen(action: () -> Unit) {
        if (PhoneAccessibilityService.instance == null) {
            finish("Enable screen access in Config first.")
            return
        }
        callbacks.onLeaveForegroundForScreenAction()
        handler.postDelayed(action, 350L)
    }

    private fun openApp(name: String) {
        val launched = AppCatalog.launch(context, name)
        if (launched == null) finish("I couldn't find $name installed on this phone.")
        else finish("Opening ${launched.label}.")
    }

    private fun startDial(target: String) {
        val number = resolveNumber(target, "call $target") ?: return
        openExternal(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}")), "Dialer opened for $target.")
    }

    private fun startText(target: String) {
        val parts = target.split(Regex("\\s+saying\\s+|\\s+message\\s+", RegexOption.IGNORE_CASE), limit = 2)
        val recipient = parts[0].trim()
        val number = resolveNumber(recipient, "text $target") ?: return
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}"))
        if (parts.size > 1) intent.putExtra("sms_body", parts[1])
        openExternal(intent, "Message draft opened for $recipient.")
    }

    private fun confirmCall(target: String) {
        val number = resolveNumber(target, "place call $target") ?: return
        callbacks.onConfirmCall(target, number)
    }

    private fun confirmSms(command: String) {
        val match = Regex("^send text to (.+?) saying (.+)$", RegexOption.IGNORE_CASE).find(command)
        if (match == null) {
            finish("Say: send text to Mom saying I am late.")
            return
        }
        val recipient = match.groupValues[1].trim()
        val body = match.groupValues[2].trim()
        val number = resolveNumber(recipient, command) ?: return
        callbacks.onConfirmSms(recipient, number, body)
    }

    fun placeCallNow(number: String) {
        openExternal(Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(number)}")), "Calling now.")
    }

    fun sendSmsNow(number: String, body: String) {
        try {
            val sms = context.getSystemService(SmsManager::class.java)
            val parts = sms.divideMessage(body)
            if (parts.size == 1) sms.sendTextMessage(number, null, body, null, null)
            else sms.sendMultipartTextMessage(number, null, parts, null, null)
            finish("SMS sent.")
        } catch (e: Exception) {
            finish("SMS could not be sent: ${e.localizedMessage}")
        }
    }

    private fun resolveNumber(target: String, pendingCommand: String): String? {
        if (target.matches(Regex("[+0-9 ()-]{3,}"))) return target
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            callbacks.onRequestContactsPermission(pendingCommand)
            return null
        }
        val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER)
        val number = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$target%"),
            null
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
        if (number == null) finish("I couldn't find $target in contacts. Try a phone number.")
        return number
    }

    private fun openExternal(intent: Intent, success: String) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            finish(success)
        } catch (_: Exception) {
            finish("No app is available for that action.")
        }
    }

    private fun rootCheck() {
        callbacks.onStatus("CHECKING ROOT…")
        scope.launch(Dispatchers.IO) {
            val result = RootController.check()
            withContext(Dispatchers.Main) { finish(result) }
        }
    }

    private fun rootAction(action: RootController.Action) {
        callbacks.onStatus("EXECUTING SYSTEM CMD…")
        scope.launch(Dispatchers.IO) {
            val result = RootController.execute(action)
            withContext(Dispatchers.Main) { finish(result) }
        }
    }

    private fun askAi(prompt: String) {
        if (!prefs.getBoolean("cloud_text", false)) {
            finish("This question needs online AI. Enable text requests in Settings to use Gemini.")
            return
        }
        val key = prefs.getString("api_key", "").orEmpty()
        if (key.isBlank()) {
            finish("Set a Gemini API key in Config to ask general questions.")
            return
        }
        conversation.addLast("user" to prompt)
        while (conversation.size > 12) conversation.removeFirst()
        val turns = listOf("user" to prompt)
        callbacks.onStatus("THINKING…")
        scope.launch(Dispatchers.IO) {
            val answer = try {
                val contents = JSONArray()
                turns.forEach { (role, text) ->
                    contents.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text))))
                }
                if (prefs.getBoolean("cloud_text", false)) GeminiClient.generateText(key, contents) else "Cloud AI disabled."
            } catch (e: Exception) {
                "AI request failed: ${e.localizedMessage}"
            }
            withContext(Dispatchers.Main) {
                if (!answer.startsWith("AI request failed:")) {
                    conversation.addLast("model" to answer)
                } else if (conversation.lastOrNull() == ("user" to prompt)) {
                    conversation.removeLast()
                }
                finish(answer)
            }
        }
    }

    private fun finish(message: String) {
        lastReply = message
        callbacks.onReply(message)
    }

    fun cleanup() {
        taskAgent.cancel()
        handler.removeCallbacksAndMessages(null)
    }
}
