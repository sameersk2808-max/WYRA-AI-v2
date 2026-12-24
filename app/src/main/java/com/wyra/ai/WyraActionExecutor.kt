package com.wyra.ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object WyraActionExecutor {

    private var serviceRef: AccessibilityService? = null
    private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val blockedKeywords = listOf(
        "pay", "purchase", "buy now", "checkout", "place order",
        "delete", "uninstall", "remove", "send money", "transfer",
        "confirm payment", "upi pin"
    )

    fun bindService(service: AccessibilityService) {
        serviceRef = service
        appContext = service.applicationContext
    }

    fun unbindService(service: AccessibilityService) {
        if (serviceRef === service) {
            serviceRef = null
        }
    }

    fun isServiceEnabled(): Boolean = serviceRef != null || WyraAccessibilityService.instance != null

    private fun activeService(): AccessibilityService? = serviceRef ?: WyraAccessibilityService.instance

    private fun activeContext(fallback: Context): Context = appContext ?: fallback.applicationContext

    fun execute(action: WyraAgentAction, fallbackContext: Context? = null): String {
        val baseCtx = appContext ?: fallbackContext?.applicationContext
            ?: return "Accessibility service not ready. Enable WYRA in Settings."
        val ctx = activeContext(baseCtx)

        return when (action.type.uppercase(Locale.ROOT)) {
            "TAKE_SCREENSHOT" -> takeScreenshot(ctx)
            "FOLLOW_USER" -> followInstagramUser(ctx, action.value)
            "CLICK_RESULT" -> clickSearchResult(action.value.toIntOrNull() ?: 1)
            "PLAY_STORE_SEARCH" -> searchInPlayStore(ctx, action.value)
            "OPEN_SPLIT_APPS" -> {
                val parts = action.value.split("|", limit = 2)
                openSplitApps(ctx, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" })
            }
            "SPOTIFY_PLAY" -> playSpotifySong(ctx, action.value)
            "CAMERA_TORCH_PHOTO" -> openCameraWithTorch(ctx)
            "POST_STORY_STATUS" -> {
                val parts = action.value.split("|", limit = 2)
                postLatestMediaToStoryOrStatus(
                    ctx,
                    parts.getOrElse(0) { "whatsapp" },
                    parts.getOrElse(1) { "status" }
                )
            }
            "SET_REMINDER_ALARM" -> {
                val parts = action.value.split("|", limit = 3)
                val hour = parts.getOrElse(0) { "19" }.toIntOrNull() ?: 19
                val minute = parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0
                val label = parts.getOrElse(2) { "Reminder" }
                setReminderAndAlarm(ctx, hour, minute, label)
            }
            "CALL_CONTACT" -> callContactByName(ctx, action.value)
            "SMART_CLICK" -> smartClick(action.value)
            "GO_BACK" -> {
                val svc = activeService() ?: return "Accessibility service OFF."
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                "Went back."
            }
            "SCROLL" -> {
                val svc = activeService() ?: return "Accessibility service OFF."
                val dir = action.direction.ifBlank { action.value }
                val actionId = if (dir.equals("up", true)) {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                val root = svc.rootInActiveWindow ?: return "Screen not readable."
                if (findAndScroll(root, actionId)) "Scrolled $dir." else "Nothing more to scroll."
            }
            "TORCH_ON" -> setTorch(ctx, true)
            "TORCH_OFF" -> setTorch(ctx, false)
            "LOCAL_TIME" -> "Current time is ${SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())}."
            "LOCAL_BATTERY" -> {
                val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val direct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val pct = if (direct >= 0) direct else {
                    val battery = ctx.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                    if (level >= 0 && scale > 0) (level * 100 / scale) else -1
                }
                if (pct >= 0) "Battery is at $pct percent." else "Unable to read battery level."
            }
            "DOUBT_DISTANCE" -> {
                val parts = action.value.split("|", limit = 2)
                val from = parts.getOrElse(0) { "Suryapet" }.ifBlank { "Suryapet" }
                val to = parts.getOrElse(1) { "Hyderabad" }.ifBlank { "Hyderabad" }
                "Please open Maps directions from your current location to " + action.value.ifBlank { "Hyderabad" } + " to see the live route distance and traffic."
            }
            else -> "Unsupported action: ${action.type}"
        }
    }

    private fun takeScreenshot(ctx: Context): String {
        val svc = activeService()
        if (svc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                ctx.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            screenshot.hardwareBuffer.close()
                            if (bmp != null) {
                                val dir = File(ctx.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
                                FileOutputStream(File(dir, "wyra_${System.currentTimeMillis()}.png")).use {
                                    bmp.compress(Bitmap.CompressFormat.PNG, 95, it)
                                }
                                bmp.recycle()
                                notifySessionResult(ctx, "Screenshot saved in WYRA/screenshots.")
                            } else {
                                notifySessionResult(ctx, "Screenshot failed: Android did not provide an image.")
                            }
                        } catch (_: Exception) {
                            notifySessionResult(ctx, "Screenshot could not be saved.")
                        }
                    }
                    override fun onFailure(errorCode: Int) {
                        notifySessionResult(ctx, "Screenshot failed. Check WYRA Accessibility permission and try again.")
                    }
                }
            )
            return "Taking screenshot..."
        }
        return "Enable Accessibility Service (Android 11+) for screenshot capture."
    }

    private fun notifySessionResult(ctx: Context, message: String) {
        try {
            val intent = Intent(ctx, JarvisSessionService::class.java).apply {
                action = JarvisSessionService.ACTION_COMMAND_RESULT
                putExtra(JarvisSessionService.EXTRA_RESULT_TEXT, message)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(intent)
            else ctx.startService(intent)
        } catch (_: Exception) { }
    }

    private fun followInstagramUser(ctx: Context, rawId: String): String {
        val username = rawId.trim().removePrefix("@")
        if (username.isBlank()) return "Please tell the Instagram ID name."

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/_u/$username/")).apply {
            setPackage("com.instagram.android")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(intent)
        } catch (_: Exception) {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/$username/")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }

        mainHandler.postDelayed({
            val root = activeService()?.rootInActiveWindow ?: return@postDelayed
            val followNode = findNodeByText(root, listOf("follow", "follow back"))
            if (followNode != null) clickNodeSafely(followNode)
        }, 3200L)

        return "Opening @$username on Instagram."
    }

    private fun clickSearchResult(index: Int): String {
        val svc = activeService() ?: return "Accessibility service OFF."
        val root = svc.rootInActiveWindow ?: return "Accessibility service OFF."
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectClickableResultNodes(root, candidates)
        val target = candidates.getOrNull((index - 1).coerceAtLeast(0)) ?: return "Result #$index not found."
        if (isBlocked(target)) return "Blocked for safety."
        clickNodeSafely(target)
        return "Opened result #$index."
    }

    private fun searchInPlayStore(ctx: Context, query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "Tell the app name to search."
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=${Uri.encode(q)}&c=apps")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (_: Exception) {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=${Uri.encode(q)}&c=apps")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
        mainHandler.postDelayed({
            val svc = activeService() ?: return@postDelayed
            val root = svc.rootInActiveWindow ?: return@postDelayed
            val edit = findEditableNode(root)
            if (edit != null) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, q)
                }
                edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
            }
        }, 2400L)
        return "Searching $q on Play Store."
    }

    private fun openSplitApps(ctx: Context, appA: String, appB: String): String {
        val pkgA = resolvePackage(ctx, appA) ?: return "App '$appA' not found."
        val pkgB = resolvePackage(ctx, appB) ?: return "App '$appB' not found."

        val intentA = ctx.packageManager.getLaunchIntentForPackage(pkgA)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        } ?: return "Cannot launch $appA."

        val intentB = ctx.packageManager.getLaunchIntentForPackage(pkgB)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        } ?: return "Cannot launch $appB."

        try {
            ctx.startActivity(intentA)
        } catch (_: Exception) {
            return "Could not open $appA."
        }
        mainHandler.postDelayed({
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    activeService()?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                }
                ctx.startActivity(intentB)
            } catch (_: Exception) { }
        }, 700L)

        return "Opening $appA first, then requesting split screen with $appB. Android may restrict split screen for some apps."
    }

    private fun playSpotifySong(ctx: Context, song: String): String {
        val q = song.trim()
        if (q.isEmpty()) return "Tell the song name."
        val uri = Uri.parse("spotify:search:${Uri.encode(q)}")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.spotify.music")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            ctx.startActivity(intent)
        } catch (_: Exception) {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/${Uri.encode(q)}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
        mainHandler.postDelayed({
            val root = activeService()?.rootInActiveWindow ?: return@postDelayed
            val playNode = findNodeByText(root, listOf("play", "shuffle play"))
            if (playNode != null) clickNodeSafely(playNode)
        }, 3200L)
        return "Playing $q on Spotify."
    }

    private fun openCameraWithTorch(ctx: Context): String {
        setTorch(ctx, true)
        val camIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(camIntent)
        mainHandler.postDelayed({
            val root = activeService()?.rootInActiveWindow ?: return@postDelayed
            val shutter = findNodeByText(root, listOf("shutter", "take picture", "capture"))
            if (shutter != null) clickNodeSafely(shutter)
        }, 2400L)
        return "Flashlight on and opening camera."
    }

    private fun postLatestMediaToStoryOrStatus(ctx: Context, platform: String, target: String): String {
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val uri = ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(0)
                Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
            } else null
        } ?: return "No photo found in gallery."

        val pkg = if (platform.contains("insta")) "com.instagram.android" else "com.whatsapp"
        val shareIntent = if (platform.contains("insta")) {
            Intent("com.instagram.share.ADD_TO_STORY").apply {
                setDataAndType(uri, "image/*")
                putExtra(Intent.EXTRA_STREAM, uri)
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return try {
            ctx.startActivity(shareIntent)
            "Share composer opened with your latest photo. Review it and tap Share yourself to post to $target."
        } catch (_: Exception) {
            "Unable to open $platform for $target."
        }
    }

    private fun setReminderAndAlarm(ctx: Context, hour: Int, minute: Int, label: String): String {
        if (hour !in 0..23 || minute !in 0..59) return "That reminder time is not valid."
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (before(Calendar.getInstance())) add(Calendar.DAY_OF_YEAR, 1)
        }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            ctx,
            (hour * 100 + minute),
            Intent(ctx, WyraReminderReceiver::class.java).putExtra("label", label),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
                } catch (_: SecurityException) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
                }
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            }
            val timeText = String.format(Locale.US, "%02d:%02d", hour, minute)
            "Reminder set for $timeText: $label."
        } catch (_: Exception) {
            "I couldn't schedule that reminder. Check alarm permissions in Android settings."
        }
    }

    private fun resolvePackage(ctx: Context, query: String): String? {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.contains("chrome") || q.contains("chorme")) return "com.android.chrome"
        if (q.contains("youtube")) return "com.google.android.youtube"
        if (q.contains("instagram")) return "com.instagram.android"
        if (q.contains("whatsapp")) return "com.whatsapp"
        if (q.contains("spotify")) return "com.spotify.music"

        val pm = ctx.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        return apps.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase(Locale.ROOT)
            val pkg = info.activityInfo.packageName.lowercase(Locale.ROOT)
            label.contains(q) || pkg.contains(q)
        }?.activityInfo?.packageName
    }

    private fun callContactByName(ctx: Context, name: String): String {
        val cursor = ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$name%"),
            null
        )
        var number: String? = null
        cursor?.use { if (it.moveToFirst()) number = it.getString(0) }
        if (number.isNullOrBlank()) return "Contact '$name' not found."
        ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Found $name. Review the number and tap Call in the phone app to confirm."
    }

    private fun smartClick(label: String): String {
        val svc = activeService() ?: return "Accessibility service OFF."
        val root = svc.rootInActiveWindow ?: return "Accessibility service OFF."
        val target = findNodeByText(root, listOf(label.lowercase(Locale.ROOT))) ?: return "Could not find '$label'."
        if (isBlocked(target)) return "Blocked for safety."
        clickNodeSafely(target)
        return "Clicked $label."
    }

    private fun setTorch(ctx: Context, enabled: Boolean): String {
        return try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull() ?: return "No camera torch."
            cm.setTorchMode(camId, enabled)
            if (enabled) "Torch turned on." else "Torch turned off."
        } catch (_: Exception) {
            "Unable to control torch."
        }
    }

    private fun isBlocked(node: AccessibilityNodeInfo): Boolean {
        val text = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: ""))
            .lowercase(Locale.ROOT)
        return blockedKeywords.any { text.contains(it) }
    }

    private fun clickNodeSafely(node: AccessibilityNodeInfo) {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable) {
                cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return
            }
            cur = cur.parent
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val svc = activeService() ?: return
        val path = Path().apply { moveTo(rect.exactCenterX(), rect.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        svc.dispatchGesture(gesture, null, null)
    }

    private fun findNodeByText(root: AccessibilityNodeInfo, targets: List<String>): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val text = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: ""))
                .trim().lowercase(Locale.ROOT)
            if (text.isNotEmpty() && targets.any { text == it || text.contains(it) }) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun collectClickableResultNodes(root: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val rect = Rect()
            n.getBoundsInScreen(rect)
            val txt = n.text?.toString()?.trim() ?: ""
            if (n.isClickable && txt.length >= 4 && rect.width() > 120 && rect.height() > 40) out.add(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isEditable) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun findAndScroll(root: AccessibilityNodeInfo, actionId: Int): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isScrollable && n.performAction(actionId)) return true
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }
}

class WyraReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra("label") ?: "Reminder"
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("reminder_alert", label)
        }
        context.startActivity(launch)
    }
}
