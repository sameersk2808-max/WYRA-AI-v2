
package com.wyra.ai

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import kotlin.math.sin

class FloatingOrbController(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var orbView: OrbView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun show(state: String) {
        handler.post {
            try {
                if (!Settings.canDrawOverlays(context)) {
                    Log.e("WYRA_ORB", "Overlay permission missing")
                    return@post
                }

                val existing = orbView
                if (existing != null) {
                    existing.setState(state)
                    existing.visibility = View.VISIBLE
                    return@post
                }

                val density = context.resources.displayMetrics.density
                val size = (150 * density).toInt()

                val type =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    } else {
                        @Suppress("DEPRECATION")
                        WindowManager.LayoutParams.TYPE_PHONE
                    }

                val params = WindowManager.LayoutParams(
                    size,
                    size,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.CENTER
                    x = 0
                    y = 0
                }

                val view = OrbView(context)
                view.setState(state)

                view.setOnTouchListener { v, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            view.touchX = event.rawX
                            view.touchY = event.rawY
                            true
                        }

                        MotionEvent.ACTION_MOVE -> {
                            val dx = event.rawX - view.touchX
                            val dy = event.rawY - view.touchY

                            view.touchX = event.rawX
                            view.touchY = event.rawY

                            params.x += dx.toInt()
                            params.y += dy.toInt()

                            try {
                                windowManager.updateViewLayout(v, params)
                            } catch (e: Exception) {
                                Log.e("WYRA_ORB", "Move failed", e)
                            }
                            true
                        }

                        else -> true
                    }
                }

                windowManager.addView(view, params)

                orbView = view
                layoutParams = params

                Log.d("WYRA_ORB", "Floating circle displayed")

            } catch (e: Exception) {
                Log.e("WYRA_ORB", "Cannot display floating circle", e)
                orbView = null
                layoutParams = null
            }
        }
    }

    fun hide() {
        handler.post {
            removeOrb()
        }
    }

    private fun removeOrb() {
        try {
            orbView?.let {
                it.stopAnimation()
                windowManager.removeView(it)
            }
        } catch (e: Exception) {
            Log.e("WYRA_ORB", "Remove failed", e)
        }

        orbView = null
        layoutParams = null
    }

    fun destroy() {
        handler.post {
            removeOrb()
        }
    }

    private class OrbView(context: Context) : View(context) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var phase = 0f
        private var state = "LISTENING"

        var touchX = 0f
        var touchY = 0f

        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
        }

        init {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            animator.start()
        }

        fun setState(value: String) {
            state = value.uppercase()
            invalidate()
        }

        fun stopAnimation() {
            animator.cancel()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            val cx = width / 2f
            val cy = height / 2f
            val radius = width * 0.30f

            val color = when (state) {
                "PROCESSING" -> Color.rgb(160, 80, 255)
                "SPEAKING" -> Color.rgb(0, 255, 140)
                else -> Color.rgb(0, 220, 255)
            }

            val pulse = (sin(phase * 6.28).toFloat() + 1f) / 2f

            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx, cy, radius * 1.85f,
                color, Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius * 1.85f, paint)
            paint.shader = null

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f
            paint.color = color
            paint.alpha = 130
            canvas.drawCircle(cx, cy, radius + 9f + pulse * 3f, paint)

            paint.strokeWidth = 1.5f
            paint.alpha = 90
            canvas.drawCircle(cx, cy, radius + 15f + pulse * 2f, paint)

            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(4, 17, 38)
            paint.alpha = 250
            canvas.drawCircle(cx, cy, radius, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f
            paint.color = color
            paint.alpha = 255
            canvas.drawCircle(cx, cy, radius - 1f, paint)

            paint.style = Paint.Style.FILL
            paint.color = color
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = android.graphics.Typeface.create(
                "sans-serif",
                android.graphics.Typeface.BOLD
            )
            paint.textSize = radius * 0.95f

            canvas.drawText("W", cx, cy + radius * 0.12f, paint)

            paint.textSize = 8f * resources.displayMetrics.density
            paint.alpha = 230
            canvas.drawText(state, cx, cy + radius * 0.65f, paint)
        }
    }
}
