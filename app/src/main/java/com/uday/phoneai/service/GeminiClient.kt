package com.uday.phoneai.service

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class VoicePlan(
    val heard: String,
    val actions: List<PlannedAction>,
    val reply: String,
    val addressedToZor: Boolean = true
)

data class PlannedAction(
    val type: String,
    val target: String = "",
    val extra: String = "",
    val x: Int = 0,
    val y: Int = 0,
    val x2: Int = 0,
    val y2: Int = 0,
    val submit: Boolean = false
)

data class AgentStepDecision(
    val done: Boolean,
    val action: PlannedAction?,
    val status: String,
    val reply: String
)

object GeminiClient {
    init {
        System.setProperty("http.keepAlive", "true")
        System.setProperty("http.maxConnections", "4")
    }

    private val fastModels = listOf("gemini-3.5-flash-lite", "gemini-3.8-flash")
    private val smartModels = listOf("gemini-3.8-flash", "gemini-3.5-flash-lite")

    fun generateText(key: String, contents: JSONArray, audioInput: Boolean = false): String {
        val models = if (audioInput) fastModels else smartModels
        val body = JSONObject().put("contents", contents)
        val raw = callModels(key, models, body, readTimeoutMs = if (audioInput) 30000 else 25000)
        return extractText(raw)
    }

