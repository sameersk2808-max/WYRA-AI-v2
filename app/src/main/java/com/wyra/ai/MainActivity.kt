package com.wyra.ai

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.*
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sin
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    companion object {
        const val EXTRA_START_VOICE = "start_voice"
        const val EXTRA_CAPTURE_SCREEN = "capture_screen"
        const val EXTRA_VISION_PROMPT = "vision_prompt"
        const val EXTRA_VOICE_QUERY = "voice_query"
        const val ACTION_SCREEN_ANALYSIS = "com.wyra.ai.SCREEN_ANALYSIS"

        private const val PROXY_URL =
            "https://script.google.com/macros/s/AKfycbwaMwXRitzJcMVbcvWJ3_scKsIcbgE35TzMPeqxEUPuTvl4TRDNNp3ht2v5w5GeQabB/exec"

        private const val REQUEST_WAKE_AUDIO = 100
        private const val REQUEST_NOTIFICATION = 101
        private const val REQUEST_SPEAK_AUDIO = 102
        private const val REQUEST_SCREEN_CAPTURE = 103
        private const val REQUEST_CALL_PERMS = 104
        private const val REQUEST_BACKUP_EXPORT = 106
        private const val REQUEST_BACKUP_IMPORT = 107
    }

    internal enum class CoreMode { IDLE, LISTENING, SPEAKING }

    private lateinit var tts: TextToSpeech
    private var speechRecognizer: SpeechRecognizer? = null

    private lateinit var root: LinearLayout
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var core: CoreView
    private lateinit var listeningView: WaveView
    private var tapRippleView: TapRippleView? = null

    private var currentLang = "en"
    private var appLanguage = "en"
    private var accountName = ""
    private var accountUnlocked = false
    private var wakeActive = false
    private var agentActive = false
    private var pendingAgentOverlayPermission = false
    private var pendingWakeOverlayPermission = false
    private var screenReceiverRegistered = false
    private val screenAnalysisReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val reply = intent?.getStringExtra(ScreenCaptureService.EXTRA_VISION_REPLY).orEmpty()
            if (reply.isNotBlank()) {
                runOnUiThread {
                    addMessage("WYRA / SCREEN", reply)
                    if (!speaking && agentActive) speak(reply)
                }
            }
        }
    }
    private var listening = false
    private var speaking = false
    private var textOnlyResponse = false
    private var voicePitch = 1.0f
    private var voiceSpeed = 1.0f
    private var pendingVisionPrompt = ""
    private var pendingCallName: String? = null
    private var geminiVaultUnlocked = false
    private var pendingBackupBytes: ByteArray? = null
    private var pendingBackupPassword: CharArray? = null

    private val cyan = Color.rgb(92, 226, 255)
    private val blue = Color.rgb(103, 132, 255)
    private val violet = Color.rgb(177, 130, 255)
    private val green = Color.rgb(105, 235, 190)
    private val red = Color.rgb(255, 112, 139)
    private val white = Color.WHITE
    private val muted = Color.rgb(157, 174, 207)
    private val dark = Color.rgb(7, 10, 27)

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

    private fun panel(
        color: Int = Color.rgb(15, 20, 43),
        stroke: Int = cyan,
        radius: Int = 20,
        strokeWidth: Int = 1
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(strokeWidth), stroke)
        }
    }

    private fun tr(value: String): String {
        if (appLanguage == "en") return value
        val te = mapOf(
            "YOUR PRIVATE LOCAL ACCOUNT" to "మీ వ్యక్తిగత స్థానిక ఖాతా",
            "CREATE YOUR ACCOUNT" to "మీ ఖాతాను సృష్టించండి",
            "APP LANGUAGE" to "యాప్ భాష",
            "COMMAND VOICE LANGUAGE" to "కమాండ్ వాయిస్ భాష",
            "CREATE WYRA ACCOUNT" to "WYRA ఖాతా సృష్టించండి",
            "WELCOME BACK" to "మళ్లీ స్వాగతం",
            "Tap your name to sign in." to "సైన్ ఇన్ చేయడానికి మీ పేరును నొక్కండి.",
            "Enter your password" to "మీ పాస్‌వర్డ్ నమోదు చేయండి",
            "UNLOCK WYRA" to "WYRA తెరవండి",
            "BACK" to "వెనక్కి",
            "‹   BACK" to "‹   వెనక్కి",
            "S Y S T E M   C O N T R O L S" to "సిస్టమ్ నియంత్రణలు",
            "English Voice : en-IN" to "ఇంగ్లీష్ వాయిస్ : en-IN",
            "Telugu Voice : te-IN" to "తెలుగు వాయిస్ : te-IN",
            "Hindi Voice : hi-IN" to "హిందీ వాయిస్ : hi-IN",
            "🎚   PITCH & SPEED SETTINGS" to "🎚   వాయిస్ వేగం & పిచ్",
            "♿   ACCESSIBILITY SETTINGS" to "♿   యాక్సెసిబిలిటీ సెట్టింగ్స్",
            "🔔   NOTIFICATION READER ACCESS" to "🔔   నోటిఫికేషన్ రీడర్ అనుమతి",
            "🔋   BATTERY / BACKGROUND SETTINGS" to "🔋   బ్యాటరీ / బ్యాక్‌గ్రౌండ్ సెట్టింగ్స్",
            "⚙   OPEN SETTINGS NOW" to "⚙   సెట్టింగ్స్ తెరవండి",
            "HOW TO USE, SETTINGS & COMMANDS" to "ఎలా ఉపయోగించాలి, సెట్టింగ్స్ & కమాండ్స్",
            "SETTINGS SAVE AUTOMATICALLY" to "సెట్టింగ్స్ ఆటోమేటిక్‌గా సేవ్ అవుతాయి",
            "LOW  0.5x                         HIGH  2.0x" to "తక్కువ 0.5x                         ఎక్కువ 2.0x",
            "SLOW  0.5x                         FAST  2.0x" to "నెమ్మది 0.5x                         వేగం 2.0x",
            "PERSONAL INTELLIGENCE SYSTEM" to "వ్యక్తిగత తెలివైన సహాయక వ్యవస్థ",
            "WYRA  /  CONVERSATION" to "WYRA  /  సంభాషణ",
            "▶  START AGENT" to "▶  ఏజెంట్ ప్రారంభించు",
            "■  STOP" to "■  ఆపు",
            "‹   BACK TO HOME" to "‹   హోమ్‌కు వెనక్కి",
            "OPEN WYRA RELEASE PAGE" to "WYRA విడుదల పేజీ తెరవండి",
            "VOICE CONFIGURATION" to "వాయిస్ అమరికలు",
            "CUSTOMIZE YOUR WYRA VOICE" to "మీ WYRA వాయిస్‌ను మార్చండి",
            "VOICE PITCH" to "వాయిస్ పిచ్",
            "VOICE SPEED" to "వాయిస్ వేగం",
            "🔊   TEST WYRA VOICE" to "🔊   WYRA వాయిస్ పరీక్షించండి",
            "↺   RESET TO DEFAULT" to "↺   డిఫాల్ట్‌కు మార్చండి",
        )
        val hi = mapOf(
            "YOUR PRIVATE LOCAL ACCOUNT" to "आपका निजी स्थानीय खाता",
            "CREATE YOUR ACCOUNT" to "अपना खाता बनाएँ",
            "APP LANGUAGE" to "ऐप की भाषा",
            "COMMAND VOICE LANGUAGE" to "कमांड की आवाज़ की भाषा",
            "CREATE WYRA ACCOUNT" to "WYRA खाता बनाएँ",
            "WELCOME BACK" to "वापसी पर स्वागत है",
            "Tap your name to sign in." to "साइन इन करने के लिए अपना नाम टैप करें।",
            "Enter your password" to "अपना पासवर्ड दर्ज करें",
            "UNLOCK WYRA" to "WYRA खोलें",
            "BACK" to "वापस",
            "‹   BACK" to "‹   वापस",
            "S Y S T E M   C O N T R O L S" to "सिस्टम नियंत्रण",
            "English Voice : en-IN" to "अंग्रेज़ी आवाज़ : en-IN",
            "Telugu Voice : te-IN" to "तेलुगु आवाज़ : te-IN",
            "Hindi Voice : hi-IN" to "हिंदी आवाज़ : hi-IN",
            "🎚   PITCH & SPEED SETTINGS" to "🎚   आवाज़ की गति और पिच",
            "♿   ACCESSIBILITY SETTINGS" to "♿   एक्सेसिबिलिटी सेटिंग्स",
            "🔔   NOTIFICATION READER ACCESS" to "🔔   नोटिफिकेशन रीडर अनुमति",
            "🔋   BATTERY / BACKGROUND SETTINGS" to "🔋   बैटरी / बैकग्राउंड सेटिंग्स",
            "⚙   OPEN SETTINGS NOW" to "⚙   सेटिंग्स अभी खोलें",
            "HOW TO USE, SETTINGS & COMMANDS" to "उपयोग, सेटिंग्स और कमांड",
            "W Y R A   U S E R   G U I D E" to "WYRA उपयोगकर्ता मार्गदर्शिका",
            "W Y R A   U S E R   GUIDE" to "WYRA उपयोगकर्ता मार्गदर्शिका",
            "S Y S T E M   C O N T R O L S" to "सिस्टम नियंत्रण",
            "APP LANGUAGE" to "ऐप की भाषा",
            "COMMAND VOICE LANGUAGE" to "कमांड की आवाज़ की भाषा",
            "🎚   PITCH & SPEED SETTINGS" to "🎚   आवाज़ की गति और पिच",
            "♿   ACCESSIBILITY SETTINGS" to "♿   एक्सेसिबिलिटी सेटिंग्स",
            "🔔   NOTIFICATION READER ACCESS" to "🔔   नोटिफिकेशन अनुमति",
            "🔋   BATTERY / BACKGROUND SETTINGS" to "🔋   बैटरी / बैकग्राउंड सेटिंग्स",
            "⚙   OPEN SETTINGS NOW" to "⚙   सेटिंग्स अभी खोलें",
            "↻   CHECK WYRA APP UPDATE" to "↻   WYRA ऐप अपडेट जाँचें",
            "PRIVACY DASHBOARD" to "गोपनीयता डैशबोर्ड",
            "START WAKE MODE" to "वेक मोड शुरू करें",
            "‹   BACK TO HOME" to "‹   होम पर वापस जाएँ",
            "▶   WAKE MODE" to "▶   वेक मोड शुरू करें",
            "■   STOP WAKE MODE" to "■   वेक मोड बंद करें",
            "English Voice : en-IN" to "अंग्रेज़ी आवाज़ : en-IN",
            "Telugu Voice : te-IN" to "तेलुगु आवाज़ : te-IN",
            "Hindi Voice : hi-IN" to "हिंदी आवाज़ : hi-IN",
            "Open Android Settings and search Notification access." to "Android सेटिंग्स खोलें और नोटिफिकेशन अनुमति खोजें।",
            "SETTINGS SAVE AUTOMATICALLY" to "सेटिंग्स अपने आप सेव होती हैं",
            "STOP WYRA" to "WYRA बंद करें",
            "STOP" to "बंद करें",
            "SEND" to "भेजें",
            "SPEAK" to "बोलें",
            "TYPE A COMMAND..." to "कमांड लिखें...",
            "Microphone permission: " to "माइक्रोफोन अनुमति: ",
            "Screen sharing: " to "स्क्रीन शेयरिंग: ",
            "Notification access: " to "नोटिफिकेशन अनुमति: ",
            "Accessibility: " to "एक्सेसिबिलिटी: ",
            "Battery optimization exemption: " to "बैटरी प्रतिबंध छूट: ",
            "🔔   AUTO-READ NOTIFICATIONS: ON" to "🔔   नोटिफिकेशन अपने आप पढ़ें: चालू",
            "🔕   AUTO-READ NOTIFICATIONS: OFF" to "🔕   नोटिफिकेशन अपने आप पढ़ें: बंद",
            "PRIVACY DASHBOARD  •  Android controls permissions. Screen sharing stays visible and can be stopped from WYRA." to "गोपनीयता डैशबोर्ड • Android अनुमतियों को नियंत्रित करता है। स्क्रीन शेयरिंग दिखाई देती है और WYRA से बंद की जा सकती है।",
            "↻   CHECK WYRA APP UPDATE" to "↻   WYRA ऐप अपडेट जाँचें",
            "⚙   OPEN SETTINGS NOW" to "⚙   सेटिंग्स अभी खोलें",
            "SETTINGS SAVE AUTOMATICALLY" to "सेटिंग्स अपने आप सेव होती हैं",
            "LOW  0.5x                         HIGH  2.0x" to "कम 0.5x                         अधिक 2.0x",
            "SLOW  0.5x                         FAST  2.0x" to "धीमा 0.5x                         तेज़ 2.0x",
            "PERSONAL INTELLIGENCE SYSTEM" to "व्यक्तिगत बुद्धिमान सहायक प्रणाली",
            "WYRA  /  CONVERSATION" to "WYRA  /  बातचीत",
            "▶  START AGENT" to "▶  एजेंट शुरू करें",
            "■  STOP" to "■  रोकें",
            "‹   BACK TO HOME" to "‹   होम पर वापस जाएँ",
            "OPEN WYRA RELEASE PAGE" to "WYRA रिलीज़ पेज खोलें",
            "VOICE CONFIGURATION" to "आवाज़ की सेटिंग",
            "CUSTOMIZE YOUR WYRA VOICE" to "अपनी WYRA आवाज़ बदलें",
            "VOICE PITCH" to "आवाज़ का पिच",
            "VOICE SPEED" to "आवाज़ की गति",
            "🔊   TEST WYRA VOICE" to "🔊   WYRA आवाज़ जाँचें",
            "↺   RESET TO DEFAULT" to "↺   डिफ़ॉल्ट पर रीसेट करें",
        )
        return (if (appLanguage == "te") te[value] else hi[value]) ?: value
    }

    private fun label(
        value: String,
        size: Float,
        color: Int = white,
        bold: Boolean = false
    ): TextView {
        return TextView(this).apply {
            text = tr(value)
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(null, Typeface.BOLD)
        }
    }

    private fun makeButton(
        value: String,
        color: Int = cyan,
        filled: Boolean = false,
        height: Int = 58
    ): TextView {
        return TextView(this).apply {
            text = tr(value)
            textSize = 16f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (filled) Color.BLACK else color)
            background = panel(
                if (filled) color else Color.rgb(19, 25, 53),
                color,
                22,
                1
            )
            isClickable = true
            isFocusable = true
            elevation = dp(3).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(height)
            ).apply {
                bottomMargin = dp(10)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("wyra_voice", MODE_PRIVATE)
        voicePitch = prefs.getFloat("pitch", 1.0f).coerceIn(0.5f, 2.0f)
        voiceSpeed = prefs.getFloat("speed", 1.0f).coerceIn(0.5f, 2.0f)
        currentLang = prefs.getString("language", "en") ?: "en"
        appLanguage = getSharedPreferences("wyra_app_settings", MODE_PRIVATE).getString("app_language", "en") ?: "en"

        tts = TextToSpeech(this, this)

        window.statusBarColor = Color.rgb(5, 8, 22)
        window.navigationBarColor = Color.rgb(5, 8, 22)

        // Password-free launch: open the main WYRA screen directly.
        // Keep the existing saved display name when available; no login gate.
        accountName = accountPrefs().getString("name", "WYRA User") ?: "WYRA User"
        unlockAccount()
    }

    private fun accountPrefs() = getSharedPreferences("wyra_local_account", MODE_PRIVATE)

    private fun accountExists(): Boolean =
        accountPrefs().contains("name") &&
            accountPrefs().contains("salt") &&
            accountPrefs().contains("password_hash")

    private fun passwordHash(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, 160000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun showAccountGate() {
        // Keep the local account across normal app launches. A fresh install or
        // cleared app data returns to first-time setup.
        if (accountExists()) {
            accountName = accountPrefs().getString("name", "WYRA User") ?: "WYRA User"
            unlockAccount()
            return
        }
        accountUnlocked = false
        root = createRoot()
        root.gravity = Gravity.CENTER
        root.addView(label("W Y R A   A I", 27f, cyan, true))
        root.addView(label("YOUR PRIVATE LOCAL ACCOUNT", 12f, muted), LinearLayout.LayoutParams(-1, dp(42)))

        if (!accountExists()) {
            root.addView(label("CREATE YOUR ACCOUNT", 18f, white, true), LinearLayout.LayoutParams(-1, dp(48)))
            val nameInput = EditText(this).apply {
                hint = "Your name"
                setSingleLine(true)
                setTextColor(white)
                setHintTextColor(muted)
                background = panel(Color.rgb(15, 20, 43), cyan, 18)
                setPadding(dp(14), 0, dp(14), 0)
            }
            val passwordInput = EditText(this).apply {
                hint = "Create password (at least 6 characters)"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                setTextColor(white)
                setHintTextColor(muted)
                background = panel(Color.rgb(15, 20, 43), cyan, 18)
                setPadding(dp(14), 0, dp(14), 0)
            }
            val confirmInput = EditText(this).apply {
                hint = "Confirm password"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                setTextColor(white)
                setHintTextColor(muted)
                background = panel(Color.rgb(15, 20, 43), cyan, 18)
                setPadding(dp(14), 0, dp(14), 0)
            }
            root.addView(nameInput, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(12) })
            root.addView(passwordInput, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(12) })
            root.addView(confirmInput, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(12) })
            root.addView(label("APP LANGUAGE", 12f, muted, true), LinearLayout.LayoutParams(-1, dp(28)))
            val appLanguageSpinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("English", "తెలుగు", "हिन्दी"))
                setSelection(listOf("en", "te", "hi").indexOf(appLanguage).coerceAtLeast(0))
            }
            root.addView(appLanguageSpinner, LinearLayout.LayoutParams(-1, dp(46)).apply { bottomMargin = dp(6) })
            root.addView(label("COMMAND VOICE LANGUAGE", 12f, muted, true), LinearLayout.LayoutParams(-1, dp(28)))
            val commandLanguageSpinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Telugu + English (Tenglish)", "Telugu", "English", "Hindi"))
                setSelection(when (currentLang) { "te" -> 1; "en" -> 2; "hi" -> 3; else -> 0 })
            }
            root.addView(commandLanguageSpinner, LinearLayout.LayoutParams(-1, dp(46)).apply { bottomMargin = dp(12) })
            val create = makeButton("CREATE WYRA ACCOUNT", green, true, 56)
            create.setOnClickListener {
                val name = nameInput.text.toString().trim()
                val password = passwordInput.text.toString()
                val confirm = confirmInput.text.toString()
                if (name.isBlank()) {
                    Toast.makeText(this, "Enter your name.", Toast.LENGTH_SHORT).show()
                } else if (password.length < 6) {
                    Toast.makeText(this, "Use at least 6 characters for your password.", Toast.LENGTH_SHORT).show()
                } else if (password != confirm) {
                    Toast.makeText(this, "Passwords do not match.", Toast.LENGTH_SHORT).show()
                } else {
                    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                    val hash = passwordHash(password.toCharArray(), salt)
                    appLanguage = listOf("en", "te", "hi")[appLanguageSpinner.selectedItemPosition.coerceIn(0, 2)]
                    currentLang = when (commandLanguageSpinner.selectedItemPosition) { 0 -> "te-en"; 1 -> "te"; 2 -> "en"; else -> "hi" }
                    getSharedPreferences("wyra_app_settings", MODE_PRIVATE).edit().putString("app_language", appLanguage).apply()
                    saveVoiceSettings()
                    accountPrefs().edit()
                        .putString("name", name)
                        .putString("salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
                        .putString("password_hash", android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP))
                        .apply()
                    accountName = name
                    unlockAccount()
                }
            }
            root.addView(create)
        } else {
            accountName = accountPrefs().getString("name", "WYRA User") ?: "WYRA User"
            val accountCard = makeButton("👤   $accountName", cyan, false, 64)
            accountCard.setOnClickListener { showPasswordEntry() }
            root.addView(label("WELCOME BACK", 17f, white, true), LinearLayout.LayoutParams(-1, dp(55)))
            root.addView(accountCard)
            root.addView(label("Tap your name to sign in.", 12f, muted))
        }
        setContentView(root)
    }

    private fun showPasswordEntry() {
        root = createRoot()
        root.gravity = Gravity.CENTER
        root.addView(label("W Y R A   A I", 27f, cyan, true))
        root.addView(label(accountName, 19f, white, true), LinearLayout.LayoutParams(-1, dp(55)))
        val passwordInput = EditText(this).apply {
            hint = "Enter your password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setTextColor(white)
            setHintTextColor(muted)
            background = panel(Color.rgb(15, 20, 43), cyan, 18)
            setPadding(dp(14), 0, dp(14), 0)
        }
        root.addView(passwordInput, LinearLayout.LayoutParams(-1, dp(56)).apply { bottomMargin = dp(14) })
        val login = makeButton("UNLOCK WYRA", green, true, 56)
        login.setOnClickListener {
            val password = passwordInput.text.toString()
            val prefs = accountPrefs()
            val saltText = prefs.getString("salt", null)
            val hashText = prefs.getString("password_hash", null)
            try {
                val salt = android.util.Base64.decode(saltText, android.util.Base64.NO_WRAP)
                val expected = android.util.Base64.decode(hashText, android.util.Base64.NO_WRAP)
                val actual = passwordHash(password.toCharArray(), salt)
                if (java.security.MessageDigest.isEqual(expected, actual)) {
                    unlockAccount()
                } else {
                    passwordInput.text.clear()
                    Toast.makeText(this, "Incorrect password.", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                Toast.makeText(this, "Account data could not be read.", Toast.LENGTH_LONG).show()
            }
        }
        root.addView(login)
        val back = makeButton("BACK", cyan, false, 48)
        back.setOnClickListener { showAccountGate() }
        root.addView(back)
        setContentView(root)
    }

    private fun unlockAccount() {
        accountUnlocked = true
        registerScreenAnalysisReceiver()
        showHome()
        if (intent?.getBooleanExtra(EXTRA_START_VOICE, false) == true) {
            intent.removeExtra(EXTRA_START_VOICE)
            window.decorView.postDelayed({ if (accountUnlocked) startVoiceInput() }, 500)
        }
        handleVisionIntent(intent)
        handleVoiceQueryIntent(intent)
    }

    private fun handleVoiceQueryIntent(intent: Intent?) {
        val query = intent?.getStringExtra(EXTRA_VOICE_QUERY)?.trim().orEmpty()
        if (query.isNotBlank()) {
            intent?.removeExtra(EXTRA_VOICE_QUERY)
            addMessage("YOU", query)
            handleUserMessage(query)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev != null && ev.action == MotionEvent.ACTION_DOWN) {
            showTapRipple(ev.rawX, ev.rawY)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun showTapRipple(x: Float, y: Float) {
        runOnUiThread {
            if (tapRippleView == null) {
                tapRippleView = TapRippleView(this).apply {
                    isClickable = false
                    isFocusable = false
                }
                addContentView(
                    tapRippleView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
            }
            tapRippleView?.trigger(x, y)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleVisionIntent(intent)
        handleVoiceQueryIntent(intent)
    }

    private fun handleVisionIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_CAPTURE_SCREEN, false) == true) {
            val prompt = intent.getStringExtra(EXTRA_VISION_PROMPT)
                ?: "Describe what is visible on my screen."

            intent.removeExtra(EXTRA_CAPTURE_SCREEN)
            intent.removeExtra(EXTRA_VISION_PROMPT)

            requestScreenCapture(prompt)
        }

        val reply = intent?.getStringExtra(
            ScreenCaptureService.EXTRA_VISION_REPLY
        )

        if (!reply.isNullOrBlank()) {
            intent.removeExtra(ScreenCaptureService.EXTRA_VISION_REPLY)
            addMessage("WYRA", reply)
            speak(reply)
        }
    }

    private fun requestScreenCapture(prompt: String) {
        pendingVisionPrompt = prompt

        try {
            val manager = getSystemService(
                MEDIA_PROJECTION_SERVICE
            ) as MediaProjectionManager

            addMessage(
                "WYRA",
                "Please approve Android's screen capture permission."
            )

            @Suppress("DEPRECATION")
            startActivityForResult(
                manager.createScreenCaptureIntent(),
                REQUEST_SCREEN_CAPTURE
            )
        } catch (_: Exception) {
            agentActive = false
            if (::status.isInitialized) { status.text = "●  AGENT STOPPED"; status.setTextColor(red) }
            addMessage("WYRA", "Unable to request screen capture permission. Agent stopped.")
        }
    }

    @Deprecated("Deprecated Android API used for MediaProjection consent result")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == REQUEST_BACKUP_EXPORT) {
            val bytes = pendingBackupBytes
            pendingBackupBytes = null
            if (resultCode == RESULT_OK && data?.data != null && bytes != null) {
                try {
                    contentResolver.openOutputStream(data.data!!)?.use { it.write(bytes) }
                        ?: throw IllegalStateException("Could not open the selected backup location.")
                    Toast.makeText(this, "Encrypted WYRA backup saved. Keep the file and password safe.", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Backup save failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        if (requestCode == REQUEST_BACKUP_IMPORT) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) promptBackupRestorePassword(uri)
            return
        }

        if (requestCode == REQUEST_SCREEN_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                val serviceIntent = Intent(
                    this,
                    ScreenCaptureService::class.java
                ).apply {
                    putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                    putExtra(ScreenCaptureService.EXTRA_PROMPT, pendingVisionPrompt)
                }

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(serviceIntent)
                    } else {
                        startService(serviceIntent)
                    }
                    addMessage("WYRA", "Screen sharing is active. WYRA voice session is starting; the floating pill should appear when the service starts.")
                    if (agentActive) {
                        val voiceIntent = Intent(this, JarvisSessionService::class.java).apply {
                            action = JarvisSessionService.ACTION_START_SESSION
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(voiceIntent) else startService(voiceIntent)
                    }
                } catch (_: Exception) {
                    agentActive = false
                    if (::status.isInitialized) { status.text = "●  AGENT STOPPED"; status.setTextColor(red) }
                    addMessage("WYRA", "Unable to start screen monitoring. Agent stopped.")
                }
            } else {
                agentActive = false
                if (::status.isInitialized) { status.text = "●  AGENT STOPPED"; status.setTextColor(red) }
                addMessage("WYRA", "Screen capture permission was cancelled. Agent stopped.")
            }
            pendingVisionPrompt = ""
        }
    }

    private fun saveVoiceSettings() {
        getSharedPreferences("wyra_voice", MODE_PRIVATE)
            .edit()
            .putFloat("pitch", voicePitch)
            .putFloat("speed", voiceSpeed)
            .putString("language", currentLang)
            .apply()
        applyVoiceSettings()
    }

    private fun applyVoiceSettings() {
        if (::tts.isInitialized) {
            tts.setPitch(voicePitch)
            tts.setSpeechRate(voiceSpeed)
        }
    }

    private fun createRoot(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.rgb(5, 8, 22),
                    Color.rgb(13, 17, 43),
                    Color.rgb(30, 13, 53)
                )
            )
        }
    }

    private fun showHome() {
        root = createRoot()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val menu = label("☰", 27f, cyan, true)
        menu.setOnClickListener { showGuide() }
        header.addView(menu, LinearLayout.LayoutParams(dp(45), dp(55)))

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        heading.addView(label("W Y R A   A I", 25f, cyan, true))
        heading.addView(label("PERSONAL INTELLIGENCE SYSTEM", 10f, muted))

        header.addView(heading, LinearLayout.LayoutParams(0, dp(58), 1f))

        val settings = label("⚙", 27f, cyan, true)
        settings.setOnClickListener { showSettings() }
        header.addView(settings, LinearLayout.LayoutParams(dp(45), dp(55)))

        root.addView(header)

        core = CoreView()
        core.alpha = 0f
        core.scaleX = 0.72f
        core.scaleY = 0.72f
        core.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(500)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
        root.addView(core, LinearLayout.LayoutParams(-1, dp(215)))

        status = label(
            if (agentActive) "●  AGENT ACTIVE" else "●  AGENT STOPPED",
            14f,
            if (agentActive) green else cyan,
            true
        )
        root.addView(status, LinearLayout.LayoutParams(-1, dp(35)))

        val chatPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(15, 19, 42), Color.rgb(25, 22, 57))
            ).apply {
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.rgb(72, 79, 125))
            }
        }

        chatPanel.addView(
            label("WYRA  /  CONVERSATION", 14f, cyan, true).apply {
                gravity = Gravity.START
            }
        )

        chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(12))
        }

        scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(chat)
        }

        chatPanel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(
            chatPanel,
            LinearLayout.LayoutParams(-1, 0, 1f).apply {
                topMargin = dp(8)
                bottomMargin = dp(10)
            }
        )

        addMessage("WYRA", "Hello! I am WYRA AI.\nHow can I help you?")

        listeningView = WaveView()
        listeningView.visibility = View.GONE

        root.addView(
            listeningView,
            LinearLayout.LayoutParams(-1, dp(48)).apply {
                bottomMargin = dp(8)
            }
        )

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        input = EditText(this).apply {
            hint = "Enter your command..."
            textSize = 15f
            setTextColor(white)
            setHintTextColor(muted)
            setSingleLine(true)
            setPadding(dp(14), 0, dp(10), 0)
            background = panel(Color.rgb(15, 20, 43), cyan, 24)
        }

        inputRow.addView(
            input,
            LinearLayout.LayoutParams(0, dp(55), 1f).apply {
                marginEnd = dp(7)
            }
        )

        val send = makeButton("➤", cyan, true, 55)
        send.textSize = 25f
        inputRow.addView(send, LinearLayout.LayoutParams(dp(60), dp(55)))

        send.setOnClickListener {
            val message = input.text.toString().trim()
            if (message.isNotEmpty()) {
                addMessage("YOU", message)
                input.text.clear()
                textOnlyResponse = true
                handleUserMessage(message)
            }
        }

        val inputRowParams = LinearLayout.LayoutParams(-1, dp(55)).apply {
            bottomMargin = dp(8)
        }

        val voiceControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val micButton = makeButton("▶  WAKE MODE", green, true, 54).apply {
            textSize = 14f
            setOnClickListener { startWakeService() }
        }
        val screenButton = makeButton("▣  SCREEN ACCESS", cyan, false, 54).apply {
            textSize = 14f
            setOnClickListener { startScreenMonitoring() }
        }
        voiceControls.addView(micButton, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
            marginEnd = dp(6)
        })
        voiceControls.addView(screenButton, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
            marginStart = dp(6)
        })

        val stopControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val stopMic = makeButton("■  STOP MIC", red, false, 48).apply {
            textSize = 14f
            setOnClickListener { stopAllMicrophoneListening() }
        }
        val stopScreen = makeButton("■  STOP SCREEN", red, false, 48).apply {
            textSize = 14f
            setOnClickListener {
                stopService(Intent(this@MainActivity, ScreenCaptureService::class.java))
                agentActive = false
                addMessage("WYRA", "Screen sharing stopped.")
            }
        }
        stopControls.addView(stopMic, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(6)
        })
        stopControls.addView(stopScreen, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(6)
        })

        // Microphone wake detection and Android-approved screen sharing are separate controls.
        root.addView(inputRow, inputRowParams)
        root.addView(voiceControls)
        root.addView(stopControls)

        setContentView(root)
        syncCoreMode()
    }

    private fun showGuide() {
        root = createRoot()

        val back = makeButton("‹   BACK TO HOME", cyan, false, 48)
        back.setOnClickListener { showHome() }
        root.addView(back, LinearLayout.LayoutParams(dp(180), dp(48)).apply { bottomMargin = dp(10) })

        root.addView(label("W Y R A   U S E R   G U I D E", 22f, cyan, true), LinearLayout.LayoutParams(-1, dp(42)))
        root.addView(label("HOW TO USE, SETTINGS & COMMANDS", 11f, muted), LinearLayout.LayoutParams(-1, dp(24)))

        val guideScroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(24))
        }

        fun addSection(title: String, body: String, accentColor: Int = cyan) {
            val hindiGuide = mapOf(
                "1. SETUP & WAKE MODE" to ("1. सेटअप और वेक मोड" to "• Appలో WAKE MODE నొక్కండి.\n• పైన WYRA floating pill కనిపిస్తుంది; command చెప్పండి.\n• STOP నొక్కితే mic ఆగుతుంది."),
                "2. ALL VOICE & TEXT COMMANDS" to ("2. सभी वॉइस और टेक्स्ट कमांड" to "• 'YouTube और Chrome खोलो' → स्प्लिट स्क्रीन।\n• 'स्क्रीनशॉट लो' → स्क्रीनशॉट लें।\n• 'पहला रिजल्ट खोलो' / 'दूसरा रिजल्ट खोलो' → परिणाम खोलें।\n• 'Play Store में [ऐप] खोजो' → ऐप खोजें।\n• 'Spotify पर [गाना] चलाओ' → गाना चलाएँ।\n• 'टॉर्च चालू करो' → टॉर्च चालू करें।\n• 'शाम 4 बजे रिमाइंडर लगाओ' → रिमाइंडर सेट करें।\n• 'Instagram खोलो' → Instagram खोलें।\n• सामान्य सवालों के लिए WYRA से सीधे पूछें।")
            )
            val teluguGuide = mapOf(
                "1. SETUP & WAKE MODE" to ("1. సెటప్ & వేక్ మోడ్" to "• Appలో WAKE MODE నొక్కండి.\n• పైన WYRA floating pill కనిపిస్తుంది; command చెప్పండి.\n• STOP నొక్కితే mic ఆగుతుంది."),
                "2. ALL VOICE & TEXT COMMANDS" to ("2. వాయిస్ & టెక్స్ట్ కమాండ్స్" to "• 'YouTube open cheyyi' / 'Chrome open cheyyi' → యాప్ తెరుస్తుంది.\n• 'Screenshot teeyi' → స్క్రీన్‌షాట్ తీస్తుంది.\n• 'First result open cheyyi' → మొదటి ఫలితాన్ని తెరుస్తుంది.\n• 'Play Store lo app search cheyyi' → యాప్ కోసం వెతుకుతుంది.\n• 'Torch on' / 'Torch off' → ఫ్లాష్‌లైట్ నియంత్రిస్తుంది.\n• 'Reminder set cheyyi' → రిమైండర్ సెట్ చేస్తుంది.\n• సాధారణ ప్రశ్నలు WYRAని నేరుగా అడగండి.")
            )
            val translated = when (appLanguage) {
                "hi" -> hindiGuide[title]
                "te" -> teluguGuide[title]
                else -> null
            }
            val shownTitle = translated?.first ?: title
            val shownBody = translated?.second ?: body
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = panel(Color.rgb(18, 22, 49), accentColor, 18, 1)
            }
            card.addView(label(shownTitle, 15f, accentColor, true).apply { gravity = Gravity.START })
            card.addView(label(shownBody, 13f, white, false).apply {
                gravity = Gravity.START
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(3).toFloat(), 1f)
            })
            content.addView(card, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            })
        }

        addSection(
            "1. SETUP & WAKE MODE",
            "• ⚙ Settings → Accessibility ON → Start Wake Mode.\n" +
            "• Tap WAKE MODE → the WYRA floating pill appears and listens for your command.\n" +
            "• Next em cheyyali UI stays unchanged.",
            green
        )

        addSection(
            "2. ALL VOICE & TEXT COMMANDS",
            "• 'YouTube और Chrome खोलो' → स्प्लिट स्क्रीन।\n" +
            "• 'स्क्रीनशॉट लो' → स्क्रीनशॉट लें।\n" +
            "• 'पहला रिजल्ट खोलो' / 'दूसरा रिजल्ट खोलो' → परिणाम खोलें।\n" +
            "• 'Play Store में [ऐप] खोजो' → ऐप खोजें।\n" +
            "• 'Spotify पर [गाना] चलाओ' → गाना चलाएँ।\n" +
            "• 'टॉर्च चालू करो' → टॉर्च चालू करें।\n" +
            "• 'शाम 4 बजे डिनर का रिमाइंडर लगाओ' → रिमाइंडर सेट करें।\n" +
            "• 'Instagram खोलो' / 'WhatsApp खोलो' → ऐप खोलें।\n" +
            "• सामान्य सवालों के लिए WYRA से सीधे पूछें।",
            cyan
        )

        val openSettingsBtn = makeButton("⚙   OPEN SETTINGS NOW", cyan, true, 54)
        openSettingsBtn.setOnClickListener { showSettings() }
        content.addView(openSettingsBtn)

        guideScroll.addView(content)
        root.addView(guideScroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        setContentView(root)
    }

    private fun showSettings() {
        root = createRoot()

        val back = makeButton("‹   BACK", cyan, false, 48)
        back.setOnClickListener { showHome() }
        root.addView(back, LinearLayout.LayoutParams(dp(125), dp(48)).apply { bottomMargin = dp(12) })

        root.addView(label("W Y R A   A I", 27f, cyan, true), LinearLayout.LayoutParams(-1, dp(55)))
        root.addView(label("S Y S T E M   C O N T R O L S", 13f, muted), LinearLayout.LayoutParams(-1, dp(40)))

        val voicePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = panel(Color.rgb(20, 24, 55), cyan, 22)
        }

        voicePanel.addView(label("APP LANGUAGE", 12f, muted, true))
        val appLanguageSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("English", "తెలుగు", "हिन्दी"))
            setSelection(listOf("en", "te", "hi").indexOf(appLanguage).coerceAtLeast(0))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val selectedLanguage = listOf("en", "te", "hi")[position]
                    if (selectedLanguage != appLanguage) {
                        appLanguage = selectedLanguage
                        getSharedPreferences("wyra_app_settings", MODE_PRIVATE).edit().putString("app_language", appLanguage).apply()
                        showSettings()
                    }
                }
            }
        }
        voicePanel.addView(appLanguageSpinner, LinearLayout.LayoutParams(-1, dp(46)))
        voicePanel.addView(label("COMMAND VOICE LANGUAGE", 12f, muted, true))

        val englishVoice = makeButton("English Voice : en-IN", cyan, currentLang == "en", 55)
        englishVoice.setOnClickListener {
            currentLang = "en"
            updateLanguage()
            saveVoiceSettings()
            showSettings()
        }
        voicePanel.addView(englishVoice)

        val teluguVoice = makeButton("Telugu Voice : te-IN", cyan, currentLang == "te", 55)
        teluguVoice.setOnClickListener {
            currentLang = "te"
            updateLanguage()
            saveVoiceSettings()
            showSettings()
        }
        voicePanel.addView(teluguVoice)

        val hindiVoice = makeButton("Hindi Voice : hi-IN", cyan, currentLang == "hi", 55)
        hindiVoice.setOnClickListener {
            currentLang = "hi"
            updateLanguage()
            saveVoiceSettings()
            showSettings()
        }
        voicePanel.addView(hindiVoice)

        root.addView(voicePanel, LinearLayout.LayoutParams(-1, dp(300)).apply { bottomMargin = dp(12) })

        val voiceSettings = makeButton("🎚   PITCH & SPEED SETTINGS", cyan, true, 65)
        voiceSettings.setOnClickListener { showVoiceSettings() }
        root.addView(voiceSettings, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(15) })

        val geminiVault = makeButton("🔐   GEMINI VAULT", violet, true, 62)
        geminiVault.setOnClickListener { showGeminiVaultGate() }
        root.addView(geminiVault, LinearLayout.LayoutParams(-1, dp(62)).apply { bottomMargin = dp(12) })

        val accessibility = makeButton("♿   ACCESSIBILITY SETTINGS", cyan, false, 65)
        accessibility.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        root.addView(accessibility, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(12) })

        val notificationAccess = makeButton("🔔   NOTIFICATION READER ACCESS", cyan, false, 65)
        notificationAccess.setOnClickListener {
            try {
                startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
            } catch (_: Exception) {
                Toast.makeText(this, "Open Android Settings and search Notification access.", Toast.LENGTH_LONG).show()
            }
        }
        root.addView(notificationAccess, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(12) })

        val notificationPrefs = getSharedPreferences("wyra_notification_reader", MODE_PRIVATE)
        val autoReadEnabled = notificationPrefs.getBoolean("auto_read", true)
        val autoRead = makeButton(
            if (autoReadEnabled) "🔔   AUTO-READ NOTIFICATIONS: ON" else "🔕   AUTO-READ NOTIFICATIONS: OFF",
            cyan,
            autoReadEnabled,
            58
        )
        autoRead.setOnClickListener {
            notificationPrefs.edit().putBoolean("auto_read", !notificationPrefs.getBoolean("auto_read", true)).apply()
            showSettings()
        }
        root.addView(autoRead, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(10) })

        val notificationEnabled = Settings.Secure.getString(
            contentResolver, "enabled_notification_listeners"
        ).orEmpty().contains(packageName)
        val accessibilityEnabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty().contains(packageName)
        val powerManager = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val batteryExempt = powerManager.isIgnoringBatteryOptimizations(packageName)
        val permissionSummary = label(
            "Microphone permission: ${if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "ON" else "OFF"}\n" +
            "Screen sharing: ${if (agentActive) "ACTIVE" else "OFF"}\n" +
            "Notification access: ${if (notificationEnabled) "ON" else "OFF"}\n" +
            "Accessibility: ${if (accessibilityEnabled) "ON" else "OFF"}\n" +
            "Battery optimization exemption: ${if (batteryExempt) "ON" else "DEFAULT"}",
            12f, muted
        )
        permissionSummary.setPadding(dp(10), dp(10), dp(10), dp(10))
        permissionSummary.background = panel(Color.rgb(15, 20, 43), Color.rgb(72, 79, 125), 16)
        root.addView(permissionSummary, LinearLayout.LayoutParams(-1, dp(112)).apply { bottomMargin = dp(10) })

        val privacyInfo = label("PRIVACY DASHBOARD  •  Android controls permissions. Screen sharing stays visible and can be stopped from WYRA.", 11f, muted)
        privacyInfo.setPadding(dp(10), dp(8), dp(10), dp(8))
        root.addView(privacyInfo, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))

        val updateCheck = makeButton("↻   CHECK WYRA APP UPDATE", cyan, false, 58)
        updateCheck.setOnClickListener { checkForWyraUpdate() }
        root.addView(updateCheck, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(10) })

        val batterySettings = makeButton("🔋   BATTERY / BACKGROUND SETTINGS", cyan, false, 58)
        batterySettings.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        root.addView(batterySettings, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(10) })

        val start = makeButton("▶   WAKE MODE", green, true, 65)
        start.setOnClickListener { startWakeService() }
        root.addView(start, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(12) })

        val stop = makeButton("■   STOP WAKE MODE", red, false, 65)
        stop.setOnClickListener {
            stopAllMicrophoneListening()
            showSettings()
        }
        root.addView(stop, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(10) })

        root.addView(
            label(
                if (wakeActive) "●  WAKE MODE ACTIVE" else "●  WAKE MODE STOPPED",
                15f,
                if (wakeActive) green else muted,
                true
            ),
            LinearLayout.LayoutParams(-1, dp(40))
        )

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        footer.addView(label("W Y R A   A I", 21f, cyan, true))
        footer.addView(label("PERSONAL INTELLIGENCE SYSTEM", 11f, muted))

        root.addView(footer, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }



    private fun showGeminiVaultGate() {
        val passwordInput = EditText(this).apply {
            hint = if (GeminiVault.hasPassword(this@MainActivity)) "Enter vault password" else "Create a private password (6+ characters)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(passwordInput, LinearLayout.LayoutParams(-1, dp(55)))
        }
        val creating = !GeminiVault.hasPassword(this)
        android.app.AlertDialog.Builder(this)
            .setTitle(if (creating) "Create GEMINI VAULT lock" else "Unlock GEMINI VAULT")
            .setMessage("Keep this password private. WYRA cannot recover it if you forget it.")
            .setView(box)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton(if (creating) "CREATE LOCK" else "UNLOCK") { _, _ ->
                val chars = passwordInput.text.toString().toCharArray()
                val ok = if (creating) GeminiVault.createPassword(this, chars) else GeminiVault.verifyPassword(this, chars)
                chars.fill('\u0000')
                if (ok) {
                    geminiVaultUnlocked = true
                    showGeminiVault()
                } else {
                    Toast.makeText(this, if (creating) "Use at least 6 characters." else "Incorrect password.", Toast.LENGTH_LONG).show()
                }
            }.show()
    }

    private fun showGeminiVault() {
        if (!geminiVaultUnlocked) { showGeminiVaultGate(); return }
        root = createRoot()
        val back = makeButton("‹   BACK", cyan, false, 48)
        back.setOnClickListener { geminiVaultUnlocked = false; showSettings() }
        root.addView(back)
        root.addView(label("G E M I N I   V A U L T", 21f, violet, true), LinearLayout.LayoutParams(-1, dp(44)))
        root.addView(label("API key stays encrypted on this device.", 12f, muted))
        val keyInput = EditText(this).apply {
            hint = if (GeminiVault.hasKey(this@MainActivity)) "Saved key exists — enter new key to replace" else "Paste Gemini API key here"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(white); setHintTextColor(muted)
            background = panel(Color.rgb(15,20,43), violet, 14)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        root.addView(keyInput, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8); bottomMargin = dp(6) })
        val save = makeButton("SAVE ENCRYPTED KEY", green, true, 46)
        save.setOnClickListener {
            val value = keyInput.text.toString().trim()
            if (value.isBlank()) Toast.makeText(this, "Enter your Gemini API key.", Toast.LENGTH_LONG).show()
            else try {
                GeminiVault.saveKey(this, value)
                keyInput.setText("")
                Toast.makeText(this, "Key encrypted and saved on this device.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) { Toast.makeText(this, "Could not save key: ${e.message}", Toast.LENGTH_LONG).show() }
        }
        root.addView(save)
        val test = makeButton("TEST GEMINI CONNECTION", cyan, false, 46)
        val geminiTestStatus = label("", 13f, muted)
        root.addView(test)
        root.addView(geminiTestStatus, LinearLayout.LayoutParams(-1, dp(30)))
        test.setOnClickListener {
            test.isEnabled = false
            test.text = "TESTING GEMINI..."
            geminiTestStatus.text = "Connecting to Gemini. Please wait..."
            Thread {
                try {
                    val answer = GeminiVault.testGemini(this)
                    runOnUiThread {
                        geminiTestStatus.text = answer
                        android.app.AlertDialog.Builder(this).setTitle("GEMINI TEST RESULT").setMessage(answer).setPositiveButton("OK", null).show()
                    }
                } catch (e: Exception) {
                    val error = "Gemini test failed: ${e.message ?: e.javaClass.simpleName}"
                    runOnUiThread {
                        geminiTestStatus.text = error
                        android.app.AlertDialog.Builder(this).setTitle("GEMINI TEST FAILED").setMessage(error).setPositiveButton("OK", null).show()
                    }
                } finally {
                    runOnUiThread { test.isEnabled = true; test.text = "TEST GEMINI CONNECTION" }
                }
            }.start()
        }
        val delete = makeButton("DELETE SAVED API KEY", red, false, 44)
        delete.setOnClickListener {
            GeminiVault.deleteKey(this)
            Toast.makeText(this, "Saved API key deleted.", Toast.LENGTH_LONG).show()
        }
        root.addView(delete)

        root.addView(label("OPENROUTER BACKUP AI", 17f, cyan, true), LinearLayout.LayoutParams(-1, dp(38)))
        root.addView(label("Gemini is tried first. If Gemini fails, WYRA automatically tries the free OpenRouter model.", 12f, muted))
        val openRouterInput = EditText(this).apply {
            hint = if (GeminiVault.hasOpenRouterKey(this@MainActivity)) "OpenRouter key saved — enter a new key to replace" else "Paste OpenRouter API key here"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(white); setHintTextColor(muted)
            background = panel(Color.rgb(15,20,43), cyan, 14)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        root.addView(openRouterInput, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(6); bottomMargin = dp(5) })
        val saveOpenRouter = makeButton("SAVE ENCRYPTED OPENROUTER KEY", green, true, 46)
        saveOpenRouter.setOnClickListener {
            val value = openRouterInput.text.toString().trim()
            if (value.isBlank()) Toast.makeText(this, "Paste your OpenRouter API key first.", Toast.LENGTH_LONG).show()
            else try {
                GeminiVault.saveOpenRouterKey(this, value)
                openRouterInput.setText("")
                Toast.makeText(this, "OpenRouter key encrypted and saved on this device.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) { Toast.makeText(this, "Could not save OpenRouter key: ${e.message}", Toast.LENGTH_LONG).show() }
        }
        root.addView(saveOpenRouter)
        val testOpenRouter = makeButton("🧪 TEST OPENROUTER CONNECTION", cyan, true, 52)
        val openRouterTestStatus = label("", 13f, muted)
        root.addView(testOpenRouter)
        root.addView(openRouterTestStatus, LinearLayout.LayoutParams(-1, dp(30)))
        testOpenRouter.setOnClickListener {
            testOpenRouter.isEnabled = false
            testOpenRouter.text = "TESTING OPENROUTER..."
            openRouterTestStatus.text = "Connecting to OpenRouter. Please wait..."
            Thread {
                try {
                    val answer = GeminiVault.testOpenRouter(this)
                    runOnUiThread {
                        openRouterTestStatus.text = answer
                        android.app.AlertDialog.Builder(this).setTitle("OPENROUTER TEST RESULT").setMessage(answer).setPositiveButton("OK", null).show()
                    }
                } catch (e: Exception) {
                    val error = "OpenRouter test failed: ${e.message ?: e.javaClass.simpleName}"
                    runOnUiThread {
                        openRouterTestStatus.text = error
                        android.app.AlertDialog.Builder(this).setTitle("OPENROUTER TEST FAILED").setMessage(error).setPositiveButton("OK", null).show()
                    }
                } finally {
                    runOnUiThread { testOpenRouter.isEnabled = true; testOpenRouter.text = "TEST OPENROUTER KEY" }
                }
            }.start()
        }
        val deleteOpenRouter = makeButton("DELETE OPENROUTER KEY", red, false, 44)
        deleteOpenRouter.setOnClickListener {
            GeminiVault.deleteOpenRouterKey(this)
            Toast.makeText(this, "OpenRouter key deleted.", Toast.LENGTH_LONG).show()
        }
        root.addView(deleteOpenRouter)
        root.addView(label("PORTABLE ENCRYPTED BACKUP", 17f, violet, true), LinearLayout.LayoutParams(-1, dp(36)))
        root.addView(label("Save an encrypted file before uninstalling. Restore it after reinstalling.", 12f, muted))
        val exportBackup = makeButton("CREATE ENCRYPTED BACKUP", green, true, 44)
        exportBackup.setOnClickListener { promptBackupPasswordForExport() }
        root.addView(exportBackup)
        val importBackup = makeButton("RESTORE FROM BACKUP FILE", cyan, false, 44)
        importBackup.setOnClickListener { chooseWyraBackupToRestore() }
        root.addView(importBackup)

        root.addView(label("Do not share either API key or your vault password.", 11f, muted), LinearLayout.LayoutParams(-1, dp(34)))
        setContentView(root)
    }


    private fun promptBackupPasswordForExport() {
        val field = EditText(this).apply {
            hint = "Create backup password (8+ characters)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Create encrypted WYRA backup")
            .setMessage("This password encrypts both saved API keys. Remember it: it cannot be recovered.")
            .setView(field)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("CREATE BACKUP") { _, _ ->
                val password = field.text.toString().toCharArray()
                try {
                    pendingBackupBytes = GeminiVault.exportBackup(this, password)
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "application/json"
                        putExtra(Intent.EXTRA_TITLE, "WYRA-keys-backup.json")
                    }
                    startActivityForResult(intent, REQUEST_BACKUP_EXPORT)
                } catch (e: Exception) {
                    Toast.makeText(this, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    password.fill('\u0000')
                }
            }.show()
    }

    private fun promptBackupRestorePassword(uri: android.net.Uri) {
        val field = EditText(this).apply {
            hint = "Enter the backup password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Restore WYRA API keys")
            .setMessage("Enter the same password used when creating this backup.")
            .setView(field)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("RESTORE") { _, _ ->
                val password = field.text.toString().toCharArray()
                Thread {
                    try {
                        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw IllegalStateException("Could not read the selected backup file.")
                        GeminiVault.importBackup(this, password, bytes)
                        runOnUiThread {
                            Toast.makeText(this, "API keys restored and encrypted on this device.", Toast.LENGTH_LONG).show()
                            showGeminiVault()
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, "Restore failed: wrong password or invalid backup. ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    } finally {
                        password.fill('\u0000')
                    }
                }.start()
            }.show()
    }

    private fun chooseWyraBackupToRestore() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
        }
        startActivityForResult(intent, REQUEST_BACKUP_IMPORT)
    }

    private fun checkForWyraUpdate() {
        addMessage("WYRA", "Checking for a new WYRA version...")
        Thread {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("https://api.github.com/repos/sameersk2808-max/WYRA-jarvis/releases/latest")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 12000
                    readTimeout = 12000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "WYRA-Android")
                }
                if (connection.responseCode !in 200..299) throw IllegalStateException("No published release was found.")
                val response = BufferedReader(InputStreamReader(connection.inputStream)).use { it.readText() }
                val release = JSONObject(response)
                val tag = release.optString("tag_name", "").removePrefix("v")
                val url = release.optString("html_url", "")
                val current = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty().removePrefix("v")
                runOnUiThread {
                    if (tag.isNotBlank() && tag != current && url.startsWith("https://github.com/")) {
                        addMessage("WYRA", "A published version ($tag) is available. Current version: $current. Review the release page before installing.")
                        val open = makeButton("OPEN WYRA RELEASE PAGE", green, true, 52)
                        open.setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                        if (::root.isInitialized) root.addView(open)
                    } else {
                        addMessage("WYRA", "No newer published release found. Current version: $current.")
                    }
                }
            } catch (_: Exception) {
                runOnUiThread { addMessage("WYRA", "Could not check updates. Check your internet connection or try again later.") }
            } finally {
                connection?.disconnect()
            }
        }.start()
    }

    private fun showVoiceSettings() {
        root = createRoot()

        val back = makeButton("‹   BACK", cyan, false, 48)
        back.setOnClickListener { showSettings() }
        root.addView(back, LinearLayout.LayoutParams(dp(125), dp(48)).apply { bottomMargin = dp(18) })

        root.addView(label("VOICE CONFIGURATION", 23f, cyan, true), LinearLayout.LayoutParams(-1, dp(55)))
        root.addView(label("CUSTOMIZE YOUR WYRA VOICE", 12f, muted), LinearLayout.LayoutParams(-1, dp(35)))

        val settingsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(22))
            background = panel(Color.rgb(18, 22, 49), cyan, 22)
        }

        val pitchTitle = label("VOICE PITCH", 16f, cyan, true).apply { gravity = Gravity.START }
        val pitchValue = label(String.format(Locale.US, "%.2fx", voicePitch), 20f, white, true)

        settingsPanel.addView(pitchTitle)
        settingsPanel.addView(pitchValue, LinearLayout.LayoutParams(-1, dp(38)))

        val pitchSeek = SeekBar(this).apply {
            max = 150
            progress = ((voicePitch - 0.5f) * 100f).toInt().coerceIn(0, 150)
            progressTintList = android.content.res.ColorStateList.valueOf(cyan)
            thumbTintList = android.content.res.ColorStateList.valueOf(cyan)
        }

        pitchSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                voicePitch = 0.5f + progress / 100f
                pitchValue.text = String.format(Locale.US, "%.2fx", voicePitch)
                saveVoiceSettings()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        settingsPanel.addView(pitchSeek, LinearLayout.LayoutParams(-1, dp(55)))
        settingsPanel.addView(label("LOW  0.5x                         HIGH  2.0x", 11f, muted))

        val speedTitle = label("VOICE SPEED", 16f, cyan, true).apply { gravity = Gravity.START }
        val speedValue = label(String.format(Locale.US, "%.2fx", voiceSpeed), 20f, white, true)

        val speedSeek = SeekBar(this).apply {
            max = 150
            progress = ((voiceSpeed - 0.5f) * 100f).toInt().coerceIn(0, 150)
            progressTintList = android.content.res.ColorStateList.valueOf(cyan)
            thumbTintList = android.content.res.ColorStateList.valueOf(cyan)
        }

        settingsPanel.addView(speedTitle, LinearLayout.LayoutParams(-1, dp(35)).apply { topMargin = dp(25) })
        settingsPanel.addView(speedValue, LinearLayout.LayoutParams(-1, dp(38)))

        speedSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                voiceSpeed = 0.5f + progress / 100f
                speedValue.text = String.format(Locale.US, "%.2fx", voiceSpeed)
                saveVoiceSettings()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        settingsPanel.addView(speedSeek, LinearLayout.LayoutParams(-1, dp(55)))
        settingsPanel.addView(label("SLOW  0.5x                         FAST  2.0x", 11f, muted))

        root.addView(settingsPanel, LinearLayout.LayoutParams(-1, dp(330)).apply {
            topMargin = dp(20)
            bottomMargin = dp(20)
        })

        val testButton = makeButton("🔊   TEST WYRA VOICE", green, true, 65)
        testButton.setOnClickListener { testJarvisVoice() }
        root.addView(testButton)

        val resetButton = makeButton("↺   RESET TO DEFAULT", red, false, 55)
        resetButton.setOnClickListener {
            voicePitch = 1.0f
            voiceSpeed = 1.0f
            saveVoiceSettings()
            showVoiceSettings()
        }
        root.addView(resetButton)

        root.addView(label("SETTINGS SAVE AUTOMATICALLY", 11f, muted), LinearLayout.LayoutParams(-1, dp(35)))

        setContentView(root)
    }

    private fun testJarvisVoice() {
        val message = if (currentLang == "te") {
            "నమస్కారం. నేను వైరా. మీ వ్యక్తిగత ఏ ఐ అసిస్టెంట్. నేను మీకు సహాయం చేయడానికి సిద్ధంగా ఉన్నాను."
        } else {
            "Hello. I am WYRA. Your personal AI assistant. All systems are ready."
        }
        speak(message)
    }

    private fun updateLanguage() {
        if (::tts.isInitialized) {
            tts.language = when (currentLang) { "te", "te-en" -> Locale("te", "IN"); "hi" -> Locale("hi", "IN"); else -> Locale.US }
            applyVoiceSettings()
        }
    }

    private fun updateStatusIfVisible() {
        if (::status.isInitialized) {
            status.text = if (wakeActive) "🟢  WAKE MODE ACTIVE" else "🟢  WAKE MODE STOPPED"
        }
    }

    private fun syncCoreMode() {
        val mode = when {
            speaking -> CoreMode.SPEAKING
            listening -> CoreMode.LISTENING
            else -> CoreMode.IDLE
        }
        if (::core.isInitialized) core.setMode(mode)
        if (::listeningView.isInitialized) {
            val active = listening || speaking
            listeningView.visibility = if (active) View.VISIBLE else View.GONE
            if (active) listeningView.setMode(mode) else listeningView.stopWave()
        }
    }

    private fun setListening(active: Boolean) {
        listening = active
        if (active) speaking = false
        syncCoreMode()

        if (::status.isInitialized) {
            status.text = when {
                speaking -> "🟣  WYRA SPEAKING..."
                listening -> "●  LISTENING..."
                wakeActive -> "🟢  WAKE MODE ACTIVE"
                else -> "🟢  WAKE MODE STOPPED"
            }
            status.setTextColor(
                when {
                    speaking -> violet
                    listening -> green
                    else -> cyan
                }
            )
        }
    }

    private fun setSpeaking(active: Boolean) {
        speaking = active
        if (active) listening = false
        syncCoreMode()

        if (::status.isInitialized) {
            status.text = when {
                speaking -> "🟣  WYRA SPEAKING..."
                listening -> "●  LISTENING..."
                wakeActive -> "🟢  WAKE MODE ACTIVE"
                else -> "🟢  WAKE MODE STOPPED"
            }
            status.setTextColor(
                when {
                    speaking -> violet
                    listening -> green
                    else -> cyan
                }
            )
        }
    }

    inner class TapRippleView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(3).toFloat()
            color = cyan
        }
        private var rippleX = -100f
        private var rippleY = -100f
        private var progress = 1f

        private val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
        }

        fun trigger(x: Float, y: Float) {
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            rippleX = x - loc[0]
            rippleY = y - loc[1]
            anim.cancel()
            anim.start()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (progress >= 1f || rippleX < 0f) return
            val radius = dp(10) + progress * dp(36)
            paint.alpha = ((1f - progress) * 230).toInt().coerceIn(0, 255)
            canvas.drawCircle(rippleX, rippleY, radius, paint)
        }
    }

    inner class CoreView : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = white
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.14f
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.22f
        }
        private val sphereBitmap: Bitmap? = try {
            val resId = resources.getIdentifier("wyra_core_sphere", "drawable", packageName)
            if (resId != 0) BitmapFactory.decodeResource(resources, resId) else null
        } catch (_: Exception) {
            null
        }
        private var phase = 0f
        private var mode = CoreMode.IDLE
        private var lastFrameTime = 0L

        private val animator =
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 5200
                repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastFrameTime >= 100L) {
                        lastFrameTime = now
                        invalidate()
                    }
                }
            }

        init { animator.start() }

        internal fun setMode(newMode: CoreMode) {
            if (mode == newMode) return
            mode = newMode
            animator.duration = when (mode) {
                CoreMode.IDLE -> 5200L
                CoreMode.LISTENING -> 1800L
                CoreMode.SPEAKING -> 1300L
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            val cx = width / 2f
            val cy = height / 2f
            val radius = dp(70).toFloat()
            val accent = when (mode) {
                CoreMode.IDLE -> cyan
                CoreMode.LISTENING -> green
                CoreMode.SPEAKING -> violet
            }

            val pulse = 0.94f + (sin(phase * Math.PI * 2.0).toFloat() * 0.06f)

            val bmp = sphereBitmap
            if (bmp != null) {
                val size = (radius * 2.45f * pulse).toInt()
                val dst = RectF(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
                canvas.drawBitmap(bmp, null, dst, paint)
            } else {
                val glowRadius = radius * 1.28f * pulse
                paint.style = Paint.Style.FILL
                paint.shader = RadialGradient(
                    cx, cy, glowRadius,
                    intArrayOf(
                        Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent)),
                        Color.argb(45, Color.red(blue), Color.green(blue), Color.blue(blue)),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.65f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, glowRadius, paint)
                paint.shader = null
            }

            ringPaint.color = accent
            ringPaint.alpha = 180
            canvas.drawCircle(cx, cy, radius * 1.12f * pulse, ringPaint)
            ringPaint.alpha = 75
            ringPaint.strokeWidth = dp(1).toFloat()
            canvas.drawCircle(cx, cy, radius * 1.28f, ringPaint)

            titlePaint.textSize = dp(18).toFloat()
            titlePaint.setShadowLayer(dp(8).toFloat(), 0f, 0f, Color.rgb(92, 190, 255))
            canvas.drawText("WYRA AI", cx, cy + dp(2).toFloat(), titlePaint)

            subPaint.color = accent
            subPaint.textSize = dp(9).toFloat()
            canvas.drawText("AI CORE", cx, cy + dp(17).toFloat(), subPaint)
        }

        fun pauseAnimation() {
            animator.cancel()
        }

        fun resumeAnimation() {
            if (isAttachedToWindow && !animator.isStarted) animator.start()
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }
    }

    inner class WaveView : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var phase = 0f
        private var running = false
        private var mode = CoreMode.LISTENING

        private val animator =
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 650
                repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidate()
                }
            }

        internal fun setMode(newMode: CoreMode) {
            mode = newMode
            running = true
            animator.duration = if (mode == CoreMode.SPEAKING) 420L else 700L
            if (!animator.isStarted) animator.start()
            invalidate()
        }

        fun stopWave() {
            running = false
            animator.cancel()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            val barColor = if (mode == CoreMode.SPEAKING) violet else green
            paint.color = barColor
            paint.strokeWidth = dp(2).toFloat()
            paint.strokeCap = Paint.Cap.ROUND

            val centerY = height / 2f
            val centerX = width / 2f

            paint.style = Paint.Style.STROKE
            canvas.drawRoundRect(1f, 1f, width - 1f, height - 1f, dp(24).toFloat(), dp(24).toFloat(), paint)

            paint.style = Paint.Style.FILL
            for (i in 0 until 38) {
                val x = centerX - dp(100) + i * dp(5)
                val h = if (running) {
                    val freq = if (mode == CoreMode.SPEAKING) 1.15 else 0.7
                    dp(5).toFloat() + abs(sin(i * freq + phase * 6.28)).toFloat() * dp(16)
                } else {
                    dp(4).toFloat()
                }
                canvas.drawRoundRect(x, centerY - h, x + dp(2), centerY + h, dp(2).toFloat(), dp(2).toFloat(), paint)
            }

            paint.textSize = dp(13).toFloat()
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textAlign = Paint.Align.CENTER
            val labelText = when {
                !running -> "READY"
                mode == CoreMode.SPEAKING -> "SPEAKING..."
                else -> "LISTENING..."
            }
            canvas.drawText(labelText, centerX, centerY + dp(4), paint)
        }
    }

    private fun addMessage(sender: String, message: String) {
        if (!::chat.isInitialized) return
        runOnUiThread {
            val isUser = sender == "YOU"
            val bubble = TextView(this).apply {
                text = "$sender\n$message"
                textSize = 15f
                setTextColor(if (isUser) white else cyan)
                setPadding(dp(13), dp(10), dp(13), dp(10))
                background = panel(
                    if (isUser) Color.rgb(35, 43, 91) else Color.rgb(18, 24, 55),
                    if (isUser) blue else cyan,
                    20
                )
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (isUser) Gravity.END else Gravity.START
                bottomMargin = dp(12)
                if (isUser) marginStart = dp(55) else marginEnd = dp(55)
            }
            chat.addView(bubble, params)
            if (::scroll.isInitialized) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun tryOpenAppFromMain(rawMessage: String): Boolean {
        val lower = rawMessage.trim().lowercase(Locale.ROOT)
        val query = when {
            lower.startsWith("open ") -> lower.removePrefix("open ").trim()
            lower.startsWith("launch ") -> lower.removePrefix("launch ").trim()
            lower.startsWith("start ") -> lower.removePrefix("start ").trim()
            lower.endsWith(" open cheyyi") -> lower.removeSuffix(" open cheyyi").trim()
            lower.endsWith(" teruvu") -> lower.removeSuffix(" teruvu").trim()
            else -> return false
        }.replace(Regex("^(the|my)\\s+"), "")
            .replace(Regex("\\s+(app|application)$"), "")
            .trim()
        if (query.isEmpty()) return false

        // Handle common apps directly; app launching must never depend on the AI server.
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
        val directPackage = directPackages[query]
        if (directPackage != null) {
            val directIntent = packageManager.getLaunchIntentForPackage(directPackage)
            if (directIntent != null) {
                return try {
                    directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    startActivity(directIntent)
                    addMessage("WYRA", "Opening $query...")
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        val matched = apps.firstOrNull { info ->
            val name = info.loadLabel(pm).toString().lowercase(Locale.ROOT)
            val pkg = info.activityInfo.packageName.lowercase(Locale.ROOT)
            name == query || name.contains(query) || pkg.contains(query)
        } ?: return false

        val launchIntent = pm.getLaunchIntentForPackage(matched.activityInfo.packageName) ?: return false
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(launchIntent)
            addMessage("WYRA", "Opening ${matched.loadLabel(pm)}...")
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun isScreenVisionRequest(message: String): Boolean {
        val lower = message.lowercase(Locale.ROOT)
        return lower.contains("look at my screen") ||
            lower.contains("see my screen") ||
            lower.contains("what is on my screen") ||
            lower.contains("what's on my screen") ||
            lower.contains("read my screen") ||
            lower.contains("screen choodu") ||
            lower.contains("screen lo em undi") ||
            lower.contains("naa screen choodu") ||
            lower.contains("నా స్క్రీన్ చూడు") ||
            lower.contains("స్క్రీన్ లో ఏముంది")
    }

    private fun ensureCallPermissionsThenExecute(contactName: String) {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingCallName = contactName
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_CALL_PERMS)
            return
        }
        val res = WyraActionExecutor.execute(WyraAgentAction(type = "CALL_CONTACT", value = contactName), this)
        addMessage("WYRA", res)
        speak(res)
    }

    private fun tryHandleExtendedCommands(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)

        if (lower == "hello wyra" || lower.endsWith("hello wyra") ||
            lower == "hey jarvis" || lower.endsWith("hey jarvis")) {
            val greeting = "Hi $accountName, em help cheyya mantav?"
            addMessage("WYRA", greeting)
            speak(greeting)
            return true
        }

        if (lower.contains("clear recent apps") || lower.contains("clear all recent apps") ||
            lower.contains("recent apps clear") || lower.contains("close all recent apps") ||
            lower.contains("recent apps anni close")) {
            val completed = WyraAccessibilityService.instance?.clearRecentApps() == true
            val reply = if (completed) {
                "Opening Android Recent Apps and asking the system to clear visible app cards. Android does not force-stop apps."
            } else {
                "I could not open Recent Apps. Please enable WYRA Accessibility and try again."
            }
            addMessage("WYRA", reply)
            speak(reply)
            return true
        }

        if (lower.contains("screenshot") || lower.contains("స్క్రీన్ షాట్")) {
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "TAKE_SCREENSHOT"), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        if (lower.contains("play store") || lower.contains("playstore")) {
            val appQuery = lower
                .replace("play store lo", "")
                .replace("playstore lo", "")
                .replace("play store", "")
                .replace("playstore", "")
                .replace("search", "")
                .replace("cheyyi", "")
                .trim()
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "PLAY_STORE_SEARCH", value = appQuery), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        val splitMatch = Regex("(?:split|open)\\s+([a-z0-9 ]+?)\\s+(?:and|inka|chorme|chrome)\\s+([a-z0-9 ]*)").find(lower)
        if (splitMatch != null && (lower.contains("split") || lower.contains("chrome") || lower.contains("chorme"))) {
            val appA = splitMatch.groupValues[1].trim().ifEmpty { "youtube" }
            val appB = splitMatch.groupValues[2].trim().ifEmpty { "chrome" }
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "OPEN_SPLIT_APPS", value = "$appA|$appB"), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        if (lower.contains("spotify") && lower.contains("play")) {
            val song = lower.substringAfter("play").replace("song", "").trim()
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "SPOTIFY_PLAY", value = song), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        if ((lower.contains("flash") || lower.contains("torch")) && lower.contains("camera")) {
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "CAMERA_TORCH_PHOTO"), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        if ((lower.contains("story") || lower.contains("status")) && (lower.contains("insta") || lower.contains("whatsapp"))) {
            val platform = if (lower.contains("insta")) "instagram" else "whatsapp"
            val target = if (lower.contains("story")) "story" else "status"
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "POST_STORY_STATUS", value = "$platform|$target"), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        if (lower.contains("reminder") || lower.contains("alarm")) {
            val timeMatch = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(lower)
            var hour = timeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 19
            val minute = timeMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0
            val ampm = timeMatch?.groupValues?.get(3) ?: ""
            if (ampm == "pm" && hour < 12) hour += 12
            if (ampm == "am" && hour == 12) hour = 0
            val labelText = lower.substringAfter("to ", missingDelimiterValue = "Reminder").trim()
            val res = WyraActionExecutor.execute(
                WyraAgentAction(type = "SET_REMINDER_ALARM", value = "$hour|$minute|$labelText"),
                this
            )
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        val followMatch = Regex("(?:instagram|insta).*?(?:id|search)?\\s*@?([a-z0-9._]+)").find(lower)
        if (lower.contains("insta") && followMatch != null) {
            val id = followMatch.groupValues[1].trim()
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "FOLLOW_USER", value = id), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        if (lower.contains("result") || lower.contains("link")) {
            val idx = if (lower.contains("second") || lower.contains("rendu")) 2 else 1
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "CLICK_RESULT", value = idx.toString()), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        if ((lower.contains("hyd") || lower.contains("hyderabad")) &&
            (lower.contains("dooram") || lower.contains("distance") || lower.contains("km"))
        ) {
            val res = WyraActionExecutor.execute(WyraAgentAction(type = "DOUBT_DISTANCE", value = "Suryapet|Hyderabad"), this)
            addMessage("WYRA", res)
            speak(res)
            return true
        }

        return false
    }

    private fun tryHandleTeluguCommand(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)

        val callMatch = Regex("(?:call to|call|ki call cheyyi|కు కాల్ చెయ్|కాల్ చెయ్)\\s+(.+)").find(lower)
        if (callMatch != null) {
            val contactName = callMatch.groupValues[1].trim()
            if (contactName.isNotEmpty()) {
                ensureCallPermissionsThenExecute(contactName)
                return true
            }
        }

        val reply: String? = when {
            lower.contains("back") || lower.contains("venakki") || lower.contains("వెనక్కి") ->
                WyraActionExecutor.execute(WyraAgentAction(type = "GO_BACK"), this)
            lower.contains("kindhaki") || lower.contains("scroll down") || lower.contains("కిందకి") ->
                WyraActionExecutor.execute(WyraAgentAction(type = "SCROLL", direction = "down"), this)
            lower.contains("paiki") || lower.contains("scroll up") || lower.contains("పైకి") ->
                WyraActionExecutor.execute(WyraAgentAction(type = "SCROLL", direction = "up"), this)
            lower.contains("torch on") || lower.contains("flashlight on") || lower.contains("light veyyi") || lower.contains("లైట్ ఆన్") ->
                WyraActionExecutor.execute(WyraAgentAction(type = "TORCH_ON"), this)
            lower.contains("torch off") || lower.contains("flashlight off") || lower.contains("light aapu") || lower.contains("లైట్ ఆఫ్") ->
                WyraActionExecutor.execute(WyraAgentAction(type = "TORCH_OFF"), this)
            lower.contains("time") || lower.contains("samayam") || lower.contains("టైమ్") || lower.contains("సమయం") ->
                WyraActionExecutor.execute(WyraAgentAction(type = "LOCAL_TIME"), this)
            lower.contains("battery") || lower.contains("charge") || lower.contains("బ్యాటరీ") ->
                WyraActionExecutor.execute(WyraAgentAction(type = "LOCAL_BATTERY"), this)
            lower.contains("nokku") || lower.contains("click") || lower.contains("tap") || lower.contains("నొక్కు") -> {
                val label = lower
                    .replace("screen lo unna", "")
                    .replace("స్క్రీన్ లో ఉన్న", "")
                    .replace("button", "")
                    .replace("nokku", "")
                    .replace("నొక్కు", "")
                    .replace("click cheyyi", "")
                    .replace("click", "")
                    .replace("tap", "")
                    .trim()
                if (label.isNotEmpty()) WyraActionExecutor.execute(WyraAgentAction(type = "SMART_CLICK", value = label), this) else null
            }
            else -> null
        }

        if (reply != null) {
            addMessage("WYRA", reply)
            speak(reply)
            return true
        }
        return false
    }

    private var chromeTaskRunning = false

    // Narrow first version: only the explicit Chrome -> search -> first result command.
    private fun tryChromeSearchSequence(message: String): Boolean {
        val match = Regex(
            """^open (?:google )?chrome\s*(?:,|and|then)\s*search (?:for )?(.+?)\s*(?:,|and|then)\s*open (?:the )?first result[.!]?$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(message.trim()) ?: return false
        if (chromeTaskRunning) {
            addMessage("WYRA", "A Chrome task is already running. Say stop before starting another.")
            return true
        }
        val query = match.groupValues[1].trim()
        if (query.isBlank()) return false
        val service = WyraAccessibilityService.instance
        if (service == null) {
            addMessage("WYRA", "Enable WYRA Accessibility first. Search was not started.")
            return true
        }
        val intent = packageManager.getLaunchIntentForPackage("com.android.chrome")
        if (intent == null) {
            addMessage("WYRA", "Chrome is not available.")
            return true
        }
        chromeTaskRunning = true
        try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) {
            chromeTaskRunning = false
            addMessage("WYRA", "Could not launch Chrome.")
            return true
        }
        val handler = android.os.Handler(mainLooper)
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000L
        var submitted = false
        fun finish(message: String) {
            chromeTaskRunning = false
            addMessage("WYRA", message)
            speak(message)
        }
        fun poll() {
            if (!chromeTaskRunning) return
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                finish(if (submitted) "Search submitted, but I could not verify and open the first web result." else "Chrome opened, but I could not enter the search. No further action taken.")
                return
            }
            if (service.getActivePackageName() == "com.android.chrome") {
                if (!submitted) {
                    submitted = service.searchInActiveApp(query)
                } else if (service.clickFirstChromeWebResult(query)) {
                    finish("Opened the first detected web result for $query.")
                    return
                }
            }
            handler.postDelayed({ poll() }, 700L)
        }
        handler.postDelayed({ poll() }, 700L)
        return true
    }

    private var genericSearchTaskId = 0

    // Bounded common executor: open a supported app, wait for it, then search.
    // The existing search API confirms initiation only, not result-page completion.
    private fun tryGenericAppSearch(message: String): Boolean {
        val match = Regex(
            """^(?:open|launch|start)\s+(chrome|google chrome|youtube|you tube|whatsapp|play store|google maps)\s*(?:,\s*)?(?:and|then|inka)\s*(?:search(?:\s+for)?|search cheyyi)\s+(.+?)(?:\s*(?:,|and|then)\s*(?:open|play)\s+(?:the\s+)?(first|second|\d+)(?:st|nd|rd|th)?\s+(?:video|result))?[.!]?$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(message.trim()) ?: return false
        val app = match.groupValues[1].lowercase(Locale.ROOT)
        val query = match.groupValues[2].trim()
        val resultIndex = when (val ordinal = match.groupValues[3].lowercase(Locale.ROOT)) {
            "" -> null
            "first" -> 1
            "second" -> 2
            else -> ordinal.toIntOrNull()
        }
        if (query.isBlank()) return false
        if (resultIndex != null && (app !in listOf("youtube", "you tube") || resultIndex !in 1..10)) {
            addMessage("WYRA", "Result selection is currently supported only for YouTube videos 1 to 10.")
            return true
        }
        val packageName = when (app) {
            "chrome", "google chrome" -> "com.android.chrome"
            "youtube", "you tube" -> "com.google.android.youtube"
            "whatsapp" -> "com.whatsapp"
            "play store" -> "com.android.vending"
            "google maps" -> "com.google.android.apps.maps"
            else -> return false
        }
        val service = WyraAccessibilityService.instance
        if (service == null) {
            addMessage("WYRA", "Enable WYRA Accessibility first.")
            return true
        }
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        if (intent == null) {
            addMessage("WYRA", "$app is not available.")
            return true
        }
        chromeTaskRunning = false
        val taskId = ++genericSearchTaskId
        var searchStarted = false
        var resultClicked = false
        val handler = android.os.Handler(mainLooper)
        val deadline = android.os.SystemClock.elapsedRealtime() + 12000L
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            addMessage("WYRA", "Could not open $app.")
            return true
        }
        fun poll() {
            if (taskId != genericSearchTaskId) return
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                addMessage("WYRA", if (searchStarted) "Search started, but I could not verify and open video $resultIndex." else "Could not start the search in $app.")
                return
            }
            if (service.getActivePackageName() == packageName) {
                if (!searchStarted && service.searchInActiveApp(query)) {
                    searchStarted = true
                    if (resultIndex == null) {
                        addMessage("WYRA", "Search action started in $app for $query. Results are not yet verified.")
                        return
                    }
                } else if (searchStarted && resultIndex != null) {
                    if (resultClicked && service.hasSelectedYouTubeTitle()) {
                        addMessage("WYRA", "Verified the selected YouTube title on screen for result $resultIndex.")
                        return
                    }
                    if (!resultClicked) resultClicked = service.openVerifiedYouTubeResult(resultIndex, query)
                }
            }
            handler.postDelayed({ poll() }, 500L)
        }
        handler.postDelayed({ poll() }, 500L)
        return true
    }

    private fun tryVisibleVoiceTap(message: String): Boolean {
        val match = Regex(
            """^(?:tap|click|press|nokku)\s+(.+?)(?:\s+(?:button|option))?[.!]?$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(message.trim()) ?: return false
        val label = match.groupValues[1].trim()
        val service = WyraAccessibilityService.instance
        val result = service?.tapUniqueVisibleLabel(label) ?: "unavailable"
        val reply = when (result) {
            "clicked" -> "Tapped $label. The resulting screen has not been verified."
            "ambiguous" -> "More than one matching control is visible. Please specify the exact option."
            "not_found" -> "I cannot find a visible control named $label."
            "blocked" -> "This control requires manual action for safety."
            "unavailable" -> "Enable WYRA Accessibility and open the target app first."
            else -> "I could not tap $label."
        }
        addMessage("WYRA", reply)
        return true
    }

    private fun tryVoicePlan(message: String): Boolean {
        // Normalize command vocabulary without rewriting the query itself.
        val normalized = message.trim().lowercase(Locale.ROOT)
            .replace("యూట్యూబ్", "youtube")
            .replace("గూగుల్ క్రోమ్", "chrome")
            .replace("సెర్చ్ చేయి", "search").replace("శోధించు", "search")
            .replace("తెరువు", "open").replace("ప్లే చేయి", "play")
            .replace("నొక్కు", "tap").replace("వెనక్కి", "back")
            .replace("మొదటి", "first").replace("రెండవ", "second").replace("మూడవ", "third")
            .replace("కిందకి స్క్రోల్ చేయి", "scroll down")
            .replace("పైకి స్క్రోల్ చేయి", "scroll up")
        val chunks = normalized.split(Regex("""\s*(?:,|;|\bthen\b|\band then\b|\binka\b|\btarvata\b|\btaruvata\b|తర్వాత|మరియు)\s*"""))
        val appWords = "youtube|you tube|chrome|google chrome|whatsapp|instagram|spotify|maps|google maps|play store|settings"
        fun canonical(part: String): String {
            val p = part.trim().trimEnd('.', '!', '?')
            val appSuffix = Regex("""^($appWords)\s+(?:open|open cheyyi|open chey|teruvu|open karo)$""").matchEntire(p)
            if (appSuffix != null) return "open " + appSuffix.groupValues[1]
            val suffix = Regex("""^(.+?)\s+(?:ani\s+)?(?:search|search cheyyi|search chey|vetuku|vethuku)$""").matchEntire(p)
            if (suffix != null) return "search " + suffix.groupValues[1]
            return p.replace(Regex("""^(?:open cheyyi|open chey|teruvu)\s+"""), "open ")
                .replace(Regex("""^(?:search cheyyi|search chey|vetuku|vethuku)\s+"""), "search ")
                .replace(Regex("""^(?:play cheyyi|play chey)\s+"""), "play ")
                .replace(Regex("""^(?:click cheyyi|tap cheyyi)\s+"""), "tap ")
                .replace(Regex("""\b(modati|మొదటి)\b"""), "first")
                .replace(Regex("""\b(rendava|రెండవ)\b"""), "second")
                .replace(Regex("""\b(mudava|మూడవ)\b"""), "third")
                .replace(Regex("""^venakki$"""), "back")
        }
        val parts = chunks.map(::canonical).filter { it.isNotBlank() }
        if (parts.size < 2) return false
        val packages = mapOf("youtube" to "com.google.android.youtube", "you tube" to "com.google.android.youtube", "chrome" to "com.android.chrome", "google chrome" to "com.android.chrome", "whatsapp" to "com.whatsapp", "play store" to "com.android.vending", "google maps" to "com.google.android.apps.maps", "maps" to "com.google.android.apps.maps", "instagram" to "com.instagram.android", "spotify" to "com.spotify.music", "settings" to "com.android.settings")
        val steps = mutableListOf<Pair<String, String>>()
        for (part in parts) {
            val open = Regex("""^(?:open|launch|start)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(part)
            val search = Regex("""^search(?:\s+for)?\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(part)
            val result = Regex("""^(?:play|open|tap)\s+(?:the\s+)?(first|second|third|\d+)(?:st|nd|rd|th)?\s+(?:video|result)$""", RegexOption.IGNORE_CASE).matchEntire(part)
            val tap = Regex("""^(?:tap|click|press)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(part)
            when {
                open != null && result == null -> {
                    val pkg = packages[open.groupValues[1].trim().lowercase(Locale.ROOT)] ?: run {
                        addMessage("WYRA", "Unsupported app in plan. Nothing executed."); return true
                    }
                    steps.add("open" to pkg)
                }
                search != null -> steps.add("search" to search.groupValues[1].trim())
                result != null -> {
                    val n = when (val v = result.groupValues[1].lowercase(Locale.ROOT)) {
                        "first" -> 1; "second" -> 2; "third" -> 3; else -> v.toIntOrNull()
                    }
                    if (n == null || n !in 1..10) {
                        addMessage("WYRA", "Unsupported result number. Nothing executed."); return true
                    }
                    steps.add("result" to n.toString())
                }
                part.equals("back", true) || part.equals("go back", true) -> steps.add("back" to "")
                part == "scroll down" || part == "scroll up" -> steps.add("scroll" to part)
                tap != null -> steps.add("tap" to tap.groupValues[1].trim())
                else -> { addMessage("WYRA", "Unsupported plan step: " + part + ". Nothing executed."); return true }
            }
        }
        val service = WyraAccessibilityService.instance ?: run {
            addMessage("WYRA", "Enable WYRA Accessibility first."); return true
        }
        val id = ++genericSearchTaskId
        chromeTaskRunning = false
        service.cancelPendingSearch()
        val handler = android.os.Handler(mainLooper)
        var index = 0
        var phase = 0
        var lastAttempt = 0L
        var deadline = android.os.SystemClock.elapsedRealtime() + 15000L
        var activePackage = ""
        var lastQuery = ""
        fun stop(reason: String) {
            if (id != genericSearchTaskId) return
            ++genericSearchTaskId
            service.cancelPendingSearch()
            addMessage("WYRA", reason)
            speak(reason)
        }
        fun next() {
            index++
            phase = 0
            lastAttempt = 0L
            deadline = android.os.SystemClock.elapsedRealtime() + 15000L
        }
        fun poll() {
            if (id != genericSearchTaskId) return
            if (index >= steps.size) {
                stop("Plan finished. Tap and navigation outcomes may need manual confirmation.")
                return
            }
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                stop("Plan stopped at step " + (index + 1) + ". Expected screen was not verified.")
                return
            }
            val (kind, value) = steps[index]
            val now = android.os.SystemClock.elapsedRealtime()
            val pkg = service.getActivePackageName()
            when (kind) {
                "open" -> {
                    if (phase == 0) {
                        val intent = packageManager.getLaunchIntentForPackage(value)
                        if (intent == null) { stop("App unavailable."); return }
                        try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); activePackage = value; lastQuery = ""; phase = 1 }
                        catch (_: Exception) { stop("Could not open app."); return }
                    } else if (pkg == value) next()
                }
                "search" -> if (pkg == activePackage && activePackage.isNotBlank()) {
                    if (phase == 0 && now - lastAttempt >= 2500L) {
                        lastAttempt = now
                        if (service.searchInActiveApp(value)) { lastQuery = value; phase = 1 }
                    } else if (phase == 1 && service.hasVisibleSearchQuery(value)) next()
                }
                "result" -> if (pkg == activePackage && lastQuery.isNotBlank()) {
                    val n = value.toInt()
                    if (activePackage == "com.google.android.youtube") {
                        if (phase == 0 && now - lastAttempt >= 2500L) {
                            lastAttempt = now
                            if (service.openVerifiedYouTubeResult(n, lastQuery)) phase = 1
                        } else if (phase == 1 && service.hasSelectedYouTubeTitle()) next()
                    } else { stop("Result selection is not safely supported for this app."); return }
                }
                "tap" -> if (pkg == activePackage && activePackage.isNotBlank()) {
                    when (service.tapUniqueVisibleLabel(value)) {
                        "clicked" -> next()
                        "ambiguous" -> { stop("More than one matching control."); return }
                        "blocked" -> { stop("Manual action required."); return }
                    }
                }
                "scroll" -> if (pkg == activePackage && activePackage.isNotBlank()) {
                    val moved = if (value == "scroll down") service.scrollActiveWindow() else service.scrollBackward()
                    if (moved) next() else { stop("Could not scroll the active screen."); return }
                }
                "back" -> if (pkg == activePackage && activePackage.isNotBlank()) {
                    if (service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)) next()
                }
            }
            handler.postDelayed({ poll() }, 600L)
        }
        handler.post { poll() }
        return true
    }

    private fun handleUserMessage(message: String) {
        val effectiveMessage = if (currentLang == "hi") HindiCommandTranslator.normalize(message) else message
        val notificationCommand = effectiveMessage.lowercase(Locale.ROOT)
        if (notificationCommand.contains("read my messages") ||
            notificationCommand.contains("read messages") ||
            notificationCommand.contains("na messages chaduvu") ||
            notificationCommand.contains("messages chaduvu") ||
            notificationCommand.contains("notifications chaduvu")) {
            readPendingNotifications()
            return
        }
        if (isScreenVisionRequest(effectiveMessage)) {
            requestScreenCapture(effectiveMessage)
            return
        }
        if (tryVoicePlan(effectiveMessage)) return
        if (tryVisibleVoiceTap(effectiveMessage)) return
        if (tryChromeSearchSequence(effectiveMessage)) return
        if (tryGenericAppSearch(effectiveMessage)) return
        if (tryHandleExtendedCommands(effectiveMessage)) return
        if (tryHandleTeluguCommand(effectiveMessage)) return
        if (tryOpenAppFromMain(effectiveMessage)) return
        sendToWyra(effectiveMessage)
    }

    private fun readPendingNotifications() {
        val prefs = getSharedPreferences("wyra_notification_reader", MODE_PRIVATE)
        val items = try {
            org.json.JSONArray(prefs.getString("pending", "[]") ?: "[]")
        } catch (_: Exception) {
            org.json.JSONArray()
        }
        if (items.length() == 0) {
            val reply = "No saved message previews. Notification access may be off, or the apps may hide their message previews."
            addMessage("WYRA", reply)
            speak(reply)
            return
        }
        val lines = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val sender = item.optString("sender")
            val body = item.optString("body")
            if (sender.isNotBlank() && body.isNotBlank()) lines.add("Message from $sender. $body")
        }
        prefs.edit().putString("pending", "[]").apply()
        val reply = if (lines.isEmpty()) "No readable message previews are available."
            else lines.joinToString(". ")
        addMessage("WYRA", reply)
        speak(reply)
    }

    private fun startWakeService() {
        // Manual wake button: start the command-listening session directly.
        // No keyword detector or "Hey Jarvis" phrase is required.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            pendingWakeOverlayPermission = true
            addMessage("WYRA", "Allow Display over other apps once so the WYRA floating pill can appear.")
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                pendingWakeOverlayPermission = false
                addMessage("WYRA", "Unable to open overlay permission settings.")
            }
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_WAKE_AUDIO)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATION)
            return
        }

        val intent = Intent(this, JarvisSessionService::class.java).apply {
            action = JarvisSessionService.ACTION_START_SESSION
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            wakeActive = true
            updateStatusIfVisible()
            addMessage("WYRA", "WAKE MODE ON. WYRA is listening for your commands. No wake word needed.")
        } catch (_: Exception) {
            wakeActive = false
            addMessage("WYRA", "Unable to start WYRA voice mode.")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED

        when (requestCode) {
            REQUEST_WAKE_AUDIO -> if (granted) startWakeService() else addMessage("WYRA", "Microphone permission is required.")
            REQUEST_NOTIFICATION -> if (granted) startWakeService() else addMessage("WYRA", "Notification permission was not granted.")
            REQUEST_SPEAK_AUDIO -> if (granted) startVoiceInput() else {
                setListening(false)
                addMessage("WYRA", "Microphone permission is required.")
            }
            105 -> if (granted) startAgentSession() else {
                agentActive = false
                addMessage("WYRA", "Microphone permission is required to start the voice agent.")
            }
            REQUEST_CALL_PERMS -> {
                val target = pendingCallName
                pendingCallName = null
                if (!granted) {
                    addMessage("WYRA", "Contacts permission is needed to find that person. No call was placed.")
                } else if (!target.isNullOrBlank()) {
                    val res = WyraActionExecutor.execute(WyraAgentAction(type = "CALL_CONTACT", value = target), this)
                    addMessage("WYRA", res)
                    speak(res)
                }
            }
        }
    }

    private fun registerScreenAnalysisReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter(ACTION_SCREEN_ANALYSIS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenAnalysisReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenAnalysisReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun startScreenMonitoring() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            addMessage("WYRA", "Screen sharing requires Android 5.0 or later.")
            return
        }
        requestScreenCapture("Describe the currently shared screen only when asked. Do not perform actions or send anything automatically.")
    }

    private fun startAgentSession() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            pendingAgentOverlayPermission = true
            addMessage("WYRA", "Please allow Display over other apps so the WYRA pill can appear.")
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                pendingAgentOverlayPermission = false
                addMessage("WYRA", "Unable to open overlay permission settings.")
            }
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 105)
            return
        }
        if (agentActive) {
            addMessage("WYRA", "Agent is already active. Give me a voice or text command.")
            return
        }
        agentActive = true
        if (::status.isInitialized) {
            status.text = "●  STARTING AGENT..."
            status.setTextColor(green)
        }
        addMessage("WYRA", "Android will ask permission for a visible screen-sharing session. WYRA will not announce or upload screen changes automatically. You can ask 'screen choodu' to read visible text, and tap STOP to end the session.")
        requestScreenCapture("Describe the current screen and identify what I can help with. Do not perform any action.")
    }

    private fun stopAllMicrophoneListening() {
        chromeTaskRunning = false
        genericSearchTaskId++
        WyraAccessibilityService.instance?.cancelPendingSearch()
        agentActive = false
        stopService(Intent(this, ScreenCaptureService::class.java))
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null

        try {
            tts.stop()
        } catch (_: Exception) {
        }

        stopService(Intent(this, WakeService::class.java))
        stopService(Intent(this, JarvisSessionService::class.java))
        wakeActive = false
        listening = false
        speaking = false
        syncCoreMode()
        if (::status.isInitialized) {
            status.text = "●  AGENT STOPPED"
            status.setTextColor(red)
        }
        if (::listeningView.isInitialized) {
            listeningView.visibility = View.GONE
        }
        addMessage("WYRA", "Stopped. Microphone, voice session and screen monitoring are OFF. Tap START AGENT when you want to start again.")
    }

    private fun startVoiceInput() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_SPEAK_AUDIO)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            addMessage("WYRA", "Speech recognition is not available on this device.")
            return
        }

        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { runOnUiThread { setListening(true) } }
                    override fun onBeginningOfSpeech() {
                        runOnUiThread { if (::status.isInitialized) status.text = "●  HEARING YOUR VOICE..." }
                    }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        runOnUiThread { if (::status.isInitialized) status.text = "●  PROCESSING..." }
                    }
                    override fun onError(error: Int) {
                        runOnUiThread {
                            setListening(false)
                            if (error != SpeechRecognizer.ERROR_CLIENT && error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                                addMessage("WYRA", "I couldn't hear that clearly. Please try again.")
                            }
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        runOnUiThread {
                            setListening(false)
                            val message = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                            if (!message.isNullOrBlank()) {
                                input.setText(message)
                                input.setSelection(input.text.length)
                                addMessage("WYRA", "I heard: $message. Check or correct it in the command box, then tap send. I will not act until you confirm.")
                                textOnlyResponse = false
                            } else {
                                addMessage("WYRA", "I didn't catch that. Please try again.")
                            }
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                val langTag = when (currentLang) { "te", "te-en" -> "te-IN"; "hi" -> "hi-IN"; else -> "en-IN" }
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            setListening(true)
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            setListening(false)
            addMessage("WYRA", "Unable to start voice recognition.")
        }
    }

    private fun sendToWyra(message: String) {
        Thread {
            try {
                val language = when (currentLang) {
                    "te" -> "Telugu"
                    "te-en" -> "Telugu and Tenglish"
                    "hi" -> "Hindi"
                    else -> "English"
                }
                val reply = GeminiVault.generate(this, message.take(4000), language)
                runOnUiThread { addMessage("WYRA", reply); speak(reply) }
            } catch (e: Exception) {
                val reason = e.message?.take(180) ?: e.javaClass.simpleName
                runOnUiThread { addMessage("WYRA", "Gemini request failed: $reason") }
            }
        }.start()
    }

    // Soft, emotional voice preset for permission/status alerts only.
    // The normal WYRA voice settings are restored when the alert finishes.
    private fun speakEmotionalAlert(message: String) {
        if (!::tts.isInitialized || message.isBlank()) return

        try {
            speechRecognizer?.stopListening()

            val originalVoice = tts.voice
            val localePrefix = when (currentLang) { "te", "te-en" -> "te"; "hi" -> "hi"; else -> "en" }
            val availableVoices = tts.voices.orEmpty()

            val femaleVoice = availableVoices.firstOrNull { voice ->
                val name = voice.name.lowercase(Locale.ROOT)
                voice.locale.language == localePrefix &&
                    (name.contains("female") || name.contains("woman") ||
                     name.contains("fem") || name.contains(" f1"))
            }

            if (femaleVoice != null) {
                tts.voice = femaleVoice
            } else {
                // Android TTS engines do not expose a reliable gender flag.
                // Use the currently installed voice if no clearly named female voice exists.
                tts.voice = originalVoice
            }

            tts.setPitch(1.16f)
            tts.setSpeechRate(0.82f)

            val utteranceId = "WYRA_ALERT_${System.currentTimeMillis()}"
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                private fun restoreNormalVoice() {
                    runOnUiThread {
                        try {
                            if (originalVoice != null) tts.voice = originalVoice
                            applyVoiceSettings()
                            setSpeaking(false)
                        } catch (_: Exception) {
                        }
                    }
                }

                override fun onStart(id: String?) {
                    runOnUiThread { setSpeaking(true) }
                }

                override fun onDone(id: String?) = restoreNormalVoice()

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = restoreNormalVoice()
            })

            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
            }
            tts.speak(message, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        } catch (_: Exception) {
            applyVoiceSettings()
            speak(message)
        }
    }

    private fun speak(message: String) {
        if (textOnlyResponse) {
            textOnlyResponse = false
            return
        }
        if (!::tts.isInitialized) return
        try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        applyVoiceSettings()
        val utteranceId = "WYRA_MAIN_${System.currentTimeMillis()}"
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { runOnUiThread { setSpeaking(true) } }
            override fun onDone(id: String?) { runOnUiThread { setSpeaking(false) } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { runOnUiThread { setSpeaking(false) } }
        })
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
        }
        tts.speak(message, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
    }

    override fun onInit(statusCode: Int) {
        if (statusCode == TextToSpeech.SUCCESS) {
            updateLanguage()
            applyVoiceSettings()
        }
    }

    override fun onPause() {
        if (::core.isInitialized) core.pauseAnimation()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::core.isInitialized) core.resumeAnimation()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.canDrawOverlays(this)) {
            if (pendingWakeOverlayPermission) {
                pendingWakeOverlayPermission = false
                startWakeService()
            }
            if (pendingAgentOverlayPermission) {
                pendingAgentOverlayPermission = false
                startAgentSession()
            }
        }
    }

    override fun onDestroy() {
        chromeTaskRunning = false
        genericSearchTaskId++
        WyraAccessibilityService.instance?.cancelPendingSearch()
        stopService(Intent(this, ScreenCaptureService::class.java))
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Exception) {
        }
        if (screenReceiverRegistered) {
            try { unregisterReceiver(screenAnalysisReceiver) } catch (_: Exception) {}
            screenReceiverRegistered = false
        }
        if (::tts.isInitialized) {
            tts.stop()
            tts.shutdown()
        }
        super.onDestroy()
    }
}
