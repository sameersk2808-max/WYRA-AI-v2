package com.wyra.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.openwakeword.OpenWakeWord

class WakeService : Service() {

    companion object {
        private const val TAG = "WYRA_WAKE"
        private const val CHANNEL_ID = "wyra_wake_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_PAUSE_FOR_SESSION = "com.wyra.ai.ACTION_PAUSE_FOR_SESSION"
        const val ACTION_RESUME_AFTER_SESSION = "com.wyra.ai.ACTION_RESUME_AFTER_SESSION"
        const val ACTION_START_SESSION = "com.wyra.ai.ACTION_START_SESSION"
        const val EXTRA_WAKE_TRIGGER = "wake_trigger"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var offlineWakeDetector: OpenWakeWord? = null

    @Volatile
    private var detectionRunning = false

    @Volatile
    private var sessionPausedForJarvis = false

    private var restartRunnable: Runnable? = null
    private var startupWatchdog: Runnable? = null
    private var consecutiveErrors = 0

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundCompat("Starting microphone...")
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        if (action == ACTION_RESUME_AFTER_SESSION ||
            action == JarvisSessionService.ACTION_STOP_SESSION
        ) {
            Log.d(TAG, "Resuming Hey WYRA wake detection after Stop")
            sessionPausedForJarvis = false
            detectionRunning = false
            stopDetectorSafely()
            startForegroundCompat("Starting microphone...")
            restartWakeDetection(1400L)
            return START_STICKY
        }

        if (action == ACTION_PAUSE_FOR_SESSION) {
            Log.d(TAG, "Pausing wake detection for active Jarvis session")
            sessionPausedForJarvis = true
            detectionRunning = false
            cancelScheduledRestart()
            stopDetectorSafely()
            startForegroundCompat("Jarvis active")
            return START_STICKY
        }

        if (!detectionRunning && !sessionPausedForJarvis) {
            startWakeDetection()
        }
        return START_STICKY
    }

    private fun startWakeDetection() {
        cancelScheduledRestart()
        if (detectionRunning || sessionPausedForJarvis) return

        mainHandler.post {
            if (sessionPausedForJarvis) return@post
            try {
                stopDetectorSafely()

                // True offline keyword spotting: bundled ONNX "Hey Jarvis" model.
                // Audio stays on-device; no Android SpeechRecognizer/network request.
                val detector = OpenWakeWord.Builder(this)
                    .setModel(OpenWakeWord.BuiltInModel.HEY_JARVIS)
                    .setThreshold(0.5f)
                    .setDebounceMs(2500L)
                    .build()

                offlineWakeDetector = detector
                detectionRunning = true
                startForegroundCompat("Starting microphone...")
                detector.start { score ->
                    Log.d(TAG, "Offline Hey Jarvis score=$score")
                    if (detectionRunning && !sessionPausedForJarvis) {
                        onWakeWordDetected("Hey Jarvis")
                    }
                }
                // OpenWakeWord starts its audio thread asynchronously. Verify
                // Android has an active recording before reporting "Mic ON".
                scheduleMicrophoneStartupCheck()
                Log.d(TAG, "OpenWakeWord HEY_JARVIS startup requested (offline ONNX)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start offline Hey Jarvis detector", e)
                detectionRunning = false
                stopDetectorSafely()
                startForegroundCompat("Wake model failed to start")
                restartWakeDetection(5000L)
            }
        }
    }

    private fun scheduleMicrophoneStartupCheck() {
        startupWatchdog?.let { mainHandler.removeCallbacks(it) }
        val check = Runnable {
            startupWatchdog = null
            if (!detectionRunning || sessionPausedForJarvis) return@Runnable
            val micActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    audioManager.activeRecordingConfigurations.isNotEmpty()
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to verify active microphone", e)
                    false
                }
            } else {
                true
            }
            if (micActive) {
                startForegroundCompat("Mic ON · Say 'Hey Jarvis'")
                Log.d(TAG, "Android reports an active microphone recording")
            } else {
                Log.e(TAG, "Wake detector did not acquire the microphone; restarting")
                detectionRunning = false
                stopDetectorSafely()
                startForegroundCompat("Microphone not active · retrying")
                restartWakeDetection(5000L)
            }
        }
        startupWatchdog = check
        mainHandler.postDelayed(check, 3000L)
    }

    fun onWakeWordDetected(trigger: String = "Hey WYRA") {
        if (sessionPausedForJarvis) return
        Log.d(TAG, "Wake word detected: $trigger")

        sessionPausedForJarvis = true
        detectionRunning = false
        cancelScheduledRestart()
        stopDetectorSafely()
        startForegroundCompat("Jarvis listening...")

        val sessionIntent = Intent(this, JarvisSessionService::class.java).apply {
            action = ACTION_START_SESSION
            putExtra(EXTRA_WAKE_TRIGGER, trigger)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(sessionIntent)
            } else {
                startService(sessionIntent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch JarvisSessionService", e)
            sessionPausedForJarvis = false
            restartWakeDetection(1500L)
        }
    }

    private fun restartWakeDetection(delayMs: Long) {
        cancelScheduledRestart()
        val runnable = Runnable {
            if (!sessionPausedForJarvis) {
                startWakeDetection()
            }
        }
        restartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelScheduledRestart() {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    private fun stopDetectorSafely() {
        startupWatchdog?.let { mainHandler.removeCallbacks(it) }
        startupWatchdog = null
        try {
            offlineWakeDetector?.stop()
            offlineWakeDetector?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Offline detector cleanup failed", e)
        }
        offlineWakeDetector = null
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WyraAI:WakeLock").apply {
                acquire(60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.e(TAG, "WakeLock failed", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Wyra Wake Service",
                NotificationManager.IMPORTANCE_LOW
            )
            // Wake-service status updates must stay silent; repeated recognition
            // restarts should not produce notification sounds or vibration.
            channel.setSound(null, null)
            channel.enableVibration(false)
            channel.setShowBadge(false)
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun startForegroundCompat(statusText: String) {
        val notification = buildNotification(statusText)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("WYRA AI")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cancelScheduledRestart()
        stopDetectorSafely()
        releaseWakeLock()
        detectionRunning = false
        super.onDestroy()
    }
}
