package com.wyra.ai

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class JarvisOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var overlayView: View? = null
    private var statusText: TextView? = null
    private var micDot: View? = null
    private var pulseAnimator: ObjectAnimator? = null
    private var isShowing = false

    fun show(initialText: String = "Listening...") {
        mainHandler.post {
            if (isShowing) {
                updateText(initialText)
                return@post
            }

            val pillContainer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(10), dp(18), dp(10))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E612151C"))
                    cornerRadius = dp(28).toFloat()
                    setStroke(dp(1), Color.parseColor("#33FFFFFF"))
                }
            }

            val dot = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                    rightMargin = dp(10)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#00E5FF"))
                }
            }

            val text = TextView(context).apply {
                text = initialText
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 1
            }

            // Tapping the persistent WYRA pill resumes the microphone after Stop.
            pillContainer.setOnClickListener {
                try {
                    val resume = android.content.Intent(context, JarvisSessionService::class.java).apply {
                        action = JarvisSessionService.ACTION_RESUME_LISTENING
                    }
                    context.startService(resume)
                } catch (_: Exception) {
                }
            }

            pillContainer.addView(dot)
            pillContainer.addView(text)

            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(28)
            }

            try {
                windowManager.addView(pillContainer, params)
                overlayView = pillContainer
                statusText = text
                micDot = dot
                isShowing = true
                startPulseAnimation()
            } catch (_: Exception) {
                isShowing = false
            }
        }
    }

    fun updateText(text: String) {
        mainHandler.post {
            statusText?.text = text
        }
    }

    fun hide() {
        mainHandler.post {
            pulseAnimator?.cancel()
            pulseAnimator = null
            overlayView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            overlayView = null
            statusText = null
            micDot = null
            isShowing = false
        }
    }

    private fun startPulseAnimation() {
        val target = micDot ?: return
        pulseAnimator?.cancel()
        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.35f, 1f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.35f, 1f)
        val alpha = PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.45f, 1f)
        pulseAnimator = ObjectAnimator.ofPropertyValuesHolder(target, scaleX, scaleY, alpha).apply {
            duration = 950
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }
}
