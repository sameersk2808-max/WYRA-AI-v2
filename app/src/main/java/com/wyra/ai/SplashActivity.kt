package com.wyra.ai

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView

class SplashActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        val heroImage = findViewById<ImageView>(R.id.wyraHeroImage)
        val glowOverlay = findViewById<View>(R.id.wyraGlowOverlay)

        heroImage.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1.06f)
            .scaleY(1.06f)
            .setDuration(1800L)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .start()

        glowOverlay.animate()
            .alpha(0.95f)
            .setDuration(1400L)
            .setStartDelay(250L)
            .withEndAction {
                glowOverlay.animate()
                    .alpha(0.45f)
                    .setDuration(900L)
                    .start()
            }
            .start()

        Handler(Looper.getMainLooper()).postDelayed({
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }, 3000L)
    }
}
