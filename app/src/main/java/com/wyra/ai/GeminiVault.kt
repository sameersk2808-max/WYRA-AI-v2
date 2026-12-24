package com.wyra.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object GeminiVault {
    private const val PREFS = "wyra_gemini_vault"
    private const val ALIAS = "wyra_gemini_aes_v1"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
         .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
         .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun hash(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, 180000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    fun hasPassword(context: Context) = prefs(context).contains("password_hash")
    fun hasKey(context: Context) = prefs(context).contains("key_cipher")

    fun createPassword(context: Context, password: CharArray): Boolean {
        if (password.size < 6) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val digest = hash(password, salt)
        prefs(context).edit()
            .putString("password_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("password_hash", Base64.encodeToString(digest, Base64.NO_WRAP))
            .apply()
        return true
    }

    fun verifyPassword(context: Context, password: CharArray): Boolean {
        val p = prefs(context)
        val salt = p.getString("password_salt", null) ?: return false
        val expected = p.getString("password_hash", null) ?: return false
        val actual = hash(password, Base64.decode(salt, Base64.NO_WRAP))
        return java.security.MessageDigest.isEqual(actual, Base64.decode(expected, Base64.NO_WRAP))
    }

    fun saveKey(context: Context, apiKey: String) {
        require(apiKey.isNotBlank())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(apiKey.trim().toByteArray(Charsets.UTF_8))
        prefs(context).edit()
            .putString("key_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("key_cipher", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    fun readKey(context: Context): String? {
        val p = prefs(context)
        val iv = p.getString("key_iv", null) ?: return null
        val data = p.getString("key_cipher", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    fun deleteKey(context: Context) {
        prefs(context).edit().remove("key_iv").remove("key_cipher").apply()
    }

    fun hasOpenRouterKey(context: Context) = prefs(context).contains("openrouter_key_cipher")

    fun saveOpenRouterKey(context: Context, apiKey: String) {
        require(apiKey.isNotBlank())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(apiKey.trim().toByteArray(Charsets.UTF_8))
        prefs(context).edit()
            .putString("openrouter_key_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("openrouter_key_cipher", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    private fun readOpenRouterKey(context: Context): String? {
        val p = prefs(context)
        val iv = p.getString("openrouter_key_iv", null) ?: return null
        val data = p.getString("openrouter_key_cipher", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    fun deleteOpenRouterKey(context: Context) {
        prefs(context).edit().remove("openrouter_key_iv").remove("openrouter_key_cipher").apply()
    }


    // Portable backup encryption is derived from a user passphrase, not Android Keystore,
    // so it can be decrypted after uninstall/reinstall on another installation.
    fun exportBackup(context: Context, password: CharArray): ByteArray {
        require(password.size >= 8) { "Backup password must be at least 8 characters." }
        val gemini = if (hasKey(context)) readKey(context) else null
        val openRouter = if (hasOpenRouterKey(context)) readOpenRouterKey(context) else null
        require(!gemini.isNullOrBlank() || !openRouter.isNullOrBlank()) { "No API keys are saved to back up." }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val derived = hash(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derived, "AES"))
        val payload = JSONObject()
            .put("version", 1)
            .put("gemini", gemini ?: "")
            .put("openrouter", openRouter ?: "")
        val encrypted = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
        return JSONObject()
            .put("format", "WYRA-KEY-BACKUP")
            .put("version", 1)
            .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .toString(2).toByteArray(Charsets.UTF_8)
    }

    fun importBackup(context: Context, password: CharArray, backup: ByteArray) {
        require(password.size >= 8) { "Enter the backup password (at least 8 characters)." }
        val envelope = JSONObject(String(backup, Charsets.UTF_8))
        require(envelope.optString("format") == "WYRA-KEY-BACKUP" && envelope.optInt("version") == 1) {
            "This is not a supported WYRA backup file."
        }
        val salt = Base64.decode(envelope.getString("salt"), Base64.NO_WRAP)
        val iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
        val encrypted = Base64.decode(envelope.getString("ciphertext"), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(hash(password, salt), "AES"), GCMParameterSpec(128, iv))
        val payload = JSONObject(String(cipher.doFinal(encrypted), Charsets.UTF_8))
        val gemini = payload.optString("gemini", "")
        val openRouter = payload.optString("openrouter", "")
        require(gemini.isNotBlank() || openRouter.isNotBlank()) { "Backup contains no API keys." }
        if (gemini.isNotBlank()) saveKey(context, gemini)
        if (openRouter.isNotBlank()) saveOpenRouterKey(context, openRouter)
    }

    fun generate(context: Context, prompt: String, language: String, imageBase64: String? = null): String {
        val hasGemini = hasKey(context)
        val hasOpenRouter = hasOpenRouterKey(context)
        if (!hasGemini && !hasOpenRouter) {
            throw IllegalStateException("Save a Gemini or OpenRouter API key in Settings > GEMINI VAULT.")
        }
        var geminiError: Exception? = null
        if (hasGemini) {
            try {
                return generateWithGemini(context, prompt, language, imageBase64)
            } catch (e: Exception) {
                geminiError = e
            }
        }
        if (hasOpenRouter) {
            try {
                return generateWithOpenRouter(context, prompt, language, imageBase64)
            } catch (e: Exception) {
                val first = geminiError?.message?.take(120)
                throw IllegalStateException(
                    if (first != null) "Gemini failed ($first); OpenRouter fallback failed: ${e.message?.take(160)}"
                    else "OpenRouter request failed: ${e.message?.take(180)}",
                    e
                )
            }
        }
        throw geminiError ?: IllegalStateException("No AI provider is configured.")
    }

    fun testOpenRouter(context: Context): String {
        if (!hasOpenRouterKey(context)) throw IllegalStateException("Save an OpenRouter API key first.")
        return generateWithOpenRouter(context, "Reply with exactly: WYRA OpenRouter connected.", "English", null)
    }

    fun testGemini(context: Context): String {
        if (!hasKey(context)) throw IllegalStateException("Save a Gemini API key first.")
        return generateWithGemini(context, "Reply with exactly: WYRA Gemini connected.", "English", null)
    }

    fun generateOpenRouterFallback(context: Context, prompt: String, language: String): String {
        if (!hasOpenRouterKey(context)) throw IllegalStateException("OpenRouter API key is not saved.")
        return generateWithOpenRouter(context, prompt, language, null)
    }

    private fun generateWithGemini(context: Context, prompt: String, language: String, imageBase64: String? = null): String {
        val apiKey = readKey(context) ?: throw IllegalStateException("Gemini API key is not saved.")
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=" + java.net.URLEncoder.encode(apiKey, "UTF-8")
        val parts = JSONArray().put(JSONObject().put("text", "You are WYRA, a helpful Android assistant. Reply in $language. Follow safety rules. Never send messages, submit forms, make payments, post, delete, or change account/security settings. Ask the user to do sensitive actions manually.\n\n$prompt"))
        if (!imageBase64.isNullOrBlank()) {
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", imageBase64)))
        }
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.2).put("maxOutputTokens", 1800).apply { if (prompt.contains("action_schema")) put("responseMimeType", "application/json") })
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 20000; readTimeout = 40000
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("Gemini HTTP $code: " + responseText.take(220))
            val root = JSONObject(responseText)
            val candidates = root.optJSONArray("candidates") ?: throw IllegalStateException("Gemini returned no candidates.")
            val content = candidates.optJSONObject(0)?.optJSONObject("content")
            val responseParts = content?.optJSONArray("parts") ?: throw IllegalStateException("Gemini response was empty.")
            val output = (0 until responseParts.length()).mapNotNull { responseParts.optJSONObject(it)?.optString("text") }.joinToString("\n").trim()
            if (output.isBlank()) throw IllegalStateException("Gemini response was empty.")
            return output
        } finally { connection.disconnect() }
    }

    private fun generateWithOpenRouter(context: Context, prompt: String, language: String, imageBase64: String? = null): String {
        val apiKey = readOpenRouterKey(context) ?: throw IllegalStateException("OpenRouter API key is not saved.")
        val systemPrompt = "You are WYRA, a helpful Android assistant. Reply in $language. Follow safety rules. Never send messages, submit forms, make payments, post, delete, or change account/security settings. Ask the user to do sensitive actions manually."
        val userContent: Any = if (imageBase64.isNullOrBlank()) {
            "$systemPrompt\n\n$prompt"
        } else {
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", "$systemPrompt\n\n$prompt"))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageBase64")))
        }
        val messages = JSONArray()
        if (imageBase64.isNullOrBlank()) {
            messages.put(JSONObject().put("role", "user").put("content", userContent))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", userContent))
        }
        val body = JSONObject()
            .put("model", "openrouter/free")
            .put("messages", messages)
            .put("temperature", 0.2)
            .put("max_tokens", 1800)
        val connection = (URL("https://openrouter.ai/api/v1/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 20000; readTimeout = 45000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("HTTP-Referer", "https://github.com/sameersk2808-max/WYRA-jarvis")
            setRequestProperty("X-Title", "WYRA AI")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("OpenRouter HTTP $code: " + responseText.take(220))
            val root = JSONObject(responseText)
            val output = root.optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content").orEmpty().trim()
            if (output.isBlank()) throw IllegalStateException("OpenRouter returned an empty response.")
            return output
        } finally { connection.disconnect() }
    }
}
