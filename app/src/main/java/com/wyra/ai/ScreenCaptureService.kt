package com.wyra.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import android.util.Base64

class ScreenCaptureService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "screen_result_code"
        const val EXTRA_RESULT_DATA = "screen_result_data"
        const val EXTRA_PROMPT = "screen_prompt"
        const val EXTRA_VISION_REPLY = "com.wyra.ai.EXTRA_VISION_REPLY"
        const val ACTION_ANALYZE_ONCE = "com.wyra.ai.ACTION_ANALYZE_SCREEN_ONCE"
        private const val CHANNEL_ID = "wyra_screen_capture"
        private const val NOTIFICATION_ID = 202
        private const val CAPTURE_INTERVAL_MS = 5000L
        private const val PROXY_URL = "https://script.google.com/macros/s/AKfycbwaMwXRitzJcMVbcvWJ3_scKsIcbgE35TzMPeqxEUPuTvl4TRDNNp3ht2v5w5GeQabB/exec"
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null
    private var lastCaptureAt = 0L
    private var lastFingerprint = 0L
    @Volatile private var requestInFlight = false
    @Volatile private var stopped = false
    @Volatile private var pendingPrompt: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ANALYZE_ONCE) {
            pendingPrompt = intent.getStringExtra(EXTRA_PROMPT).orEmpty().take(1200)
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY
        pendingPrompt = intent?.getStringExtra(EXTRA_PROMPT).orEmpty().take(1200)
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("WYRA")
            .setContentText("WYRA is watching your screen. Tap STOP in WYRA to stop sharing.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(NOTIFICATION_ID, notification)

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultData == null || resultCode == 0) {
            stopMonitoring()
            return START_NOT_STICKY
        }
        startMonitoring(resultCode, resultData)
        return START_NOT_STICKY
    }

    private fun startMonitoring(resultCode: Int, resultData: Intent) {
        try {
            worker = HandlerThread("WyraScreenMonitor").also { it.start() }
            handler = Handler(worker!!.looper)
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            val width = metrics.widthPixels
            val height = metrics.heightPixels
            imageReader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 3)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopMonitoring() }
            }, handler)
            // Passive monitoring only: drain frames to keep the projection alive.
            // Never analyze, upload, announce, or speak about screen changes automatically.
            // Screen content is read only when the user explicitly asks WYRA.
            imageReader?.setOnImageAvailableListener({ reader ->
                val frame = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val prompt = pendingPrompt
                    if (prompt.isNotBlank() && !requestInFlight && !stopped) {
                        pendingPrompt = ""
                        requestInFlight = true
                        val bitmap = imageToBitmap(frame, width, height)
                        val bytes = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 65, bytes)
                        bitmap.recycle()
                        val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
                        sendToAI(prompt, encoded)
                    }
                } catch (_: Exception) {
                    requestInFlight = false
                } finally {
                    frame.close()
                }
            }, handler)
            virtualDisplay = projection?.createVirtualDisplay(
                "WYRA-Screen-Monitor", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader?.surface, null, handler
            )
        } catch (_: Exception) {
            stopMonitoring()
        }
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width
        val padded = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        val bitmap = Bitmap.createBitmap(padded, 0, 0, width, height)
        padded.recycle()
        return if (width > 960) {
            val scaled = Bitmap.createScaledBitmap(bitmap, 960, height * 960 / width, true)
            bitmap.recycle()
            scaled
        } else bitmap
    }

    private fun fingerprint(bitmap: Bitmap): Long {
        var hash = 1125899906842597L
        val stepX = (bitmap.width / 32).coerceAtLeast(1)
        val stepY = (bitmap.height / 32).coerceAtLeast(1)
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                hash = hash * 31 + bitmap.getPixel(x, y)
                x += stepX
            }
            y += stepY
        }
        return hash
    }

    private fun sendToAI(prompt: String, base64: String) {
        Thread {
            var reply = ""
            try {
                reply = GeminiVault.generate(this, prompt.take(1200), "English", base64)
            } catch (e: Exception) {
                reply = "Gemini screen analysis failed: ${e.message?.take(160) ?: "request error"}"
            } finally {
                requestInFlight = false
            }
            if (!stopped && reply.isNotBlank()) {
                val update = Intent(MainActivity.ACTION_SCREEN_ANALYSIS).apply {
                    setPackage(packageName)
                    putExtra(EXTRA_VISION_REPLY, reply)
                }
                sendBroadcast(update)
            }
        }.start()
    }

    private fun stopMonitoring() {
        if (stopped) return
        stopped = true
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        worker?.quitSafely()
        worker = null
        handler = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "WYRA Screen Monitoring", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopMonitoring()
        super.onDestroy()
    }
}
