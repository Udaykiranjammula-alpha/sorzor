package com.uday.phoneai.service

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Handles instant offline hardware, intent, audio, and utility controls. */
object DeviceController {

    fun setFlashlight(context: Context, enabled: Boolean): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "No flashlight found on this device."
            cm.setTorchMode(cameraId, enabled)
            if (enabled) "Flashlight turned on." else "Flashlight turned off."
        } catch (e: Exception) {
            "Couldn't change flashlight: ${e.localizedMessage}"
        }
    }

    fun batteryStatus(context: Context): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        return if (level in 0..100) {
            "Battery is at $level percent${if (charging) " and charging" else ""}."
        } else {
            "Battery status is unavailable."
        }
    }

    fun currentTime(): String =
        "It is ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())}."

    fun currentDate(): String =
        "Today is ${SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())}."

    fun adjustVolume(context: Context, direction: Int): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        return when (direction) {
            AudioManager.ADJUST_RAISE -> "Volume increased."
            AudioManager.ADJUST_LOWER -> "Volume decreased."
            AudioManager.ADJUST_MUTE -> "Media muted."
            AudioManager.ADJUST_UNMUTE -> "Media unmuted."
            else -> "Volume updated."
        }
    }

    fun setRingerMode(context: Context, mode: Int, label: String): String {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.ringerMode = mode
            "Phone set to $label mode."
        } catch (_: SecurityException) {
            "Allow Do Not Disturb access in Android Settings to change ringer mode."
        }
    }

    fun mediaKey(context: Context, keyCode: Int, message: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now + 20, KeyEvent.ACTION_UP, keyCode, 0))
        return message
    }

    fun openSettingsScreen(context: Context, action: String, label: String): String =
        startSafe(context, Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Opening $label.")

    fun openCamera(context: Context): String =
        startSafe(context, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Opening camera.")

    fun searchWeb(context: Context, query: String): String {
        val uri = Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}")
        return startSafe(context, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Searching web for $query.")
    }

    fun searchYouTube(context: Context, query: String): String {
        val uri = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
        return startSafe(context, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Searching YouTube for $query.")
    }

    fun navigate(context: Context, place: String): String {
        val uri = Uri.parse("geo:0,0?q=${Uri.encode(place)}")
        return startSafe(context, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Opening maps to $place.")
    }

    fun setTimer(context: Context, words: String): String {
        val match = Regex("(\\d+)\\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)").find(words.lowercase(Locale.ROOT))
            ?: return "Say a duration, for example: set timer for 5 minutes."
        val amount = match.groupValues[1].toIntOrNull() ?: return "Invalid timer duration."
        val unit = match.groupValues[2]
        val secondsLong = amount.toLong() * when {
            unit.startsWith("h") -> 3600
            unit.startsWith("m") -> 60
            else -> 1
        }
        if (secondsLong <= 0 || secondsLong > Int.MAX_VALUE) return "That timer duration is out of range."
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, secondsLong.toInt())
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafe(context, intent, "Timer set for $amount $unit.")
    }

    fun setAlarm(context: Context, words: String): String {
        val match = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?", RegexOption.IGNORE_CASE).find(words)
            ?: return "Say a time, for example: set alarm for 7:30 am."
        var hour = match.groupValues[1].toIntOrNull() ?: return "Invalid alarm hour."
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val amPm = match.groupValues[3].lowercase(Locale.ROOT)
        if (amPm == "pm" && hour in 1..11) hour += 12
        if (amPm == "am" && hour == 12) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return "Alarm time must be valid."
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafe(context, intent, "Alarm screen opened.")
    }

    fun settingsActionFor(query: String): Pair<String, String>? = when {
        query.contains("wifi") || query.contains("wi-fi") -> Settings.ACTION_WIFI_SETTINGS to "Wi-Fi settings"
        query.contains("bluetooth") -> Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth settings"
        query.contains("display") || query.contains("brightness") -> Settings.ACTION_DISPLAY_SETTINGS to "Display settings"
        query.contains("sound") || query.contains("volume") -> Settings.ACTION_SOUND_SETTINGS to "Sound settings"
        query.contains("battery") -> Intent.ACTION_POWER_USAGE_SUMMARY to "Battery settings"
        query.contains("location") || query.contains("gps") -> Settings.ACTION_LOCATION_SOURCE_SETTINGS to "Location settings"
        query.contains("settings") -> Settings.ACTION_SETTINGS to "Settings"
        else -> null
    }

    private fun startSafe(context: Context, intent: Intent, success: String): String =
        try {
            context.startActivity(intent)
            success
        } catch (_: Exception) {
            "No app is available for that action."
        }
}
