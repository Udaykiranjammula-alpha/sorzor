package com.uday.phoneai.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Cinematic holographic Sorzor core with smooth color transitions, orbiting nodes, and organic audio waveform. */
class JarvisHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

    private var mode: Mode = Mode.IDLE
    private var phase = 0f
    private var audioLevel = 0f
    private var smoothedLevel = 0f
    private var currentR = 0f
    private var currentG = 229f
    private var currentB = 255f
    private val arcRect = RectF()
    private val wavePath = Path()

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5.5f
        strokeCap = Paint.Cap.ROUND
    }
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val arcBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
    }
    private val dashedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
        pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeJoin = Paint.Join.ROUND
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val coreFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        letterSpacing = 0.12f
    }

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 6400L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            smoothedLevel += (audioLevel - smoothedLevel) * 0.26f
            val (tr, tg, tb) = targetRgb()
            currentR += (tr - currentR) * 0.14f
            currentG += (tg - currentG) * 0.14f
            currentB += (tb - currentB) * 0.14f
            invalidate()
        }
    }

    private fun targetRgb(): Triple<Float, Float, Float> = when (mode) {
        Mode.IDLE -> Triple(0f, 229f, 255f)
        Mode.LISTENING -> Triple(0f, 255f, 163f)
        Mode.THINKING -> Triple(96f, 165f, 250f)
        Mode.SPEAKING -> Triple(34f, 211f, 238f)
    }

    fun setMode(newMode: Mode) {
        mode = newMode
        if (newMode == Mode.IDLE) audioLevel = 0f
        invalidate()
    }

    fun setAudioLevel(level: Float) {
        audioLevel = level.coerceIn(0f, 1f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy) * 0.88f
        if (maxR <= 10f) return

        val r = currentR.toInt().coerceIn(0, 255)
        val g = currentG.toInt().coerceIn(0, 255)
        val b = currentB.toInt().coerceIn(0, 255)
        val primary = Color.rgb(r, g, b)

        val speedMul = when (mode) {
            Mode.IDLE -> 1f
            Mode.LISTENING -> 2.1f
            Mode.THINKING -> 3.4f
            Mode.SPEAKING -> 1.8f
        }
        val pulse = if (mode == Mode.IDLE) {
            0.02f * sin(Math.toRadians(phase.toDouble() * 2)).toFloat()
        } else {
            0.045f * sin(Math.toRadians(phase.toDouble() * 4)).toFloat() + smoothedLevel * 0.13f
        }

        // Luminous reactor aura
        glowPaint.shader = RadialGradient(
            cx, cy, maxR * (1.06f + pulse),
            intArrayOf(
                Color.argb(if (mode == Mode.IDLE) 80 else 145, r, g, b),
                Color.argb(26, r, g, b),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, maxR * (1.06f + pulse), glowPaint)
        glowPaint.shader = null

        // Outer hairline
        outerRingPaint.color = Color.argb(80, r, g, b)
        canvas.drawCircle(cx, cy, maxR * 0.97f, outerRingPaint)

        // Sweeping scanner gradient
        val sweepR = maxR * 0.90f
        arcRect.set(cx - sweepR, cy - sweepR, cx + sweepR, cy + sweepR)
        canvas.save()
        canvas.rotate(phase * speedMul, cx, cy)
        sweepPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(Color.TRANSPARENT, Color.argb(45, r, g, b), Color.argb(235, r, g, b)),
            floatArrayOf(0f, 0.72f, 1f)
        )
        canvas.drawOval(arcRect, sweepPaint)
        sweepPaint.shader = null
        canvas.restore()

        // Two orbiting glowing satellite dots on the outer perimeter
        for (offsetDeg in listOf(0f, 180f)) {
            val rad = Math.toRadians((phase * speedMul + offsetDeg).toDouble())
            val nx = cx + (sweepR * cos(rad)).toFloat()
            val ny = cy + (sweepR * sin(rad)).toFloat()
            nodePaint.color = Color.argb(230, 240, 253, 255)
            canvas.drawCircle(nx, ny, maxR * 0.032f, nodePaint)
        }

        // Counter-rotating precision brackets
        val bracketR = maxR * 0.78f
        arcRect.set(cx - bracketR, cy - bracketR, cx + bracketR, cy + bracketR)
        arcBracketPaint.color = Color.argb(200, r, g, b)
        canvas.save()
        canvas.rotate(-phase * speedMul * 1.2f, cx, cy)
        for (startAngle in listOf(14f, 104f, 194f, 284f)) {
            canvas.drawArc(arcRect, startAngle, 58f, false, arcBracketPaint)
        }
        canvas.restore()

        // Smooth closed holographic harmonic waveform ring
        val waveBaseR = maxR * 0.62f
        val waveAmp = when (mode) {
            Mode.LISTENING -> maxR * (0.025f + smoothedLevel * 0.11f)
            Mode.SPEAKING -> maxR * (0.045f + 0.03f * sin(Math.toRadians(phase.toDouble() * 5)).toFloat())
            Mode.THINKING -> maxR * 0.035f
            Mode.IDLE -> maxR * 0.015f
        }
        wavePath.reset()
        val points = 72
        for (i in 0..points) {
            val theta = (i.toFloat() / points) * (2.0 * Math.PI)
            val ripple = sin(theta * 6 + Math.toRadians(phase.toDouble() * 4)) * 0.6 +
                cos(theta * 10 - Math.toRadians(phase.toDouble() * 6)) * 0.4
            val radius = waveBaseR + (waveAmp * ripple).toFloat()
            val px = cx + (radius * cos(theta)).toFloat()
            val py = cy + (radius * sin(theta)).toFloat()
            if (i == 0) wavePath.moveTo(px, py) else wavePath.lineTo(px, py)
        }
        wavePath.close()
        wavePaint.color = Color.argb(210, r, g, b)
        canvas.drawPath(wavePath, wavePaint)

        // Inner dashed orbital ring
        canvas.save()
        canvas.rotate(phase * speedMul * 1.6f, cx, cy)
        dashedRingPaint.color = Color.argb(135, r, g, b)
        canvas.drawCircle(cx, cy, maxR * 0.51f, dashedRingPaint)
        canvas.restore()

        // Core obsidian sphere with inner radial sheen
        val coreR = maxR * (0.43f + pulse * 0.3f)
        coreFillPaint.shader = RadialGradient(
            cx, cy - coreR * 0.25f, coreR * 1.2f,
            intArrayOf(Color.argb(245, 12, 34, 68), Color.argb(245, 4, 11, 24)),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, coreR, coreFillPaint)
        coreFillPaint.shader = null

        outerRingPaint.color = primary
        canvas.drawCircle(cx, cy, coreR, outerRingPaint)

        // Core label
        labelPaint.color = primary
        labelPaint.textSize = maxR * 0.145f
        val text = when (mode) {
            Mode.IDLE -> "SORZOR"
            Mode.LISTENING -> "LISTENING"
            Mode.THINKING -> "SCANNING"
            Mode.SPEAKING -> "SPEAKING"
        }
        canvas.drawText(text, cx, cy + labelPaint.textSize * 0.35f, labelPaint)
    }
}