    /**
     * Single-call audio router: transcribes speech, classifies direct commands vs autonomous
     * multi-step phone tasks (`task_agent`), and generates a concise spoken reply.
     */
    fun interpretAudio(
        key: String,
        audioBase64: String,
        installedAppsSummary: String,
        history: List<Pair<String, String>>,
        requireWakeWord: Boolean = false
    ): VoicePlan {
        val prompt = buildString {
            appendLine("You are Zor (Sorzor), a fast, autonomous Android AI agent.")
            appendLine("The user calls you \"Zor\" (for example: \"Zor\", \"Hey Zor\", \"OK Zor\"). Speech sounding like \"Zor\", \"Sor\", \"Thor\", or \"Sorzor\" at the start addresses you.")
            if (requireWakeWord) {
                appendLine("IMPORTANT: Hands-free wake mode is active. Set \"addressed\": true ONLY if the speaker addresses Zor/Sorzor or gives a direct command right after saying Zor. Otherwise set \"addressed\": false, \"actions\": [], \"reply\": \"\".")
            }
            appendLine("Listen to the audio and return ONLY valid JSON:")
            appendLine("""{"heard":"exact transcript","addressed":true,"actions":[{"type":"...","target":"...","extra":"..."}],"reply":"concise spoken response"}""")
            appendLine("Choose action type carefully:")
            appendLine("- task_agent (target=full user goal): USE THIS for ANY real task or multi-step operation inside apps or settings! Examples: 'open Settings and turn on dark mode', 'open Browser and search weather', 'calculate 25 times 4', 'turn on hotspot', 'open YouTube and play a song', 'tap the search icon', 'click the first result', 'describe my screen', 'reply hello to Mom'.")
            appendLine("- open_app (target=app name): ONLY when the user ONLY wants to open an app with no further task (e.g. 'open Chrome', 'open Camera').")
            appendLine("- go_home, go_back, recents, notifications_panel, quick_settings, screenshot, lock_screen")
            appendLine("- read_screen, read_notifications, battery, time, date")
            appendLine("- flashlight (target=on|off), volume (target=up|down|mute|unmute), ringer (target=silent|vibrate|normal)")
            appendLine("- media (target=toggle|next|previous)")
            appendLine("- call (target=contact/number), place_call (target=contact/number)")
            appendLine("- sms_draft (target=contact/number, extra=body), send_sms (target=contact/number, extra=body)")
            appendLine("- timer (target=duration), alarm (target=time)")
            appendLine("- search_web (target=query), navigate (target=place)")
            appendLine("- root_wifi (target=on|off), root_data (target=on|off), root_bluetooth (target=on|off), root_check")
            appendLine("- settings (target=wifi|bluetooth|display|sound|battery|location|main)")
            appendLine("For pure conversation/Q&A, set actions=[] and answer concisely in reply.")
            appendLine("Installed apps: $installedAppsSummary")
        }

        val contents = JSONArray()
        history.takeLast(4).forEach { (role, text) ->
            contents.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text))))
        }
        val userParts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/mp4").put("data", audioBase64)))
        contents.put(JSONObject().put("role", "user").put("parts", userParts))

        val body = JSONObject()
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("temperature", 0.2)
            )

        val raw = callModels(key, fastModels, body, readTimeoutMs = 25000)
        return parsePlanJson(extractText(raw))
    }

    /**
     * Autonomous Observe-Think-Act step planner: sees the live screenshot + UI coordinate map
     * and decides the SINGLE next concrete action (or `done`) to complete the user's goal.
     */
    fun planNextScreenStep(
        key: String,
        goal: String,
        stepIndex: Int,
        maxSteps: Int,
        currentPackage: String,
        installedAppsSummary: String,
        previousSteps: List<String>,
        screenWidth: Int,
        screenHeight: Int,
        screenMap: String,
        screenshotBase64: String?
    ): AgentStepDecision {
        val prompt = buildString {
            appendLine("You are Zor autonomously operating an Android phone (${screenWidth}x${screenHeight}px).")
            appendLine("GOAL: \"$goal\"")
            appendLine("Step $stepIndex of $maxSteps. Current foreground package: $currentPackage")
            appendLine("Installed apps: $installedAppsSummary")
            if (previousSteps.isNotEmpty()) {
                appendLine("Already executed: ${previousSteps.joinToString(" -> ")}")
            }
            appendLine("Current screen interactive UI nodes:")
            appendLine(screenMap)
            appendLine("Return ONLY valid JSON:")
            appendLine("""{"done":false,"status":"short UI status","action":{"type":"...","target":"...","x":0,"y":0,"x2":0,"y2":0,"submit":false},"reply":"spoken summary when done"}""")
            appendLine("Available action.type values:")
            appendLine("- open_app (target=exact app name from Installed apps) — use if we need to switch to a target app first (e.g. Browser if YouTube isn't installed)")
            appendLine("- tap_point (x, y in ${screenWidth}x${screenHeight} pixels, target=short element name)")
            appendLine("- long_press (x, y)")
            appendLine("- type_text (target=text to enter, x, y=optional edit box coords to tap first, submit=true to press Enter/Search)")
            appendLine("- swipe (x, y, x2, y2 in pixels — use to scroll down/up/left/right)")
            appendLine("- go_back, go_home, recents, wait")
            appendLine("Rules:")
            appendLine("1. Look closely at BOTH the screenshot and UI node coordinates. Never repeat a tap that didn't change the screen — try scrolling or another button.")
            appendLine("2. If the user's goal is already completed on screen (or it's a screen description request), set \"done\": true, \"action\": null, and put a concise spoken answer in \"reply\".")
        }

        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (!screenshotBase64.isNullOrBlank()) {
            parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", screenshotBase64)))
        }
        val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
        val body = JSONObject()
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("temperature", 0.1)
            )
        val raw = callModels(key, smartModels, body, readTimeoutMs = 25000)
        val jsonText = stripCodeFences(extractText(raw))
        val obj = JSONObject(jsonText)
        val done = obj.optBoolean("done", false)
        val status = obj.optString("status").trim().ifEmpty { "Working…" }
        val reply = obj.optString("reply").trim()
        val actObj = obj.optJSONObject("action")
        val action = actObj?.let { item ->
            val type = item.optString("type").trim()
            if (type.isEmpty()) null
            else PlannedAction(
                type = type,
                target = item.optString("target").trim(),
                extra = item.optString("extra").trim(),
                x = item.optInt("x", 0),
                y = item.optInt("y", 0),
                x2 = item.optInt("x2", 0),
                y2 = item.optInt("y2", 0),
                submit = item.optBoolean("submit", false)
            )
        }
        return AgentStepDecision(done = done || action == null, action = action, status = status, reply = reply)
    }

    private fun stripCodeFences(rawText: String): String {
        val cleaned = rawText.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        return if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
    }

    private fun parsePlanJson(rawText: String): VoicePlan {
        val obj = JSONObject(stripCodeFences(rawText))
        val heard = obj.optString("heard").trim()
        val addressed = obj.optBoolean("addressed", true)
        val reply = obj.optString("reply").trim()
        val actionsArr = obj.optJSONArray("actions") ?: JSONArray()
        val actions = (0 until actionsArr.length()).mapNotNull { idx ->
            val item = actionsArr.optJSONObject(idx) ?: return@mapNotNull null
            val type = item.optString("type").trim()
            if (type.isEmpty()) null
            else PlannedAction(
                type = type,
                target = item.optString("target").trim(),
                extra = item.optString("extra").trim(),
                x = item.optInt("x", 0),
                y = item.optInt("y", 0),
                x2 = item.optInt("x2", 0),
                y2 = item.optInt("y2", 0),
                submit = item.optBoolean("submit", false)
            )
        }
        return VoicePlan(heard = heard, actions = actions, reply = reply, addressedToZor = addressed)
    }

    private fun callModels(
        key: String,
        models: List<String>,
        body: JSONObject,
        readTimeoutMs: Int
    ): String {
        var lastError = "No model responded."
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        for (model in models) {
            val connection = (URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", key)
                connectTimeout = 10000
                readTimeout = readTimeoutMs
                doOutput = true
            }
            try {
                connection.outputStream.use { it.write(payload) }
                val code = connection.responseCode
                val response = (if (code in 200..299) connection.inputStream else connection.errorStream)
                    .bufferedReader().use { it.readText() }
                if (code in 200..299) return response
                val detail = try {
                    JSONObject(response).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                }
                lastError = detail?.takeIf(String::isNotBlank) ?: "HTTP $code"
                if (code !in listOf(404, 429, 500, 502, 503, 504)) throw IllegalStateException(lastError)
            } catch (e: java.io.IOException) {
                lastError = e.localizedMessage ?: "Network timed out"
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException(lastError)
    }

    private fun extractText(responseJson: String): String {
        val parts = JSONObject(responseJson).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        return (0 until parts.length())
            .mapNotNull { parts.getJSONObject(it).optString("text").takeIf(String::isNotBlank) }
            .joinToString("\n")
            .ifBlank { throw IllegalStateException("Gemini returned no text.") }
    }
}
