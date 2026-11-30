package com.uday.phoneai.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.uday.phoneai.ui.MainActivity
import com.uday.phoneai.ui.QuickAssistActivity
import java.io.ByteArrayOutputStream
import kotlin.math.abs

class PhoneAccessibilityService : AccessibilityService() {
    private var bubble: ArcOrbView? = null
    private var taskBanner: LinearLayout? = null
    private var taskBannerText: TextView? = null
    private var taskStopCallback: (() -> Unit)? = null
    private var windowManager: WindowManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private class ArcOrbView(context: Context) : View(context) {
        private var listening = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        fun setListening(active: Boolean) {
            if (listening != active) {
                listening = active
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(cx, cy) * 0.92f
            val accent = if (listening) Color.rgb(0, 255, 163) else Color.rgb(0, 229, 255)
            val ar = Color.red(accent)
            val ag = Color.green(accent)
            val ab = Color.blue(accent)

            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx, cy, r,
                intArrayOf(Color.argb(240, 8, 22, 46), Color.argb(230, 4, 10, 22)),
                floatArrayOf(0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r * 0.86f, paint)
            paint.shader = null

            // Outer soft glow halo
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = r * 0.14f
            paint.color = Color.argb(if (listening) 95 else 65, ar, ag, ab)
            canvas.drawCircle(cx, cy, r * 0.89f, paint)

            // Crisp glowing rim
            paint.strokeWidth = r * 0.08f
            paint.color = accent
            canvas.drawCircle(cx, cy, r * 0.82f, paint)

            // Inner subtle ring
            paint.strokeWidth = r * 0.035f
            paint.color = Color.argb(120, ar, ag, ab)
            canvas.drawCircle(cx, cy, r * 0.62f, paint)

            // Monogram "S"
            textPaint.color = accent
            textPaint.textSize = r * 0.72f
            canvas.drawText("S", cx, cy + textPaint.textSize * 0.34f, textPaint)
        }
    }

    companion object {
        var instance: PhoneAccessibilityService? = null
            private set
        const val HOME = AccessibilityService.GLOBAL_ACTION_HOME
        const val BACK = AccessibilityService.GLOBAL_ACTION_BACK
        const val RECENTS = AccessibilityService.GLOBAL_ACTION_RECENTS
        const val NOTIFICATIONS = AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
        const val QUICK_SETTINGS = AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
    }

    override fun onServiceConnected() {
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        syncBubble()
    }

    fun syncBubble() {
        val show = getSharedPreferences("phoneai", MODE_PRIVATE).getBoolean("show_bubble", true)
        if (show) showBubble() else removeBubble()
    }

    fun setOrbListening(listening: Boolean) {
        mainHandler.post {
            bubble?.setListening(listening)
        }
    }

    fun showTaskBanner(status: String, onStop: (() -> Unit)? = null) {
        mainHandler.post {
            taskStopCallback = onStop
            val wm = windowManager ?: return@post
            if (taskBanner != null) {
                taskBannerText?.text = status
                return@post
            }
            val density = resources.displayMetrics.density
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                elevation = 12 * density
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 20 * density
                    setColor(Color.argb(242, 7, 17, 35))
                    setStroke((1.5f * density).toInt(), Color.rgb(0, 229, 255))
                }
            }
            val label = TextView(this).apply {
                text = status
                textSize = 12f
                setTextColor(Color.rgb(224, 247, 255))
                paint.isFakeBoldText = true
                maxLines = 2
            }
            val stopBtn = TextView(this).apply {
                text = "STOP"
                textSize = 11f
                setTextColor(Color.rgb(255, 110, 110))
                paint.isFakeBoldText = true
                setPadding((12 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
                setOnClickListener {
                    taskStopCallback?.invoke()
                    hideTaskBanner()
                }
            }
            container.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            container.addView(stopBtn)
            val params = WindowManager.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.88f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (42 * density).toInt()
            }
            try {
                wm.addView(container, params)
                taskBanner = container
                taskBannerText = label
            } catch (_: Exception) {
                taskBanner = null
                taskBannerText = null
            }
        }
    }

    fun hideTaskBanner(delayMs: Long = 0L) {
        if (delayMs > 0L) {
            mainHandler.postDelayed({ hideTaskBanner(0L) }, delayMs)
            return
        }
        mainHandler.post {
            taskStopCallback = null
            taskBanner?.let {
                try { windowManager?.removeView(it) } catch (_: Exception) {}
            }
            taskBanner = null
            taskBannerText = null
        }
    }

