package com.wyra.ai

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.os.Bundle
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

class WyraNotificationListenerService : NotificationListenerService(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val recentKeys = LinkedHashSet<String>()
    private var unlockReceiverRegistered = false
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    { announcePendingDigest() }, 1200L
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(applicationContext, this)
        try {
            val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(unlockReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(unlockReceiver, filter)
            }
            unlockReceiverRegistered = true
        } catch (_: Exception) { }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val selected = getSharedPreferences("wyra_app_settings", MODE_PRIVATE)
                .getString("app_language", "en") ?: "en"
            val locale = when (selected) {
                "hi" -> Locale("hi", "IN")
                "te" -> Locale("te", "IN")
                else -> Locale("en", "IN")
            }
            val result = tts?.setLanguage(locale)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.language = Locale.getDefault()
            }
            ttsReady = true
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        val extras: Bundle = n.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (sender.isBlank() || body.isBlank() || isSensitive(sender + " " + body)) return

        val key = sbn.packageName + "|" + sender + "|" + body
        if (!recentKeys.add(key)) return
        if (recentKeys.size > 40) recentKeys.remove(recentKeys.first())

        val prefs = getSharedPreferences("wyra_notification_reader", MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString("pending", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val updated = JSONArray()
        val start = (old.length() - 8).coerceAtLeast(0)
        for (i in start until old.length()) updated.put(old.optJSONObject(i))
        updated.put(JSONObject().put("package", sbn.packageName).put("sender", sender).put("body", body).put("time", System.currentTimeMillis()))
        prefs.edit().putString("pending", updated.toString()).apply()

        // Queue previews until the phone is unlocked; never read them over
        // the lock screen or while the user is watching another app.
    }

    private fun announcePendingDigest() {
        val prefs = getSharedPreferences("wyra_notification_reader", MODE_PRIVATE)
        if (!prefs.getBoolean("auto_read", true) || !ttsReady) return
        val activePackage = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
        if (activePackage == "com.google.android.youtube" || activePackage == "com.instagram.android") return
        val items = try { JSONArray(prefs.getString("pending", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        if (items.length() == 0) return
        val summaries = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val sender = item.optString("sender").trim()
            val body = item.optString("body").trim()
            val packageName = item.optString("package").trim()
            val appName = try {
                val info = packageManager.getApplicationInfo(packageName, 0)
                packageManager.getApplicationLabel(info).toString()
            } catch (_: Exception) { "App notification" }
            if (sender.isNotBlank() && body.isNotBlank()) summaries.add("$appName. $sender: $body")
        }
        if (summaries.isEmpty()) return
        prefs.edit().putString("pending", "[]").apply()
        announce("You have ${summaries.size} new notifications. " + summaries.joinToString(". "))
    }

    private fun isSensitive(value: String): Boolean {
        val s = value.lowercase(Locale.ROOT)
        val patterns = listOf("otp", "one-time password", "verification code", "security code",
            "password", "passcode", "upi", "bank", "debit card", "credit card",
            "transaction", "payment", "account balance", "login code")
        return patterns.any { s.contains(it) } || Regex("\\b\\d{4,8}\\b").containsMatchIn(s)
    }

    private fun announce(message: String) {
        if (!ttsReady || message.isBlank()) return
        tts?.speak(message, TextToSpeech.QUEUE_ADD, null,
            "WYRA_NOTIFICATION_" + System.currentTimeMillis())
    }

    override fun onDestroy() {
        if (unlockReceiverRegistered) {
            try { unregisterReceiver(unlockReceiver) } catch (_: Exception) { }
            unlockReceiverRegistered = false
        }
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }
}
