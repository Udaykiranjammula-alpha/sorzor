package com.uday.phoneai.service

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume

/** Autonomous Observe-Think-Act screen agent that operates apps step by step until a goal completes. */
class ScreenTaskAgent(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private var activeJob: Job? = null
    @Volatile private var cancelled = false

    val isRunning: Boolean
        get() = activeJob?.isActive == true

    fun cancel() {
        cancelled = true
        activeJob?.cancel()
        activeJob = null
        PhoneAccessibilityService.instance?.hideTaskBanner()
    }

    fun runTask(
        goal: String,
        apiKey: String,
        onStatus: (String) -> Unit,
        onComplete: (String) -> Unit
    ) {
        cancel()
        val service = PhoneAccessibilityService.instance ?: run {
            onComplete("Enable Sorzor Whole-Screen Control in Config first.")
            return
        }
        if (apiKey.isBlank()) {
            onComplete("Add a Gemini API key in Config so Zor can see and complete multi-step tasks.")
            return
        }

        cancelled = false
        activeJob = scope.launch(Dispatchers.Main) {
            val stepsHistory = mutableListOf<String>()
            val maxSteps = 8
            try {
                service.showTaskBanner("Zor: Starting task…") { cancel() }

                // Fast-path: if goal explicitly names an app to open first, launch it before step 1.
                val preLaunchApp = extractLeadingApp(goal)
                if (preLaunchApp != null) {
                    val launched = AppCatalog.launch(context, preLaunchApp)
                    if (launched != null) {
                        stepsHistory.add("open_app(${launched.label})")
                        service.showTaskBanner("Zor: Opening ${launched.label}…") { cancel() }
                        onStatus("OPENING ${launched.label.uppercase(Locale.ROOT)}…")
                        waitForPackageChange(service, launched.packageName, timeoutMs = 3800L)
                    }
                } else {
                    // Ensure our own overlay/activity is out of the way before scanning.
                    delay(450L)
                }

                val appsSummary = withContext(Dispatchers.IO) { AppCatalog.promptSummary(context) }

                for (step in 1..maxSteps) {
                    if (cancelled) {
                        onComplete("Task stopped.")
                        return@launch
                    }

                    val (w, h) = service.screenSize()
                    val pkg = service.currentPackage() ?: "unknown"
                    val uiMap = service.dumpScreenMap()
                    service.showTaskBanner("Zor ($step/$maxSteps): Scanning screen…") { cancel() }
                    onStatus("SCANNING ($step/$maxSteps)…")

                    val screenshot = captureScreenshotSuspend(service)
                    if (cancelled) {
                        onComplete("Task stopped.")
                        return@launch
                    }

                    val decision = withContext(Dispatchers.IO) {
                        GeminiClient.planNextScreenStep(
                            key = apiKey,
                            goal = goal,
                            stepIndex = step,
                            maxSteps = maxSteps,
                            currentPackage = pkg,
                            installedAppsSummary = appsSummary,
                            previousSteps = stepsHistory,
                            screenWidth = w,
                            screenHeight = h,
                            screenMap = uiMap,
                            screenshotBase64 = screenshot
                        )
                    }

                    if (cancelled) {
                        onComplete("Task stopped.")
                        return@launch
                    }

                    if (decision.done || decision.action == null) {
                        val summary = decision.reply.ifBlank { "Task completed." }
                        service.showTaskBanner("Zor: Done") { cancel() }
                        service.hideTaskBanner(delayMs = 1800L)
                        onComplete(summary)
                        return@launch
                    }

                    val act = decision.action
                    service.showTaskBanner("Zor: ${decision.status}") { cancel() }
                    onStatus(decision.status.uppercase(Locale.ROOT))

                    val ok = executeAction(service, act)
                    stepsHistory.add("${act.type}(${act.target.ifBlank { "${act.x},${act.y}" }})")
                    if (!ok) {
                        stepsHistory[stepsHistory.lastIndex] = stepsHistory.last() + " [failed]"
                    }
                    delay(if (act.type == "wait") 1400L else 950L)
                }

                service.showTaskBanner("Zor: Reached step limit") { cancel() }
                service.hideTaskBanner(delayMs = 1800L)
                onComplete("I completed ${stepsHistory.size} steps on screen.")
            } catch (e: Exception) {
                service.hideTaskBanner()
                if (!cancelled) {
                    onComplete("Task failed: ${e.localizedMessage}")
                }
            }
        }
    }

    private suspend fun executeAction(service: PhoneAccessibilityService, act: PlannedAction): Boolean {
        return when (act.type.lowercase(Locale.ROOT)) {
            "open_app" -> {
                val entry = AppCatalog.launch(context, act.target) ?: return false
                waitForPackageChange(service, entry.packageName, timeoutMs = 3500L)
                true
            }
            "tap_point" -> service.dispatchTap(act.x.toFloat(), act.y.toFloat())
            "long_press" -> service.dispatchLongPress(act.x.toFloat(), act.y.toFloat())
            "type_text" -> {
                if (act.x > 0 && act.y > 0) {
                    service.dispatchTap(act.x.toFloat(), act.y.toFloat())
                    delay(350L)
                }
                service.typeText(act.target, submit = act.submit)
            }
            "swipe" -> service.dispatchSwipe(act.x.toFloat(), act.y.toFloat(), act.x2.toFloat(), act.y2.toFloat())
            "scroll" -> service.scroll(!act.target.equals("up", true))
            "go_back" -> service.performGlobalAction(PhoneAccessibilityService.BACK)
            "go_home" -> service.performGlobalAction(PhoneAccessibilityService.HOME)
            "recents" -> service.performGlobalAction(PhoneAccessibilityService.RECENTS)
            "wait" -> true
            else -> false
        }
    }

    private suspend fun waitForPackageChange(
        service: PhoneAccessibilityService,
        targetPkg: String,
        timeoutMs: Long
    ) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (cancelled) return
            val cur = service.currentPackage()
            if (cur == targetPkg) {
                delay(650L)
                return
            }
            delay(250L)
        }
    }

    private suspend fun captureScreenshotSuspend(service: PhoneAccessibilityService): String? =
        suspendCancellableCoroutine { cont ->
            service.captureScreenJpegBase64 { b64 ->
                if (cont.isActive) cont.resume(b64)
            }
        }

    private fun extractLeadingApp(goal: String): String? {
        val m = Regex("^(?:open|launch|in)\\s+([a-zA-Z0-9 ._-]+?)\\s+(?:and|then|to)\\s+.+$", RegexOption.IGNORE_CASE)
            .find(goal.trim()) ?: return null
        val appName = m.groupValues[1].trim()
        return if (AppCatalog.findBestMatch(context, appName) != null) appName else null
    }
}
