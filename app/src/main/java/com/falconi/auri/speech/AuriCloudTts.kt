package com.falconi.auri.speech

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AuriAuthResult(val token: String, val email: String, val monthlyLimitChars: Int)

object AuriCloudTts {
    private const val BASE_URL = "https://auri-tts.egor-ponomarev-2k.workers.dev"
    private const val ELEVENLABS_URL = "https://api.elevenlabs.io"
    private const val KEY_ALIAS = "auri_elevenlabs_api_key"
    private const val KEY_PREFS = "auri_secure"
    private const val MALE_VOICE_ID = "huXlXYhtMIZkTYxM93t6"
    private const val FEMALE_VOICE_ID = "IO0VLmDxIb8N5msewtV4"

    private fun getOrCreateEncryptionKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    fun saveApiKey(context: Context, apiKey: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateEncryptionKey())
        val encrypted = cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE).edit()
            .putString("elevenlabs_key", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("elevenlabs_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun hasSavedApiKey(context: Context): Boolean =
        context.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE).contains("elevenlabs_key")

    fun getSavedApiKey(context: Context): String? {
        val prefs = context.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE)
        val encrypted = prefs.getString("elevenlabs_key", null) ?: return null
        val iv = prefs.getString("elevenlabs_iv", null) ?: return null
        return try {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val secret = store.getKey(KEY_ALIAS, null) as? SecretKey ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun clearSavedApiKey(context: Context) {
        context.getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE).edit()
            .remove("elevenlabs_key").remove("elevenlabs_iv").apply()
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) { }
    }

    suspend fun authenticate(email: String, password: String, register: Boolean): AuriAuthResult =
        withContext(Dispatchers.IO) {
            val path = if (register) "/v1/auth/register" else "/v1/auth/login"
            val body = JSONObject().put("email", email.trim()).put("password", password).toString()
            val connection = (URL(BASE_URL + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val response = stream.bufferedReader().use { it.readText() }
                val json = JSONObject(response)
                if (status !in 200..299) throw IllegalStateException(json.optString("error", "Ошибка авторизации"))
                val user = json.optJSONObject("user") ?: JSONObject()
                AuriAuthResult(
                    token = json.getString("token"),
                    email = user.optString("email", email.trim()),
                    monthlyLimitChars = user.optInt("monthlyLimitChars", 10000)
                )
            } finally {
                connection.disconnect()
            }
        }

    suspend fun loadSettings(token: String): org.json.JSONObject =
        withContext(Dispatchers.IO) {
            val connection = (URL("$BASE_URL/v1/settings").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 20000
                setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val body = stream.bufferedReader().use { it.readText() }
                if (status !in 200..299) throw IllegalStateException("Не удалось загрузить настройки AURI ($status)")
                org.json.JSONObject(body).optJSONObject("settings") ?: org.json.JSONObject()
            } finally { connection.disconnect() }
        }

    suspend fun saveSettings(token: String, settings: org.json.JSONObject) =
        withContext(Dispatchers.IO) {
            val connection = (URL("$BASE_URL/v1/settings").openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                connectTimeout = 12000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                val body = org.json.JSONObject().put("settings", settings).toString()
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val response = stream.bufferedReader().use { it.readText() }
                if (status !in 200..299) throw IllegalStateException("Не удалось сохранить настройки AURI ($status)")
            } finally { connection.disconnect() }
        }

    suspend fun validateApiKey(apiKey: String): String =
        withContext(Dispatchers.IO) {
            val connection = (URL(ELEVENLABS_URL + "/v1/user").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 20000
                setRequestProperty("xi-api-key", apiKey)
                setRequestProperty("Accept", "application/json")
            }
            try {
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val json = JSONObject(response.ifBlank { "{}" })
                if (status !in 200..299) throw IllegalStateException(
                    if (status == 401 || status == 403) "Ключ неверный или в нём нет нужных разрешений" else "Не удалось проверить ключ ElevenLabs ($status)"
                )
                json.optString("email", "аккаунт ElevenLabs")
            } finally {
                connection.disconnect()
            }
        }

    suspend fun synthesize(apiKey: String, text: String, speaker: String): ByteArray =
        withContext(Dispatchers.IO) {
            val voiceId = if (speaker == "female") FEMALE_VOICE_ID else MALE_VOICE_ID
            val endpoint = "$ELEVENLABS_URL/v1/text-to-speech/$voiceId/stream?output_format=mp3_44100_128&optimize_streaming_latency=2"
            val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 45000
                doOutput = true
                setRequestProperty("xi-api-key", apiKey)
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "audio/mpeg")
            }
            try {
                val body = JSONObject()
                    .put("text", text)
                    .put("model_id", "eleven_v4")
                    .put("voice_settings", JSONObject()
                        .put("stability", 0.45)
                        .put("similarity_boost", 0.8)
                        .put("style", 0.15)
                        .put("use_speaker_boost", true))
                    .toString()
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                if (status !in 200..299) {
                    val message = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val detail = try {
                        val error = JSONObject(message)
                        error.optJSONObject("detail")?.optString("message")
                            ?: error.optString("detail", error.optString("message", "Ошибка ElevenLabs ($status)"))
                    } catch (_: Exception) { "Ошибка ElevenLabs ($status)" }
                    throw IllegalStateException(detail)
                }
                val output = ByteArrayOutputStream()
                connection.inputStream.use { input -> input.copyTo(output) }
                output.toByteArray()
            } finally {
                connection.disconnect()
            }
        }
}
