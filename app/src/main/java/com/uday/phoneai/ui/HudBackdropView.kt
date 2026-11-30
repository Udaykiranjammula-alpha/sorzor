package com.uday.phoneai.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** Renders subtle atmospheric nebula lighting, tactical grid lines, and HUD corner brackets. */
class HudBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(14, 0, 229, 255)
        strokeWidth = 1f
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 0, 229, 255)
        strokeWidth = 2.2f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Deep cosmic gradient base
        canvas.drawColor(Color.rgb(3, 7, 18))

        // Upper-center ambient cyan-indigo nebula glow behind the Sorzor core
        bgPaint.shader = RadialGradient(
            w * 0.5f, h * 0.28f, w * 0.78f,
            intArrayOf(
                Color.argb(46, 0, 190, 255),
                Color.argb(20, 30, 64, 175),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        bgPaint.shader = null

        // Subtle tactical coordinate grid
        val step = 44f * resources.displayMetrics.density
        var x = step
        while (x < w) {
            canvas.drawLine(x, 0f, x, h, gridPaint)
            x += step
        }
        var y = step
        while (y < h) {
            canvas.drawLine(0f, y, w, y, gridPaint)
            y += step
        }

        // Corner HUD framing brackets
        val pad = 10f * resources.displayMetrics.density
        val len = 16f * resources.displayMetrics.density
        // Top-left
        canvas.drawLine(pad, pad, pad + len, pad, bracketPaint)
        canvas.drawLine(pad, pad, pad, pad + len, bracketPaint)
        // Top-right
        canvas.drawLine(w - pad - len, pad, w - pad, pad, bracketPaint)
        canvas.drawLine(w - pad, pad, w - pad, pad + len, bracketPaint)
        // Bottom-left
        canvas.drawLine(pad, h - pad, pad + len, h - pad, bracketPaint)
        canvas.drawLine(pad, h - pad - len, pad, h - pad, bracketPaint)
        // Bottom-right
        canvas.drawLine(w - pad - len, h - pad, w - pad, h - pad, bracketPaint)
        canvas.drawLine(w - pad, h - pad - len, w - pad, h - pad, bracketPaint)
    }
}