    private fun showBubble() {
        val wm = windowManager ?: return
        removeBubble()
        val density = resources.displayMetrics.density
        val size = (50 * density).toInt()
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - size - (6 * density).toInt()
            y = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var downAt = 0L
        var moved = false
        val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()

        val button = ArcOrbView(this).apply {
            elevation = 10 * density
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = params.x
                        startY = params.y
                        downAt = SystemClock.uptimeMillis()
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downX).toInt()
                        val dy = (event.rawY - downY).toInt()
                        if (abs(dx) > 10 * density || abs(dy) > 10 * density) {
                            moved = true
                        }
                        params.x = (startX + dx).coerceIn(0, resources.displayMetrics.widthPixels - size)
                        params.y = (startY + dy).coerceIn(0, resources.displayMetrics.heightPixels - size)
                        wm.updateViewLayout(view, params)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            val held = SystemClock.uptimeMillis() - downAt >= longPressMs
                            val target = if (held) MainActivity::class.java else QuickAssistActivity::class.java
                            startActivity(
                                Intent(this@PhoneAccessibilityService, target)
                                    .putExtra("start_listening", !held)
                                    .addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                                    )
                            )
                        }
                        true
                    }
                    else -> false
                }
            }
        }
        try {
            wm.addView(button, params)
            bubble = button
        } catch (_: Exception) {
            bubble = null
        }
    }

    private fun removeBubble() {
        bubble?.let {
            try { windowManager?.removeView(it) } catch (_: Exception) {}
        }
        bubble = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        hideTaskBanner()
        removeBubble()
        instance = null
        super.onDestroy()
    }

    fun currentPackage(): String? = rootInActiveWindow?.packageName?.toString()

    fun screenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    fun takeScreenshotAction(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) else false

    fun lockScreenAction(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false

    fun dispatchTap(x: Float, y: Float, onResult: ((Boolean) -> Unit)? = null): Boolean {
        val (w, h) = screenSize()
        val cx = x.coerceIn(2f, (w - 2).toFloat())
        val cy = y.coerceIn(2f, (h - 2).toFloat())
        val path = Path().apply { moveTo(cx, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 65L))
            .build()
        return dispatchGesture(gesture, gestureCallback(onResult), null)
    }

    fun dispatchLongPress(x: Float, y: Float, onResult: ((Boolean) -> Unit)? = null): Boolean {
        val (w, h) = screenSize()
        val cx = x.coerceIn(2f, (w - 2).toFloat())
        val cy = y.coerceIn(2f, (h - 2).toFloat())
        val path = Path().apply { moveTo(cx, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 650L))
            .build()
        return dispatchGesture(gesture, gestureCallback(onResult), null)
    }

    fun dispatchSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 320L,
        onResult: ((Boolean) -> Unit)? = null
    ): Boolean {
        val (w, h) = screenSize()
        val sx = x1.coerceIn(2f, (w - 2).toFloat())
        val sy = y1.coerceIn(2f, (h - 2).toFloat())
        val ex = x2.coerceIn(2f, (w - 2).toFloat())
        val ey = y2.coerceIn(2f, (h - 2).toFloat())
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(120L, 1200L)))
            .build()
        return dispatchGesture(gesture, gestureCallback(onResult), null)
    }

    fun swipeDirection(direction: String): Boolean {
        val (w, h) = screenSize()
        val cx = w * 0.5f
        val cy = h * 0.5f
        return when (direction.lowercase()) {
            "up" -> dispatchSwipe(cx, h * 0.72f, cx, h * 0.25f)
            "down" -> dispatchSwipe(cx, h * 0.28f, cx, h * 0.76f)
            "left" -> dispatchSwipe(w * 0.85f, cy, w * 0.15f, cy)
            "right" -> dispatchSwipe(w * 0.15f, cy, w * 0.85f, cy)
            else -> false
        }
    }

    fun tapZone(zone: String): Boolean {
        val (w, h) = screenSize()
        val lower = zone.lowercase()
        val (x, y) = when {
            lower.contains("top") && lower.contains("left") -> w * 0.15f to h * 0.12f
            lower.contains("top") && lower.contains("right") -> w * 0.85f to h * 0.12f
            lower.contains("bottom") && lower.contains("left") -> w * 0.15f to h * 0.88f
            lower.contains("bottom") && lower.contains("right") -> w * 0.85f to h * 0.88f
            lower.contains("top") -> w * 0.5f to h * 0.12f
            lower.contains("bottom") -> w * 0.5f to h * 0.88f
            else -> w * 0.5f to h * 0.5f
        }
        return dispatchTap(x, y)
    }

    private fun gestureCallback(onResult: ((Boolean) -> Unit)?): GestureResultCallback? {
        if (onResult == null) return null
        return object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = onResult(true)
            override fun onCancelled(gestureDescription: GestureDescription?) = onResult(false)
        }
    }

    fun readScreen(): String {
        val output = mutableListOf<String>()
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 22 || output.size >= 45) return
            val text = node.text?.toString()?.trim() ?: node.contentDescription?.toString()?.trim()
            if (!text.isNullOrBlank() && text !in output) output.add(text)
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        visit(rootInActiveWindow, 0)
        return if (output.isEmpty()) "I couldn't read anything on screen." else output.joinToString(". ").take(2000)
    }

    /** Builds a compact coordinate map of visible interactive elements across the whole screen. */
    fun dumpScreenMap(maxItems: Int = 65): String {
        val root = rootInActiveWindow ?: return "Screen root unavailable."
        val lines = mutableListOf<String>()
        val rect = Rect()
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || lines.size >= maxItems) return
            node.getBoundsInScreen(rect)
            val label = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() } else null
            val interactive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable
            if (rect.width() > 4 && rect.height() > 4 && (label != null || hint != null || interactive)) {
                val flags = buildList {
                    if (node.isClickable) add("click")
                    if (node.isEditable) add("edit")
                    if (node.isScrollable) add("scroll")
                    if (node.isCheckable) add(if (node.isChecked) "checked" else "unchecked")
                }.joinToString(",")
                val role = node.className?.toString()?.substringAfterLast('.') ?: "View"
                val idPart = node.viewIdResourceName?.substringAfterLast('/')?.let { " id=$it" } ?: ""
                val desc = (label ?: hint ?: role).take(60)
                lines.add("[${lines.size}] ${flags.ifEmpty { "view" }} @ (${rect.centerX()},${rect.centerY()})$idPart \"$desc\"")
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        visit(root, 0)
        return if (lines.isEmpty()) "No accessibility nodes exposed." else lines.joinToString("\n")
    }

    /** Captures a scaled JPEG screenshot in memory on Android 11+ without root or projection prompts. */
    fun captureScreenJpegBase64(onDone: (String?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onDone(null)
            return
        }
        val prevBubble = bubble?.visibility
        val prevBanner = taskBanner?.visibility
        bubble?.visibility = View.INVISIBLE
        taskBanner?.visibility = View.INVISIBLE
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        prevBubble?.let { bubble?.visibility = it }
                        prevBanner?.let { taskBanner?.visibility = it }
                        val buffer = screenshot.hardwareBuffer
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            if (hwBitmap == null) {
                                onDone(null)
                                return
                            }
                            val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()
                            val targetW = 540
                            val targetH = (swBitmap.height * (targetW.toFloat() / swBitmap.width)).toInt().coerceAtLeast(1)
                            val scaled = Bitmap.createScaledBitmap(swBitmap, targetW, targetH, true)
                            if (scaled !== swBitmap) swBitmap.recycle()
                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 60, out)
                            scaled.recycle()
                            onDone(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                        } catch (_: Exception) {
                            onDone(null)
                        } finally {
                            buffer.close()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        prevBubble?.let { bubble?.visibility = it }
                        prevBanner?.let { taskBanner?.visibility = it }
                        onDone(null)
                    }
                }
            )
        } catch (_: Exception) {
            prevBubble?.let { bubble?.visibility = it }
            prevBanner?.let { taskBanner?.visibility = it }
            onDone(null)
        }
    }

    fun tap(label: String): Boolean {
        val root = rootInActiveWindow ?: return false
        var exactClickable: AccessibilityNodeInfo? = null
        var partialClickable: AccessibilityNodeInfo? = null
        var anyMatch: AccessibilityNodeInfo? = null

        fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            var cur: AccessibilityNodeInfo? = node
            while (cur != null) {
                if (cur.isClickable) return cur
                cur = cur.parent
            }
            return null
        }

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || exactClickable != null) return
            val text = node.text?.toString()?.trim()
            val desc = node.contentDescription?.toString()?.trim()
            val candidates = listOfNotNull(text, desc)
            for (candidate in candidates) {
                if (candidate.equals(label, ignoreCase = true)) {
                    val clickable = clickableAncestor(node)
                    if (clickable != null) {
                        exactClickable = clickable
                        return
                    } else if (anyMatch == null) {
                        anyMatch = node
                    }
                } else if (candidate.contains(label, ignoreCase = true)) {
                    val clickable = clickableAncestor(node)
                    if (clickable != null && partialClickable == null) {
                        partialClickable = clickable
                    } else if (anyMatch == null) {
                        anyMatch = node
                    }
                }
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }

        visit(root, 0)
        val target = exactClickable ?: partialClickable ?: anyMatch ?: return false
        if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val rect = Rect()
        target.getBoundsInScreen(rect)
        return if (rect.width() > 0 && rect.height() > 0) {
            dispatchTap(rect.centerX().toFloat(), rect.centerY().toFloat())
        } else {
            false
        }
    }

    fun typeText(text: String, submit: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = if (focused != null && focused.isEditable) focused else findFirstEditable(root, 0) ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (setOk && submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            mainHandler.postDelayed({
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }, 150L)
        }
        return setOk
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 22) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            findFirstEditable(node.getChild(i), depth + 1)?.let { return it }
        }
        return null
    }

    fun scroll(forward: Boolean): Boolean {
        fun find(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 22) return null
            if (node.isScrollable) return node
            for (i in 0 until node.childCount) find(node.getChild(i), depth + 1)?.let { return it }
            return null
        }
        val node = find(rootInActiveWindow, 0)
        if (node != null && node.performAction(
                if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            )
        ) {
            return true
        }
        return swipeDirection(if (forward) "up" else "down")
    }
}
