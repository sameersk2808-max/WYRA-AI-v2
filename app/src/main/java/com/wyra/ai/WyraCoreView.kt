package com.wyra.ai

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class WyraCoreView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var angle = 0f
    private var pulse = 1f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#22D3EE")
    }
    private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#3B82F6")
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#67E8F9")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E0F2FE")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        letterSpacing = 0.18f
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.22f
    }

    private val rotAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 7000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            invalidate()
        }
    }

    private val pulseAnimator = ValueAnimator.ofFloat(0.95f, 1.07f).apply {
        duration = 1600L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            pulse = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rotAnimator.start()
        pulseAnimator.start()
    }

    override fun onDetachedFromWindow() {
        rotAnimator.cancel()
        pulseAnimator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy) * 0.78f

        glowPaint.shader = RadialGradient(
            cx, cy, radius * pulse,
            intArrayOf(
                Color.parseColor("#6606B6D4"),
                Color.parseColor("#221D4ED8"),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius * pulse, glowPaint)

        canvas.save()
        canvas.rotate(angle, cx, cy)
        canvas.drawCircle(cx, cy, radius * 0.92f, outerRingPaint)
        for (i in 0 until 6) {
            val rad = Math.toRadians((i * 60.0))
            val dx = cx + (cos(rad) * radius * 0.92f).toFloat()
            val dy = cy + (sin(rad) * radius * 0.92f).toFloat()
            canvas.drawCircle(dx, dy, 5f, dotPaint)
        }
        canvas.restore()

        canvas.save()
        canvas.rotate(-angle * 0.6f, cx, cy)
        canvas.drawCircle(cx, cy, radius * 0.72f, innerRingPaint)
        canvas.restore()

        textPaint.textSize = radius * 0.34f
        subTextPaint.textSize = radius * 0.12f
        canvas.drawText("WYRA", cx, cy + (textPaint.textSize * 0.25f), textPaint)
        canvas.drawText("AI CORE", cx, cy + (radius * 0.45f), subTextPaint)
    }
}
