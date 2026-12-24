package com.wyra.ai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log

class JarvisCommandReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "WYRA_CMD_RCV"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "com.wyra.ai.JARVIS_ACCESSIBILITY_COMMAND") return

        val rawCmd = intent.getStringExtra("command")?.trim().orEmpty()
        if (rawCmd.isEmpty()) return

        val lower = rawCmd.lowercase()
        val acc = WyraAccessibilityService.instance
        val activePkg = acc?.rootInActiveWindow?.packageName?.toString().orEmpty()

        Log.d(TAG, "Received: $rawCmd | activePkg=$activePkg")

        // 1. SPOTIFY routing (don't let "song" hijack it to YouTube)
        if (lower.contains("spotify") || activePkg.contains("spotify")) {
            if (lower.contains("play") || lower.contains("search") || lower.contains("song")) {
                val query = rawCmd
                    .replace(Regex("(?i)\\b(open|spotify|play|search|song|songs|in|on|any)\\b"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .ifBlank { "Telugu hits" }

                val spIntent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(query)}")).apply {
                    `package` = "com.spotify.music"
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                try {
                    context.startActivity(spIntent)
                    sendResult(context, "Searching $query on Spotify")
                } catch (_: Exception) {
                    val webSp = Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/${Uri.encode(query)}")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(webSp)
                    sendResult(context, "Opened Spotify web for $query")
                }
                return
            }
        }

        // 2. PLAY STORE direct search
        if (lower.contains("play store") || activePkg == "com.android.vending") {
            if (lower.contains("search")) {
                val query = rawCmd
                    .replace(Regex("(?i)\\b(open|play store|search|in|on|for)\\b"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (query.isNotEmpty()) {
                    val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=${Uri.encode(query)}")).apply {
                        `package` = "com.android.vending"
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    try {
                        context.startActivity(marketIntent)
                        sendResult(context, "Searching $query in Play Store")
                        return
                    } catch (_: Exception) {
                    }
                }
            }
        }

        // 3. YouTube movie/video search + play first
        val isYouTubeIntent = lower.contains("movie") ||
            lower.contains("telugu") ||
            lower.contains("hindi") ||
            lower.contains("tamil") ||
            lower.contains("youtube")

        if (isYouTubeIntent && !lower.startsWith("scroll") && lower != "back" && lower != "home" && !lower.startsWith("type ")) {
            val cleanQuery = rawCmd
                .replace(Regex("(?i)\\b(play|open|search|youtube|video|on|in)\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifBlank { rawCmd }

            val url = "https://www.youtube.com/results?search_query=${Uri.encode(cleanQuery)}"
            val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                `package` = "com.google.android.youtube"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            try {
                context.startActivity(ytIntent)
            } catch (_: Exception) {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }

            Handler(Looper.getMainLooper()).postDelayed({
                val clicked = WyraAccessibilityService.instance?.clickFirstYouTubeResult() == true ||
                    WyraAccessibilityService.instance?.clickNthResult(1) == true
                sendResult(context, if (clicked) "Playing $cleanQuery" else "Searched $cleanQuery")
            }, 4200L)
            return
        }

        // 4. Everything else (Chrome links, Insta reels, Type message, Scroll, Back, Home)
        val ok = acc?.performVoiceCommand(rawCmd) == true
        sendResult(context, if (ok) "Done: $rawCmd" else "Could not do: $rawCmd")
    }

    private fun sendResult(context: Context, text: String) {
        val resultIntent = Intent(context, JarvisSessionService::class.java).apply {
            action = JarvisSessionService.ACTION_COMMAND_RESULT
            putExtra(JarvisSessionService.EXTRA_RESULT_TEXT, text)
        }
        try {
            context.startService(resultIntent)
        } catch (_: Exception) {
        }
    }
}
