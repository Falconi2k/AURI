package com.falconi.auri

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

private const val AURI_RELEASES_API = "https://api.github.com/repos/Falconi2k/AURI/releases/latest"

private data class AuriUpdate(val installedVersion: Long, val latestVersion: Long, val apkUrl: String) {
    val available: Boolean get() = latestVersion > installedVersion
}

private fun findAuriUpdate(context: Context): AuriUpdate {
    @Suppress("DEPRECATION")
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val raw = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    val installed = if (raw >= 1000L) raw - 1000L else raw
    val connection = URL("$AURI_RELEASES_API?check=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 12000
        connection.readTimeout = 12000
        connection.useCaches = false
        connection.setRequestProperty("Cache-Control", "no-cache, no-store")
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "AURI-Android")
        if (connection.responseCode != 200) throw IOException("GitHub API HTTP ${connection.responseCode}")
        val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        val latest = json.optString("tag_name").removePrefix("v").toLongOrNull()
            ?: throw IOException("Не удалось определить версию релиза")
        val assets = json.optJSONArray("assets") ?: throw IOException("В релизе нет APK")
        var apk: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (asset.optString("name") == "AURI.apk") {
                apk = asset.optString("browser_download_url")
                break
            }
        }
        return AuriUpdate(installed, latest, apk?.takeIf { it.startsWith("https://") }
            ?: throw IOException("В последнем релизе нет AURI.apk"))
    } finally {
        connection.disconnect()
    }
}

private fun downloadAuriApk(context: Context, url: String, onProgress: (Long, Long) -> Unit): File {
    val targetDir = File(context.cacheDir, "updates").apply { mkdirs() }
    val apk = File(targetDir, "AURI-update.apk")
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "AURI-Android")
        if (connection.responseCode != 200) throw IOException("Ошибка загрузки: HTTP ${connection.responseCode}")
        val total = connection.contentLengthLong
        connection.inputStream.use { input ->
            apk.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var count: Int
                var received = 0L
                while (input.read(buffer).also { count = it } != -1) {
                    output.write(buffer, 0, count)
                    received += count
                    onProgress(received, total)
                }
            }
        }
        if (apk.length() < 1_000_000L) {
            apk.delete()
            throw IOException("Скачанный APK повреждён или неполный")
        }
        return apk
    } finally {
        connection.disconnect()
    }
}

@Composable
fun UpdateControl(showDetails: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var update by remember { mutableStateOf<AuriUpdate?>(null) }
    var checking by remember { mutableStateOf(true) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var downloaded by remember { mutableStateOf(0L) }
    var total by remember { mutableStateOf(-1L) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf("Проверяю обновления…") }

    fun checkUpdates() {
        scope.launch {
            checking = true
            message = "Проверяю обновления…"
            try {
                update = withContext(Dispatchers.IO) { findAuriUpdate(context) }
                message = if (update?.available == true) "Доступна новая версия" else "Установлена последняя версия"
            } catch (error: Exception) {
                update = null
                message = "Не удалось проверить обновления: ${error.message?.take(100) ?: "ошибка сети"}"
            } finally {
                checking = false
            }
        }
    }

    fun installApk(file: File) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                message = "Разреши AURI устанавливать обновления и вернись сюда"
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")))
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (error: Exception) {
            message = "Не удалось запустить установку: ${error.message?.take(100) ?: "ошибка"}"
        }
    }

    LaunchedEffect(Unit) { checkUpdates() }

    if (showDetails || update?.available == true || (!checking && update == null)) {
        Column(
            Modifier.fillMaxWidth()
                .then(if (showDetails) Modifier.padding(vertical = 12.dp) else Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(androidx.compose.ui.graphics.Color(0xFFEAF0FF))
                    .border(1.dp, androidx.compose.ui.graphics.Color(0xFF9BB9FF), RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 9.dp)),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(if (showDetails) 8.dp else 4.dp)
        ) {
            Text(if (showDetails) "Обновления AURI" else "✨  Доступно обновление AURI")
            Text(update?.let { if (showDetails) "Установлена: v${it.installedVersion} · Последняя: v${it.latestVersion}" else "Новая версия v${it.latestVersion} · Установлена v${it.installedVersion}" } ?: "Версия: проверка…")
            if (showDetails || downloading || message.startsWith("Ошибка") || message.startsWith("Не удалось")) Text(message)
            if (downloading) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(if (total > 0L) {
                    "${(progress * 100).toInt()}% · ${downloaded / 1024 / 1024} из ${total / 1024 / 1024} МБ"
                } else "${downloaded / 1024 / 1024} МБ скачано")
            }
            Button(
                enabled = !checking && !downloading && (downloadedApk != null || update?.available == true || update == null),
                onClick = {
                    val ready = downloadedApk
                    if (ready != null && ready.exists()) {
                        installApk(ready)
                    } else {
                        val found = update
                        if (found == null) {
                            checkUpdates()
                            return@Button
                        }
                        downloading = true
                        progress = 0f
                        downloaded = 0L
                        total = -1L
                        message = "Скачиваю обновление…"
                        scope.launch {
                            try {
                                val file = withContext(Dispatchers.IO) {
                                    downloadAuriApk(context, found.apkUrl) { received, length ->
                                        downloaded = received
                                        total = length
                                        if (length > 0L) progress = (received.toFloat() / length).coerceIn(0f, 1f)
                                    }
                                }
                                downloadedApk = file
                                progress = 1f
                                message = "Загрузка завершена. Запускаю установку…"
                                downloading = false
                                installApk(file)
                            } catch (error: Exception) {
                                downloading = false
                                message = "Ошибка обновления: ${error.message?.take(120) ?: "неизвестная ошибка"}"
                            }
                        }
                    }
                }
            ) {
                Text(when {
                    checking -> "Проверяю…"
                    downloading -> "Скачиваю…"
                    downloadedApk != null -> "Повторить установку"
                    update?.available == true -> if (showDetails) "Обновить" else "Обновить сейчас"
                    update == null -> "Повторить проверку"
                    else -> "Обновлений нет"
                })
            }
            if (showDetails) {
                OutlinedButton(enabled = !checking && !downloading, onClick = { checkUpdates() }) {
                    Text("Проверить обновления")
                }
            }
        }
    }
}
