package com.uday.phoneai.service

import java.util.concurrent.TimeUnit

/** Only fixed, reviewed commands can cross the root boundary. */
object RootController {
    enum class Action(val command: String, val result: String) {
        WIFI_ON("svc wifi enable", "Wi-Fi enabled."),
        WIFI_OFF("svc wifi disable", "Wi-Fi disabled."),
        DATA_ON("svc data enable", "Mobile data enabled."),
        DATA_OFF("svc data disable", "Mobile data disabled."),
        BT_ON("svc bluetooth enable", "Bluetooth enabled."),
        BT_OFF("svc bluetooth disable", "Bluetooth disabled."),
        VOLUME_UP("input keyevent 24", "Volume increased."),
        VOLUME_DOWN("input keyevent 25", "Volume decreased."),
        MEDIA_TOGGLE("input keyevent 85", "Playback toggled."),
        SCREEN_OFF("input keyevent 223", "Screen turned off.")
    }

    fun execute(action: Action): String = run(action.command, action.result)
    fun check(): String = run("id", "Root access is working.", checkRoot = true)

    private fun run(command: String, success: String, checkRoot: Boolean = false): String {
        return try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                "Root request timed out. Check the Magisk prompt."
            } else {
                val output = process.inputStream.bufferedReader().use { it.readText().take(300) }
                when {
                    process.exitValue() != 0 -> "Root command failed: ${output.ifBlank { "permission denied or unsupported by this ROM" }}"
                    checkRoot && !output.contains("uid=0") -> "Root is unavailable. Grant PhoneAI access in Magisk."
                    else -> success
                }
            }
        } catch (e: Exception) {
            "Root is unavailable: ${e.localizedMessage}"
        }
    }
}
