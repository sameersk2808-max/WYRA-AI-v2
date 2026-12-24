
package com.wyra.ai

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter

class JarvisSessionService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START_SESSION = "com.wyra.ai.ACTION_START_SESSION"
        const val ACTION_STOP_SESSION = "com.wyra.ai.ACTION_STOP_SESSION"
        const val ACTION_COMMAND_RESULT = "com.wyra.ai.ACTION_COMMAND_RESULT"
        const val ACTION_RESUME_LISTENING = "com.wyra.ai.ACTION_RESUME_LISTENING"

        const val EXTRA_RESULT_TEXT = "extra_result_text"
        const val EXTRA_IS_LISTENING = "extra_is_listening"
        const val EXTRA_ANIMATION_MODE = "extra_animation_mode"

        private const val MAX_MULTI_STEPS = 30
        private const val MAX_AGENT_MOVES = 30
        private const val MAX_AGENT_ROUNDS = 20
        private const val CHANNEL_ID = "jarvis_session_channel"
        private const val NOTIF_ID = 2026
        private const val HEARTBEAT_INTERVAL = 10_000L
    }

    private fun standbyLabel(): String {
        val name = getSharedPreferences("wyra_local_account", MODE_PRIVATE)
            .getString("name", "User")?.trim().orEmpty().ifBlank { "User" }
        return "WYRA $name"
    }

    private data class AgentTaskState(
        val originalCommand: String,
        var rounds: Int = 0,
        var moves: Int = 0,
        var lastScreen: String = "",
        var unchangedScreenRounds: Int = 0,
        var finished: Boolean = false,
        val history: MutableList<String> = mutableListOf()
    )

    private val sessionLogPrefs by lazy { getSharedPreferences("wyra_session_logs", MODE_PRIVATE) }

    private fun logSessionEvent(kind: String, detail: String) {
        try {
            val old = sessionLogPrefs.getString("events", "[]") ?: "[]"
            val events = JSONArray(old)
            events.put(JSONObject()
                .put("at", System.currentTimeMillis())
                .put("kind", kind.take(40))
                .put("detail", detail.take(240)))
            while (events.length() > 100) events.remove(0)
            sessionLogPrefs.edit().putString("events", events.toString()).apply()
        } catch (_: Exception) { }
    }

    private fun isExcludedPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val builtIn = setOf(
            "com.google.android.apps.walletnfcrel",
            "com.phonepe.app",
            "net.one97.paytm",
            "com.google.android.apps.nbu.paisa.user",
            "com.google.android.apps.authenticator2",
            "com.lastpass.lpandroid",
            "com.x8bit.bitwarden"
        )
        val userExcluded = getSharedPreferences("wyra_privacy", MODE_PRIVATE)
            .getStringSet("excluded_packages", emptySet()).orEmpty()
        return packageName in builtIn || packageName in userExcluded
    }

    private fun pauseAgent() {
        if (!isSessionActive || isStopping || isPaused) return
        isPaused = true
        isExecutingSteps = false
        stopListening()
        try { tts?.stop() } catch (_: Exception) {}
        logSessionEvent("pause", "User paused WYRA microphone")
        showPillState("WYRA PAUSED · TAP TO RESUME", false, "idle")
    }

    private fun resumeAgent() {
        if (!isSessionActive || isStopping || !isPaused) return
        isPaused = false
        logSessionEvent("resume", "User resumed WYRA agent")
        speakAndListen("WYRA resumed.")
    }

    private fun showRecentSessionLog() {
        val events = try { JSONArray(sessionLogPrefs.getString("events", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val lines = mutableListOf<String>()
        for (i in (events.length() - 8).coerceAtLeast(0) until events.length()) {
            val item = events.optJSONObject(i) ?: continue
            val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(item.optLong("at")))
            lines.add("$time ${item.optString("kind")}: ${item.optString("detail")}")
        }
        val result = if (lines.isEmpty()) "No recent WYRA session events." else "Recent session log. " + lines.joinToString(". ")
        speakAndListen(result)
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var overlayManager: JarvisOverlayManager
    private lateinit var appLauncher: UniversalAppLauncher
    private lateinit var audioManager: AudioManager

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var speechRecognizer: SpeechRecognizer? = null

    @Volatile
    private var isSessionActive = false

    @Volatile
    private var isPaused = false

    @Volatile
    private var isTtsSpeaking = false
    private var activeUtteranceId: String? = null

    private var isListening = false
    private var consecutiveRecognitionErrors = 0
    private var isExecutingSteps = false
    private var greetingStarted = false
    private var isStopping = false

    private var audioFocusRequest: AudioFocusRequest? = null

    private var sessionOwnerId: String? = null
    private var sessionRequestId: String? = null

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            val owner = sessionOwnerId ?: return

            if (!isSessionActive || isStopping) return

            val updated = SessionLockStore.touchHeartbeat(
                this@JarvisSessionService,
                owner
            )

            if (updated) {
                mainHandler.postDelayed(this, HEARTBEAT_INTERVAL)
            } else {
                mainHandler.post {
                    terminateWithoutWakeResume()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()

        overlayManager = JarvisOverlayManager(this)
        appLauncher = UniversalAppLauncher(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification(standbyLabel()))

        showPillState(standbyLabel(), listening = false, mode = "idle")

        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {

        when (intent?.action) {
            ACTION_START_SESSION -> startSession()
            ACTION_RESUME_LISTENING -> {
                if (!isSessionActive && !isStopping) {
                    startSession()
                } else if (isSessionActive && !isStopping) {
                    if (isPaused) resumeAgent() else {
                        stopListening()
                        mainHandler.postDelayed({ startListening() }, 250L)
                    }
                }
            }

            ACTION_COMMAND_RESULT -> {
                if (!isSessionActive || isStopping) {
                    return START_NOT_STICKY
                }

                val msg = intent.getStringExtra(EXTRA_RESULT_TEXT) ?: "Done"

                showPillState(msg, true, "speaking")

                if (!isExecutingSteps) {
                    speakAndListen("$msg. Next em cheyamantaru?")
                }
            }

            ACTION_STOP_SESSION -> stopSession()
        }

        return START_NOT_STICKY
    }

    private fun startSession() {
        if (isSessionActive || isStopping) return

        val owner = UUID.randomUUID().toString()
        val request = UUID.randomUUID().toString()

        val acquired = try {
            SessionLockStore.acquire(this, owner, request)
        } catch (_: Exception) {
            false
        }

        if (!acquired) {
            showPillState("Another WYRA session is active", false, "idle")
            stopSelf()
            return
        }

        sessionOwnerId = owner
        sessionRequestId = request
        isSessionActive = true
        isPaused = false
        greetingStarted = false
        isStopping = false
        logSessionEvent("start", "WYRA session started")

        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL)

        // Speak the personalized greeting first; begin command listening after TTS finishes.
        greetingStarted = true
        if (isTtsReady) {
            startGreetingWhenReady()
        } else {
            showPillState("WYRA · Speaking", true, "speaking")
        }
    }

    private fun startGreetingWhenReady() {
        if (!isSessionActive || isStopping || !isTtsReady) return
        if (greetingStarted) {
            val name = getSharedPreferences("wyra_local_account", MODE_PRIVATE)
                .getString("name", "there")?.trim().orEmpty().ifBlank { "there" }
            val language = getSharedPreferences("wyra_voice", MODE_PRIVATE)
                .getString("language", "en") ?: "en"
            val greeting = when (language) {
                "te" -> "Hi $name, ఎలా ఉన్నావు? ఇప్పుడు ఏం చేయాలి? చెప్పు, నేను సహాయం చేస్తాను."
                "te-en" -> "Hi $name, ela unnav? Ippudu em cheyyali? Cheppu, nenu help chesthanu."
                "hi" -> "Hi $name, कैसे हो? अब क्या करना है? बताओ, मैं मदद करूँगा।"
                else -> "Hi $name, how are you? What would you like to do now? Tell me, I'm ready to help."
            }
            greetingStarted = false
            showPillState(greeting, true, "speaking")
            speakAndListen(greeting)
        } else {
            startListening()
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            isTtsReady = false
            isTtsSpeaking = false
            greetingStarted = false
            if (isSessionActive && !isStopping) startListening()
            return
        }

        val selectedVoiceLanguage = getSharedPreferences("wyra_voice", MODE_PRIVATE).getString("language", "en") ?: "en"
        val speechLocale = if (selectedVoiceLanguage == "hi") Locale("hi", "IN") else if (selectedVoiceLanguage == "te" || selectedVoiceLanguage == "te-en") Locale("te", "IN") else Locale("en", "IN")
        val result = tts?.setLanguage(speechLocale)

        if (
            result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            tts?.language = speechLocale
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            tts?.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        }

        tts?.setSpeechRate(1.0f)
        tts?.setPitch(0.98f)

        isTtsReady = true
        startGreetingWhenReady()
    }

    private fun requestSpeechFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()

                val req = AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .build()

                audioFocusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseSpeechFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let {
                    audioManager.abandonAudioFocusRequest(it)
                }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
        }

        audioFocusRequest = null
    }

    private fun speakAndListen(
        text: String,
        resumeListen: Boolean = true
    ) {
        if (!isSessionActive || isStopping) return

        stopListening()
        isTtsSpeaking = true
        requestSpeechFocus()
        showPillState("WYRA · Speaking", true, "speaking")

        if (!isTtsReady || tts == null) {
            isTtsSpeaking = false
            releaseSpeechFocus()
            if (resumeListen) startListening()
            return
        }

        val utteranceId = "jarvis_${UUID.randomUUID()}"
        activeUtteranceId = utteranceId
        val watchdog = Runnable {
            if (activeUtteranceId == utteranceId) {
                activeUtteranceId = null
                isTtsSpeaking = false
                releaseSpeechFocus()
                if (isSessionActive && !isStopping && !isPaused && resumeListen && !isExecutingSteps) startListening()
            }
        }
        mainHandler.postDelayed(watchdog, 30000L)

        tts?.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}

                override fun onDone(id: String?) {
                    if (id != utteranceId || activeUtteranceId != utteranceId) return

                    mainHandler.post {
                        activeUtteranceId = null
                        mainHandler.removeCallbacks(watchdog)
                        isTtsSpeaking = false
                        releaseSpeechFocus()

                        if (
                            isSessionActive &&
                            !isStopping &&
                            !isPaused &&
                            resumeListen &&
                            !isExecutingSteps
                        ) {
                            mainHandler.postDelayed({ startListening() }, 350L)
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id != utteranceId) return

                    mainHandler.post {
                        isTtsSpeaking = false
                        releaseSpeechFocus()

                        if (
                            isSessionActive &&
                            !isStopping &&
                            !isPaused &&
                            resumeListen &&
                            !isExecutingSteps
                        ) {
                            mainHandler.postDelayed({ startListening() }, 400L)
                        }
                    }
                }
            }
        )

        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
        }

        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId) == TextToSpeech.ERROR) {
            mainHandler.removeCallbacks(watchdog)
            activeUtteranceId = null
            isTtsSpeaking = false
            releaseSpeechFocus()
            if (isSessionActive && !isStopping && !isPaused && resumeListen && !isExecutingSteps) startListening()
        }
    }

    private fun startListening() {
        if (
            !isSessionActive ||
            isStopping ||
            isPaused ||
            isListening ||
            isExecutingSteps
        ) return

        if (!SpeechRecognizer.isRecognitionAvailable(this)) return

        mainHandler.post {
            if (!isSessionActive || isStopping || isPaused || isExecutingSteps) return@post

            try {
                if (speechRecognizer == null) {
                    speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                }

                speechRecognizer?.setRecognitionListener(recognitionListener)

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    // Listen in the command voice language selected in WYRA settings.
                    val selected = getSharedPreferences("wyra_voice", MODE_PRIVATE).getString("language", "en") ?: "en"
                    val allowed = when (selected) {
                        "hi" -> arrayListOf("hi-IN")
                        "te" -> arrayListOf("te-IN")
                        "te-en" -> arrayListOf("te-IN", "en-IN")
                        else -> arrayListOf("en-IN")
                    }
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, allowed.first())
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, allowed.first())
                    putExtra("android.speech.extra.ENABLE_LANGUAGE_DETECTION", allowed.size > 1)
                    putStringArrayListExtra("android.speech.extra.LANGUAGE_DETECTION_ALLOWED_LANGUAGES", allowed)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
                }

                showPillState("🎙 MIC ON · Listening to you", true, "listening")
                isListening = true
                speechRecognizer?.startListening(intent)

            } catch (_: Exception) {
                isListening = false

                if (isSessionActive && !isStopping) {
                    mainHandler.postDelayed({ startListening() }, 950L)
                }
            }
        }
    }

    private fun stopListening() {
        mainHandler.post {
            isListening = false

            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {
            }

            speechRecognizer = null
        }
    }

    private fun destroyRecognizerNow() {
        isListening = false

        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }

        speechRecognizer = null
    }

    private val recognitionListener = object : RecognitionListener {

        override fun onReadyForSpeech(params: Bundle?) {
            if (!isSessionActive || isStopping || isPaused) return
            consecutiveRecognitionErrors = 0
            showPillState("🎙 MIC ON · Listening to you", true, "listening")
        }

        override fun onBeginningOfSpeech() {
            if (!isSessionActive || isStopping || isPaused) return
            showPillState("🎙 MIC ON · Listening to you", true, "listening")
        }

        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            isListening = false
        }

        override fun onError(error: Int) {
            isListening = false

            if (isSessionActive && !isStopping && !isPaused && !isExecutingSteps) {
                // Recreate the recognizer after errors; some Android speech providers
                // leave the previous instance unusable after ERROR_NO_MATCH / ERROR_CLIENT.
                consecutiveRecognitionErrors = (consecutiveRecognitionErrors + 1).coerceAtMost(4)
                val retryDelay = (1000L shl (consecutiveRecognitionErrors - 1)).coerceAtMost(8000L)
                mainHandler.post {
                    destroyRecognizerNow()
                    mainHandler.postDelayed({ startListening() }, retryDelay)
                }
            }
        }

        override fun onResults(results: Bundle?) {
            isListening = false
            consecutiveRecognitionErrors = 0
            if (!isSessionActive || isStopping || isPaused) return

            val matches = results?.getStringArrayList(
                SpeechRecognizer.RESULTS_RECOGNITION
            )

            val confidence = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            val bestIndex = if (!matches.isNullOrEmpty() && confidence != null) {
                confidence.indices
                    .filter { it < matches.size }
                    .maxByOrNull { confidence[it] } ?: 0
            } else 0
            val command = matches?.getOrNull(bestIndex)?.trim().orEmpty()

            if (command.isNotEmpty()) {
                handleCommand(command)
            } else if (!isExecutingSteps) {
                startListening()
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!isSessionActive || isStopping || isPaused) return

            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()

            if (!partial.isNullOrBlank()) {
                showPillState(partial, true, "listening")
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun forceOpenApp(appName: String): Boolean {
        val clean = appName.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val directPackages = mapOf(
            "youtube" to "com.google.android.youtube",
            "you tube" to "com.google.android.youtube",
            "youtube music" to "com.google.android.apps.youtube.music",
            "instagram" to "com.instagram.android",
            "insta" to "com.instagram.android",
            "whatsapp" to "com.whatsapp",
            "chrome" to "com.android.chrome",
            "google maps" to "com.google.android.apps.maps",
            "maps" to "com.google.android.apps.maps",
            "play store" to "com.android.vending",
            "spotify" to "com.spotify.music",
            "snapchat" to "com.snapchat.android",
            "camera" to "com.android.camera",
            "settings" to "com.android.settings",
            "chatgpt" to "com.openai.chatgpt"
        )
        val packageName = directPackages[clean]
        if (packageName != null) {
            val launch = packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                return try {
                    startActivity(launch)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        val opened = appLauncher.openAppByName(clean)
        if (opened != null) return true


        val fallbackIntent = when {
            clean.contains("youtube") ->
                packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com"))

            clean.contains("map") ->
                packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com"))

            clean.contains("instagram") || clean.contains("insta") ->
                packageManager.getLaunchIntentForPackage("com.instagram.android")
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com"))

            clean.contains("whatsapp") ->
                packageManager.getLaunchIntentForPackage("com.whatsapp")
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/"))

            clean.contains("chrome") ->
                packageManager.getLaunchIntentForPackage("com.android.chrome")
                    ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))

            else -> null
        } ?: return false

        return try {
            fallbackIntent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            )

            val acc = WyraAccessibilityService.instance

            if (
                acc != null &&
                fallbackIntent.`package` != null &&
                fallbackIntent.action == Intent.ACTION_MAIN
            ) {
                acc.launchPackage(fallbackIntent.`package`!!)
            } else {
                startActivity(fallbackIntent)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun triggerNewTab(): Boolean {
        val acc = WyraAccessibilityService.instance ?: return false

        return acc.clickByText("New tab") ||
            acc.clickByText("Add tab") ||
            acc.clickByText("Tab switcher") ||
            acc.performVoiceCommand("new tab")
    }

    private fun navigateInMaps(destination: String): Boolean {
        val encoded = Uri.encode(destination.trim())

        val navIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("google.navigation:q=$encoded")
        ).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            startActivity(navIntent)
            true
        } catch (_: Exception) {
            try {
                val fallback = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        "https://www.google.com/maps/dir/?api=1&destination=$encoded"
                    )
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                startActivity(fallback)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun handleCommand(rawCommand: String) {
        if (!isSessionActive || isStopping) return
        logSessionEvent("command", rawCommand)

        val translatedCommand = if (getSharedPreferences("wyra_voice", MODE_PRIVATE).getString("language", "en") == "hi") {
            HindiCommandTranslator.normalize(rawCommand)
        } else {
            rawCommand.lowercase(Locale.getDefault()).trim()
        }

        // Speech recognition sometimes includes the wake phrase or a short
        // transcription preface. Remove only known prefixes so direct app
        // commands such as "Hey WYRA, open YouTube" reach the app launcher.
        val cmd = translatedCommand
            .replace(Regex("^[,\\s]*(hey\\s+wyra|hello\\s+wyra|wyra)[,\\s]*"), "")
            .replace(Regex("^(i\\s+heard|you\\s+heard|i\\s+said|you\\s+said|the command is)\\s+"), "")
            .replace(Regex("^(please|can you|could you|would you)\\s+"), "")
            .replace(Regex("[,!?]+$"), "")
            .trim()

        if (
            cmd.contains("ninna news") ||
            cmd.contains("yesterday news") ||
            cmd.contains("news update") ||
            cmd.contains("ninna jarigina news") ||
            cmd.contains("what happened yesterday") ||
            cmd.contains("yesterday's news")
        ) {
            showPillState("Fetching yesterday's important news...", true, "speaking")
            Thread {
                val briefing = try {
                    WyraNewsBriefing.fetchYesterday()
                } catch (_: Exception) {
                    "News fetch cheyyalekapoyanu. Internet connection check chesi malli adagandi."
                }
                mainHandler.post {
                    if (isSessionActive && !isStopping) {
                        showPillState(briefing, true, "speaking")
                        speakAndListen(briefing)
                    }
                }
            }.start()
            return
        }

        if (cmd == "pause" || cmd.contains("pause wyra") || cmd.contains("pause jarvis") || cmd == "aapu konchem") {
            pauseAgent()
            return
        }
        if (cmd == "resume" || cmd.contains("resume wyra") || cmd.contains("resume jarvis") || cmd.contains("continue wyra")) {
            resumeAgent()
            return
        }
        if (cmd.contains("session log") || cmd.contains("show log") || cmd.contains("history chupinchu")) {
            showRecentSessionLog()
            return
        }
        if (cmd.contains("exclude this app") || cmd.contains("protect this app")) {
            val pkg = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
            if (pkg.isBlank() || pkg == packageName) {
                speakAndListen("I can't add the current screen to exclusions.")
            } else {
                val prefs = getSharedPreferences("wyra_privacy", MODE_PRIVATE)
                val updated = prefs.getStringSet("excluded_packages", emptySet()).orEmpty().toMutableSet()
                updated.add(pkg)
                prefs.edit().putStringSet("excluded_packages", updated).apply()
                logSessionEvent("privacy", "User excluded app $pkg")
                speakAndListen("This app is now excluded from WYRA screen reading and AI actions.")
            }
            return
        }
        if (cmd.contains("allow this app") || cmd.contains("unprotect this app")) {
            val pkg = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
            val prefs = getSharedPreferences("wyra_privacy", MODE_PRIVATE)
            val updated = prefs.getStringSet("excluded_packages", emptySet()).orEmpty().toMutableSet()
            updated.remove(pkg)
            prefs.edit().putStringSet("excluded_packages", updated).apply()
            logSessionEvent("privacy", "User removed app exclusion $pkg")
            speakAndListen("App exclusion removed for this app.")
            return
        }

        if (
            cmd == "stop" || cmd == "stop listening" ||
            cmd.contains("stop wyra") ||
            cmd.contains("stop jarvis") ||
            cmd.contains("mic off") ||
            cmd.contains("aapu")
        ) {
            pauseAgent()
            return
        }
        if (
            cmd == "start listening" || cmd == "resume listening" ||
            cmd == "wake up wyra" || cmd == "start wyra" ||
            cmd == "resume wyra" || cmd == "mic on"
        ) {
            resumeAgent()
            return
        }

        val activePackageForPrivacy = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
        if (isExcludedPackage(activePackageForPrivacy)) {
            logSessionEvent("privacy", "Ignored command while protected app is active: $activePackageForPrivacy")
            speakAndListen("WYRA is disabled in this protected app. Say allow this app only if you want to remove the exclusion.")
            return
        }

        if (isPaused) {
            startListening()
            return
        }

        // In a WhatsApp chat, ordinary speech is typed into the message composer.
        // It is never sent automatically; the user reviews and taps Send.
        val activePackage = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
        val isExplicitCommand = listOf(
            "open ", "launch ", "search ", "find ", "stop", "go back", "back",
            "home", "call ", "take a screenshot", "screenshot", "battery",
            "flashlight", "flash", "torch", "take screenshot", "reminder", "alarm", "screen choodu", "what is on my screen", "weather", "distance", "scroll ", "click ", "tap ", "press "
        ).any { cmd.startsWith(it) }
        if ((activePackage == "com.whatsapp" || activePackage == "com.whatsapp.w4b") &&
            !isExplicitCommand
        ) {
            val typed = WyraAccessibilityService.instance?.typeIntoWhatsAppMessageBox(rawCommand) == true
            if (typed) {
                speakAndListen("Message typed. Please review it and tap Send when ready.")
                return
            }
        }

        // Deterministic device actions must be handled before generic command routing.
        when {
            cmd.contains("screen choodu") || cmd.contains("what is on my screen") ||
                cmd.contains("what's on my screen") || cmd.contains("read my screen") -> {
                val pkg = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
                if (isExcludedPackage(pkg)) {
                    speakAndListen("This app is excluded from screen reading.")
                } else {
                    val visible = WyraAccessibilityService.instance?.getVisibleScreenText()
                    val result = if (visible.isNullOrBlank()) "I can't read text on this screen. Some apps hide their content."
                        else "On your screen: $visible"
                    showPillState(result, true, "speaking")
                    speakAndListen(result)
                }
                return
            }
            cmd.contains("describe screen") || cmd.contains("analyze screen") ||
                cmd.contains("take a screenshot") || cmd.contains("screenshot choodu") -> {
                val pkg = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
                if (isExcludedPackage(pkg)) {
                    speakAndListen("This app is excluded from screenshot analysis.")
                } else {
                    val capture = Intent(this, ScreenCaptureService::class.java).apply {
                        action = ScreenCaptureService.ACTION_ANALYZE_ONCE
                        putExtra(ScreenCaptureService.EXTRA_PROMPT, "Describe the current screen and answer the user's request. Do not click, type, send, purchase, or change anything.")
                    }
                    try {
                        startService(capture)
                        speakAndListen("I am analyzing the current screen you asked about.")
                    } catch (_: Exception) {
                        speakAndListen("Screen sharing is not active. Open WYRA and enable Screen Access first.")
                    }
                }
                return
            }
            (cmd.contains("hyd") || cmd.contains("hyderabad")) &&
                (cmd.contains("dooram") || cmd.contains("distance") || cmd.contains("how far") || cmd.contains("km")) -> {
                val ok = try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=Hyderabad&travelmode=driving")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                } catch (_: Exception) { false }
                val result = if (ok) "Opening directions from your current location to Hyderabad. Maps will show the live distance."
                    else "I couldn't open directions to Hyderabad."
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            (cmd.contains("reminder") || cmd.contains("alarm")) &&
                Regex("\\b(?:at\\s+)?\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)\\b").containsMatchIn(cmd) -> {
                val time = Regex("\\b(?:at\\s+)?(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)\\b").find(cmd)
                if (time == null) {
                    speakAndListen("Please say the reminder time, for example 4 PM.")
                } else {
                    var hour = time.groupValues[1].toIntOrNull() ?: 0
                    val minute = time.groupValues[2].toIntOrNull() ?: 0
                    if (time.groupValues[3] == "pm" && hour < 12) hour += 12
                    if (time.groupValues[3] == "am" && hour == 12) hour = 0
                    val label = cmd.substring(time.range.last + 1).replace(Regex("^(to|for)\\s+"), "").trim().ifBlank { "Reminder" }
                    val result = WyraActionExecutor.execute(WyraAgentAction("SET_REMINDER_ALARM", "$hour|$minute|$label"), this)
                    showPillState(result, true, "speaking")
                    speakAndListen(result)
                }
                return
            }
            cmd.contains("play store") || cmd.contains("playstore") -> {
                val query = cmd.replace("play store", "").replace("playstore", "")
                    .replace("lo ", "").replace("search", "").replace("open", "")
                    .replace("cheyyi", "").trim()
                val result = WyraActionExecutor.execute(WyraAgentAction("PLAY_STORE_SEARCH", query), this)
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            (cmd.contains("insta") || cmd.contains("instagram")) && cmd.contains("search") -> {
                val query = cmd.substringAfter("search").trim()
                val opened = forceOpenApp("instagram")
                if (opened && query.isNotBlank()) {
                    mainHandler.postDelayed({ WyraAccessibilityService.instance?.searchInActiveApp(query) }, 1800L)
                }
                val result = if (opened && query.isNotBlank()) "Searching Instagram for $query."
                    else "Please say the Instagram search words after 'search'."
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            cmd.contains("take a screenshot") || cmd == "screenshot" || cmd == "take screenshot" -> {
                val result = WyraActionExecutor.execute(WyraAgentAction("TAKE_SCREENSHOT"), this)
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            cmd.contains("battery") || cmd.contains("charge entha") || cmd.contains("battery entha") -> {
                val result = WyraActionExecutor.execute(WyraAgentAction("LOCAL_BATTERY"), this)
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            cmd.contains("flashlight on") || cmd.contains("torch on") || cmd.contains("flash on") -> {
                val result = WyraActionExecutor.execute(WyraAgentAction("TORCH_ON"), this)
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            cmd.contains("flashlight off") || cmd.contains("torch off") || cmd.contains("flash off") -> {
                val result = WyraActionExecutor.execute(WyraAgentAction("TORCH_OFF"), this)
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            cmd.startsWith("split ") -> {
                val apps = cmd.removePrefix("split ").split(Regex("\\s+and\\s+|\\s+with\\s+"), limit = 2)
                if (apps.size == 2) {
                    val result = WyraActionExecutor.execute(
                        WyraAgentAction("OPEN_SPLIT_APPS", apps[0].trim() + "|" + apps[1].trim()), this
                    )
                    showPillState(result, true, "speaking")
                    speakAndListen(result)
                } else {
                    speakAndListen("Please say split screen with two app names.")
                }
                return
            }
            cmd.startsWith("call ") || cmd.startsWith("call to ") -> {
                val aiIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(MainActivity.EXTRA_VOICE_QUERY, rawCommand)
                }
                startActivity(aiIntent)
                speakAndListen("Opening the phone dialer after checking the contact.")
                return
            }
            cmd.startsWith("click ") || cmd.startsWith("tap ") || cmd.startsWith("press ") -> {
                val label = cmd.removePrefix("click ").removePrefix("tap ").removePrefix("press ").trim()
                val result = WyraActionExecutor.execute(WyraAgentAction("SMART_CLICK", label), this)
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            cmd.contains("first result") || cmd.contains("open first result") -> {
                val ok = WyraAccessibilityService.instance?.clickNthResult(1) == true
                val result = if (ok) "Opened the first visible result." else "I couldn't identify a clickable first result. Show search results first."
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            cmd.startsWith("screen lo unna ") && cmd.endsWith(" nokku") -> {
                val label = cmd.removePrefix("screen lo unna ").removeSuffix(" nokku").trim()
                val result = WyraActionExecutor.execute(WyraAgentAction("SMART_CLICK", label), this)
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
            cmd.contains("camera") && (cmd.contains("flash") || cmd.contains("torch")) -> {
                val flash = WyraActionExecutor.execute(WyraAgentAction("TORCH_ON"), this)
                val opened = forceOpenApp("camera")
                val result = if (opened) "$flash Camera opened. If the camera app disables torch, tap its flash control."
                    else "$flash I couldn't open the camera app."
                showPillState(result, true, "speaking")
                speakAndListen(result)
                return
            }
        }

        if (cmd.contains("new tab") || cmd == "open tab") {
            val ok = triggerNewTab()

            showPillState(
                if (ok) "New tab opened" else "New tab action requested",
                true,
                "speaking"
            )

            speakAndListen(
                if (ok) "New tab open chesa."
                else "New tab action request chesa."
            )
            return
        }

        if (
            cmd.startsWith("navigate to ") ||
            cmd.startsWith("directions to ")
        ) {
            val dest = if (cmd.startsWith("navigate to ")) {
                cmd.removePrefix("navigate to ")
            } else {
                cmd.removePrefix("directions to ")
            }.trim()

            val ok = navigateInMaps(dest)

            showPillState(
                if (ok) "Navigation requested: $dest" else "Navigation failed",
                true,
                "speaking"
            )

            speakAndListen(
                if (ok) "$dest ki navigation request chesa."
                else "$dest navigation start cheyalekapoya."
            )
            return
        }

        if (
            cmd.contains("what is the time") ||
            cmd.contains("what's the time") ||
            cmd.contains("time entha") ||
            cmd.contains("time emiti") ||
            cmd == "time"
        ) {
            val now = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            showPillState(now, true, "speaking")
            speakAndListen("Time $now.")
            return
        }

        if (
            cmd.contains("what is the date") ||
            cmd.contains("today's date") ||
            cmd.contains("date entha") ||
            cmd.contains("eroju date") ||
            cmd == "date"
        ) {
            val today = SimpleDateFormat(
                "EEEE, dd MMM yyyy",
                Locale.getDefault()
            ).format(Date())

            showPillState(today, true, "speaking")
            speakAndListen("Eroju $today.")
            return
        }

        if (
            cmd.contains("where am i") ||
            cmd.contains("where i am") ||
            cmd.contains("ekkada unna") ||
            cmd.contains("nenu ekkada") ||
            cmd.contains("my location") ||
            cmd == "location"
        ) {
            val loc = getLastKnownLocationText()
            showPillState(loc, true, "speaking")
            speakAndListen(loc)
            return
        }

        if (
            cmd.contains("weather") ||
            cmd.contains("climate") ||
            cmd.contains("temperature")
        ) {
            val loc = getLastKnownLocationText()

            showPillState("Weather search requested: $loc", true, "speaking")
            sendAccessibilityAction("search weather in $loc")
            speakAndListen("Weather search request chesa.")
            return
        }

        val multiSteps = splitMultiStepCommand(cmd)

        if (multiSteps.size > 1) {
            executeMultiSteps(multiSteps)
            return
        }

        // Match launch requests even if speech recognition adds a short preface.
        val launchMatch = Regex("^(?:open|launch|start)\\s+(.+)$").find(cmd)
        if (launchMatch != null) {
            val requestedTarget = launchMatch.groupValues[1]
                .replace(Regex("^(the|my)\\s+"), "")
                .replace(Regex("[,!?]+$"), "")
                .trim()
            // Prefer a known app name inside the spoken phrase. Speech recognition
            // may append Telugu fillers such as "ante/cheyyi" or English politeness.
            val knownApps = listOf(
                "youtube music", "google maps", "play store", "you tube",
                "youtube", "instagram", "whatsapp", "chrome", "spotify",
                "snapchat", "camera", "settings", "chatgpt", "insta", "maps"
            )
            val matchedApp = knownApps.firstOrNull { app ->
                Regex("(^|\\b)" + Regex.escape(app) + "($|\\b)").containsMatchIn(requestedTarget)
            }
            val appName = matchedApp ?: requestedTarget
                .replace(Regex("\\s+(?:ante|please|now|app|application|cheyyi|chey|open cheyyi|open chey)$"), "")
                .trim()

            val opened = forceOpenApp(appName)

            showPillState(
                if (opened) "$appName opening..." else "$appName not found",
                true,
                "speaking"
            )

            speakAndListen(
                if (opened) "$appName open chesa."
                else "$appName dorakaledu."
            )
            return
        }

        val normalizedCommand = when {
            cmd.contains("play first") ||
                cmd.contains("play 1") ||
                cmd.contains("play one") -> "1"

            cmd.contains("play second") ||
                cmd.contains("play 2") ||
                cmd.contains("play two") -> "2"

            cmd.contains("play third") ||
                cmd.contains("play 3") ||
                cmd.contains("play three") -> "3"

            else -> rawCommand
        }

        val screenAction = normalizedCommand.startsWith("scroll ", true) ||
            normalizedCommand.equals("back", true) ||
            normalizedCommand.equals("go back", true) ||
            normalizedCommand.equals("home", true) ||
            normalizedCommand.startsWith("click ", true) ||
            normalizedCommand.startsWith("tap ", true) ||
            normalizedCommand.startsWith("press ", true)
        if (screenAction) {
            showPillState("Screen action requested: $normalizedCommand", true, "speaking")
            sendAccessibilityAction(normalizedCommand)
            speakAndListen("Trying that screen action.")
        } else {
            // Ask WYRA's AI backend to interpret commands not covered by local handlers.
            requestAiCommand(rawCommand)
        }
    }

    private fun requestAiCommand(
        rawCommand: String,
        taskState: AgentTaskState? = null
    ) {
        if (!isSessionActive || isStopping || isPaused) return
        val task = taskState ?: AgentTaskState(originalCommand = rawCommand)
        val activePackageAtRequest = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
        if (isExcludedPackage(activePackageAtRequest)) {
            logSessionEvent("privacy", "AI agent blocked in excluded app $activePackageAtRequest")
            speakAndListen("WYRA is disabled in this protected app.")
            return
        }
        if (task.rounds >= MAX_AGENT_ROUNDS || task.moves >= MAX_AGENT_MOVES) {
            speakAndListen("Task limit reached. I stopped safely. ${task.history.takeLast(4).joinToString(". ")}")
            return
        }
        task.rounds += 1
        showPillState("WYRA planning · round ${task.rounds}/$MAX_AGENT_ROUNDS", true, "speaking")
        Thread {
            var connection: HttpURLConnection? = null
            try {
                val selected = getSharedPreferences("wyra_voice", MODE_PRIVATE)
                    .getString("language", "en") ?: "en"
                val language = when (selected) {
                    "te" -> "Telugu"
                    "te-en" -> "Telugu and Tenglish"
                    "hi" -> "Hindi"
                    else -> "English"
                }
                val accessibility = WyraAccessibilityService.instance
                val activeApp = accessibility?.getActivePackageName().orEmpty()
                if (isExcludedPackage(activeApp)) {
                    mainHandler.post {
                        if (isSessionActive && !isStopping) speakAndListen("WYRA is disabled in this protected app.")
                    }
                    return@Thread
                }
                val visibleScreen = accessibility?.getVisibleScreenText().orEmpty()
                task.lastScreen = visibleScreen
                val continuation = if (task.rounds == 1) {
                    rawCommand
                } else {
                    "Continue this task without repeating completed actions: ${task.originalCommand}. " +
                        "Previous action results: ${task.history.takeLast(12).joinToString("; ").take(1800)}. " +
                        "If the task is complete, return a FINISH action. Otherwise continue from the current screen."
                }
                val payload = JSONObject()
                    .put("message", continuation.take(4000))
                    .put("language", language)
                    .put("active_app", activeApp.take(200))
                    .put("screen_context", visibleScreen.take(3500))
                    .put("protocol", "wyra-agent-v2")
                    .put("round", task.rounds)
                    .put("remaining_moves", (MAX_AGENT_MOVES - task.moves).coerceAtLeast(0))
                    .put("action_schema", JSONObject()
                        .put("type", "OPEN_APP|CLICK_TEXT|TYPE_TEXT|SEARCH|SCROLL|SWIPE|SPLIT_SCREEN|GO_BACK|HOME|WAIT|FINISH")
                        .put("fields", "app,second_app,text,direction,milliseconds,note")
                        .put("rules", "Act as a general phone-use agent, not a fixed-command matcher. Interpret the user's natural-language request and complete ordinary tasks across installed apps using the current screen. Return ONLY valid JSON with reply string and actions array. Plan the next small actions in order. Use OPEN_APP to launch an app; after it opens, use WAIT then inspect the next screen in the following round. Use SEARCH for a query in the current app search/address field; use TYPE_TEXT only when the correct editable field is visibly focused. Use CLICK_TEXT only for a clearly visible, non-sensitive control or result whose label matches the user's intent. For websites, open the browser, search or enter the requested URL, wait for results, then inspect and click the intended result. For video requests, search the exact title, wait, then click the matching video result. Do not guess coordinates or claim an action succeeded unless its action result confirms it. Never click Send, Submit, Confirm, Pay, Buy, Transfer, Post, Publish, Delete, Remove, Share, Call, or any other final/sensitive action. Never send messages, submit forms, make payments, post, delete, or change account/security settings; prepare text only and ask the user to perform the final action manually. If a required screen or permission is unavailable, explain what the user must do. Finish only when the requested safe task is complete or blocked."))
                    .put("task_history", JSONArray().apply {
                        task.history.takeLast(12).forEach { put(it.take(300)) }
                    })
                    .put("available_actions", JSONArray()
                        .put("OPEN_APP")
                        .put("CLICK_TEXT")
                        .put("TYPE_TEXT")
                        .put("SEARCH")
                        .put("SCROLL")
                        .put("SWIPE")
                        .put("SPLIT_SCREEN")
                        .put("GO_BACK")
                        .put("HOME")
                        .put("WAIT")
                        .put("FINISH"))
                var responseText = GeminiVault.generate(this, payload.toString(), language)
                    .replace("```json", "").replace("```", "").trim()
                var jsonStart = responseText.indexOf('{')
                var jsonEnd = responseText.lastIndexOf('}')
                // A provider can return a normal chat answer instead of the required
                // action JSON. If Gemini did that, retry the plan once via OpenRouter.
                if ((jsonStart < 0 || jsonEnd <= jsonStart) && GeminiVault.hasOpenRouterKey(this)) {
                    responseText = GeminiVault.generateOpenRouterFallback(this, payload.toString(), language)
                        .replace("```json", "").replace("```", "").trim()
                    jsonStart = responseText.indexOf('{')
                    jsonEnd = responseText.lastIndexOf('}')
                }
                if (jsonStart < 0 || jsonEnd <= jsonStart) throw IllegalStateException("AI providers did not return a valid action plan.")
                val response = JSONObject(responseText.substring(jsonStart, jsonEnd + 1))
                val reply = response.optString("reply").trim()
                if (reply.isBlank()) {
                    throw IllegalStateException("AI server response has no reply field")
                }
                val actions = response.optJSONArray("actions") ?: JSONArray()
                mainHandler.post {
                    if (!isSessionActive || isStopping) return@post
                    if (actions.length() == 0) {
                        speakAndListen(reply)
                    } else {
                        executeAiActions(actions, 0, mutableListOf(), reply, task)
                    }
                }
            } catch (e: Exception) {
                val reason = e.message?.take(180) ?: e.javaClass.simpleName
                mainHandler.post {
                    if (isSessionActive && !isStopping) {
                        speakAndListen("WYRA server request failed: $reason")
                    }
                }
            } finally {
                connection?.disconnect()
            }
        }.start()
    }

    private fun executeAiActions(
        actions: JSONArray,
        index: Int,
        results: MutableList<String>,
        aiReply: String,
        task: AgentTaskState
    ) {
        if (!isSessionActive || isStopping || task.finished) return
        if (isPaused) {
            mainHandler.postDelayed({ executeAiActions(actions, index, results, aiReply, task) }, 400L)
            return
        }
        val currentPackage = WyraAccessibilityService.instance?.getActivePackageName().orEmpty()
        if (isExcludedPackage(currentPackage)) {
            logSessionEvent("privacy", "Stopped agent actions in excluded app $currentPackage")
            speakAndListen("WYRA paused because this is a protected app.")
            return
        }
        if (task.moves >= MAX_AGENT_MOVES) {
            task.history.addAll(results)
            speakAndListen("Task stopped after the 30-action safety limit. " + results.takeLast(4).joinToString(". "))
            return
        }
        if (index >= actions.length()) {
            task.history.addAll(results)
            val currentScreen = WyraAccessibilityService.instance?.getVisibleScreenText().orEmpty()
            if (currentScreen == task.lastScreen) {
                task.unchangedScreenRounds += 1
            } else {
                task.unchangedScreenRounds = 0
            }
            task.lastScreen = currentScreen
            if (task.unchangedScreenRounds >= 2) {
                speakAndListen("The screen did not change after repeated attempts, so I stopped to avoid tapping blindly.")
                return
            }
            if (task.rounds >= MAX_AGENT_ROUNDS || task.moves >= MAX_AGENT_MOVES) {
                val summary = if (results.isEmpty()) aiReply else results.takeLast(6).joinToString(". ")
                speakAndListen(summary)
                return
            }
            requestAiCommand(task.originalCommand, task)
            return
        }

        val action = actions.optJSONObject(index)
        if (action == null) {
            task.moves += 1
            results.add("Skipped an invalid action.")
            executeAiActions(actions, index + 1, results, aiReply, task)
            return
        }

        task.moves += 1
        val type = action.optString("type").uppercase(Locale.ROOT)
        val accessibility = WyraAccessibilityService.instance
        var result: String
        var delayAfter = 350L

        when (type) {
            "OPEN_APP" -> {
                val app = action.optString("app").trim()
                val opened = app.isNotBlank() && forceOpenApp(app)
                result = if (opened) "$app opened." else "Couldn't open $app."
                delayAfter = 1200L
            }
            "CLICK_TEXT" -> {
                val target = action.optString("text").trim()
                val risky = listOf(
                    "send", "delete", "remove", "buy", "purchase", "pay",
                    "confirm", "post", "publish", "share", "transfer", "call",
                    "password", "upi", "pin"
                ).any { target.contains(it, true) }
                val clicked = !risky && target.isNotBlank() && accessibility?.clickByText(target) == true
                result = if (risky) "Sensitive action blocked; review and do it yourself."
                    else if (clicked) "Tapped $target." else "Couldn't find $target on the visible screen."
            }
            "TYPE_TEXT" -> {
                val value = action.optString("text")
                val typed = value.isNotEmpty() && value.length <= 1000 &&
                    accessibility?.typeTextInFocusedOrAnyBox(value) == true
                result = if (typed) "Text entered; review it before submitting."
                    else "No editable field is available."
            }
            "SEARCH" -> {
                val query = action.optString("text").trim()
                val searched = query.isNotBlank() && query.length <= 500 &&
                    accessibility?.searchInActiveApp(query) == true
                result = if (searched) "Search submitted for: $query."
                    else "Couldn't find a usable search field on this screen."
                delayAfter = 900L
            }
            "SCROLL" -> {
                val direction = action.optString("direction").uppercase(Locale.ROOT)
                val ok = direction in listOf("UP", "DOWN") &&
                    accessibility?.performVoiceCommand("scroll " + direction.lowercase(Locale.ROOT)) == true
                result = if (ok) "Scrolled $direction." else "Couldn't scroll this screen."
            }
            "SWIPE" -> {
                val direction = action.optString("direction").uppercase(Locale.ROOT)
                val ok = accessibility?.performSwipe(direction) == true
                result = if (ok) "Swiped $direction." else "Swipe unavailable on this screen."
            }
            "SPLIT_SCREEN" -> {
                val first = action.optString("app").trim()
                val second = action.optString("second_app", action.optString("app2")).trim()
                result = if (first.isNotBlank() && second.isNotBlank()) {
                    WyraActionExecutor.execute(WyraAgentAction("OPEN_SPLIT_APPS", "$first|$second"), this)
                } else {
                    "Split screen needs two app names."
                }
                delayAfter = 1800L
            }
            "WAIT" -> {
                delayAfter = action.optInt("milliseconds", 0).coerceIn(0, 5000).toLong()
                result = "Waited."
            }
            "GO_BACK" -> {
                val ok = accessibility?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) == true
                result = if (ok) "Went back." else "Back action unavailable."
                delayAfter = 500L
            }
            "HOME" -> {
                val ok = accessibility?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) == true
                result = if (ok) "Home opened." else "Home action unavailable."
                delayAfter = 500L
            }
            "FINISH" -> {
                task.finished = true
                val note = action.optString("note").ifBlank { aiReply }
                result = note
            }
            else -> result = "Unsupported action was skipped."
        }

        results.add(result)
        logSessionEvent("action", "$type: $result")
        if (task.finished) {
            task.history.addAll(results)
            speakAndListen(results.takeLast(6).joinToString(". "))
            return
        }
        showPillState("WYRA · action ${task.moves}/$MAX_AGENT_MOVES", true, "speaking")
        mainHandler.postDelayed({
            executeAiActions(actions, index + 1, results, aiReply, task)
        }, delayAfter)
    }

    private fun splitMultiStepCommand(cmd: String): List<String> {
        // Do not split ordinary sentences on the word "and" (e.g. recipes or questions).
        // Multi-step execution is only enabled by explicit sequencing phrases.
        val normalized = cmd
            .replace(" taruvatha ", " | ")
            .replace(" chesi ", " | ")
            .replace(" and then ", " | ")
            .replace(" then ", " | ")

        return normalized.split("|")
            .map { it.trim() }
            .filter {
                it.isNotEmpty() &&
                    it !in setOf("in", "it", "play it", "open it")
            }
            .take(MAX_MULTI_STEPS)
    }

    private fun executeMultiSteps(
        steps: List<String>,
        index: Int = 0
    ) {
        if (!isSessionActive || isStopping) {
            isExecutingSteps = false
            return
        }

        if (index >= steps.size) {
            isExecutingSteps = false
            speakAndListen("Steps complete. Next em cheyamantaru?")
            return
        }

        isExecutingSteps = true
        stopListening()

        val step = steps[index]

        showPillState(
            "Step ${index + 1}/${steps.size}: $step",
            true,
            "speaking"
        )

        when {
            step.startsWith("open ") || step.startsWith("launch ") -> {
                val appName = if (step.startsWith("open ")) {
                    step.removePrefix("open ")
                } else {
                    step.removePrefix("launch ")
                }.trim()

                val opened = forceOpenApp(appName)

                mainHandler.postDelayed(
                    { executeMultiSteps(steps, index + 1) },
                    if (opened) 2400L else 700L
                )
            }

            step.startsWith("navigate to ") -> {
                val dest = step.removePrefix("navigate to ").trim()
                navigateInMaps(dest)

                mainHandler.postDelayed(
                    { executeMultiSteps(steps, index + 1) },
                    1600L
                )
            }

            step.startsWith("search ") -> {
                val q = step.removePrefix("search ").trim()
                val acc = WyraAccessibilityService.instance

                if (acc != null) {
                    acc.searchInActiveApp(q)
                } else {
                    sendAccessibilityAction("search:$q")
                }

                mainHandler.postDelayed(
                    { executeMultiSteps(steps, index + 1) },
                    2200L
                )
            }

            step.contains("play") &&
                (
                    step.contains("movie") ||
                        step.contains("video") ||
                        step.contains("song")
                    ) -> {
                val query = step.removePrefix("play ").trim()
                val acc = WyraAccessibilityService.instance

                if (acc != null && query.isNotEmpty()) {
                    acc.searchInActiveApp(query)
                }

                mainHandler.postDelayed({
                    if (isSessionActive && !isStopping) {
                        WyraAccessibilityService.instance?.clickNthResult(1)

                        mainHandler.postDelayed(
                            { executeMultiSteps(steps, index + 1) },
                            1200L
                        )
                    }
                }, 2200L)
            }

            step.startsWith("type ") -> {
                val text = step.removePrefix("type ").trim()
                val acc = WyraAccessibilityService.instance

                if (acc != null) {
                    acc.typeTextInFocusedOrAnyBox(text)
                } else {
                    sendAccessibilityAction("type:$text")
                }

                mainHandler.postDelayed(
                    { executeMultiSteps(steps, index + 1) },
                    1200L
                )
            }

            else -> {
                val acc = WyraAccessibilityService.instance

                if (acc != null) {
                    acc.performVoiceCommand(step)
                } else {
                    sendAccessibilityAction(step)
                }

                mainHandler.postDelayed(
                    { executeMultiSteps(steps, index + 1) },
                    1200L
                )
            }
        }
    }

    private fun sendAccessibilityAction(command: String) {
        val actionIntent = Intent(
            "com.wyra.ai.JARVIS_ACCESSIBILITY_COMMAND"
        ).apply {
            setPackage(packageName)
            putExtra("command", command)
        }

        sendBroadcast(actionIntent)
    }

    private fun getLastKnownLocationText(): String {
        val fineGranted = checkSelfPermission(
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val coarseGranted = checkSelfPermission(
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!fineGranted && !coarseGranted) {
            return "Location permission required"
        }

        return try {
            val lm = getSystemService(
                Context.LOCATION_SERVICE
            ) as LocationManager

            val providers = lm.getProviders(true)
            var best: Location? = null

            for (provider in providers) {
                try {
                    @Suppress("MissingPermission")
                    val location = lm.getLastKnownLocation(provider) ?: continue

                    if (best == null || location.accuracy < best.accuracy) {
                        best = location
                    }
                } catch (_: SecurityException) {
                }
            }

            val current = best ?: return "No recent location available"
            val geocoder = Geocoder(this, Locale.getDefault())

            @Suppress("DEPRECATION")
            val addresses = geocoder.getFromLocation(
                current.latitude,
                current.longitude,
                1
            )

            val address = addresses?.firstOrNull()

            listOfNotNull(
                address?.subLocality ?: address?.locality,
                address?.adminArea
            )
                .distinct()
                .joinToString(", ")
                .ifBlank { "Location address unavailable" }

        } catch (_: Exception) {
            "Unable to read current location"
        }
    }

    private fun stopSession() {
        if (isStopping) return

        isStopping = true
        isSessionActive = false
        isPaused = false
        isExecutingSteps = false
        logSessionEvent("stop", "WYRA session stopped")

        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.removeCallbacksAndMessages(null)

        destroyRecognizerNow()
        releaseSpeechFocus()

        try {
            tts?.stop()
        } catch (_: Exception) {
        }

        showPillState(standbyLabel(), false, "idle")

        val owner = sessionOwnerId

        val cleared = if (!owner.isNullOrBlank()) {
            try {
                SessionLockStore.clearIfOwnerMatches(this, owner)
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }

        val snapshot = SessionLockStore.read(this)

        val lockVerifiedClear =
            cleared && !snapshot.active && snapshot.ownerId == null

        sessionOwnerId = null
        sessionRequestId = null

        if (!lockVerifiedClear) {
            showPillState(
                "Session stopped; lock verification failed",
                false,
                "idle"
            )
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun terminateWithoutWakeResume() {
        if (isStopping) return

        isStopping = true
        isSessionActive = false
        isExecutingSteps = false

        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.removeCallbacksAndMessages(null)

        destroyRecognizerNow()
        releaseSpeechFocus()

        try {
            tts?.stop()
        } catch (_: Exception) {
        }

        sessionOwnerId = null
        sessionRequestId = null

        showPillState("Session ownership lost", false, "idle")

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun showPillState(
        text: String,
        listening: Boolean,
        mode: String
    ) {
        try {
            val visibleText = if (isSessionActive && !isStopping) {
                if (mode == "speaking") "WYRA · Speaking" else "WYRA · Listening"
            } else {
                text
            }
            overlayManager.show(visibleText)

            val stateIntent = Intent(
                this,
                JarvisOverlayManager::class.java
            ).apply {
                putExtra(EXTRA_RESULT_TEXT, visibleText)
                putExtra(EXTRA_IS_LISTENING, isSessionActive && !isStopping)
                putExtra(EXTRA_ANIMATION_MODE, mode)
            }

            sendBroadcast(
                Intent("com.wyra.ai.JARVIS_OVERLAY_STATE").apply {
                    setPackage(packageName)
                    putExtras(stateIntent.extras ?: Bundle())
                }
            )
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "WYRA Jarvis Session",
                NotificationManager.IMPORTANCE_LOW
            )

            val manager = getSystemService(NotificationManager::class.java)
            channel.setSound(null, null)
            channel.enableVibration(false)
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val builder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }

        return builder
            .setContentTitle("WYRA AI")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isSessionActive = false
        isStopping = true
        isExecutingSteps = false

        mainHandler.removeCallbacks(heartbeatRunnable)
        mainHandler.removeCallbacksAndMessages(null)

        destroyRecognizerNow()
        releaseSpeechFocus()

        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }

        try {
            showPillState(standbyLabel(), false, "idle")
        } catch (_: Exception) {
        }

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
