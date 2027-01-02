package com.falconi.auri.speech

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AuriAuthResult(val token: String, val email: String, val monthlyLimitChars: Int)

object AuriCloudTts {
    private const val BASE_URL = "https://auri-tts.egor-ponomarev-2k.workers.dev"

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

    suspend fun synthesize(token: String, text: String, speaker: String): ByteArray =
        withContext(Dispatchers.IO) {
            val connection = (URL(BASE_URL + "/v1/tts").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 45000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "audio/mpeg")
            }
            try {
                val body = JSONObject().put("text", text).put("speaker", speaker).toString()
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                if (status !in 200..299) {
                    val message = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val detail = try { JSONObject(message).optString("error", "Ошибка нейросетевой озвучки") }
                        catch (_: Exception) { "Ошибка нейросетевой озвучки ($status)" }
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
