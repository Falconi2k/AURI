package com.falconi.auri

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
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
            if (asset.optString("name") == "AURI.apk") { apk = asset.optString("browser_download_url"); break }
        }
        return AuriUpdate(installed, latest, apk?.takeIf { it.startsWith("https://") }
            ?: throw IOException("В последнем релизе нет AURI.apk"))
    } finally { connection.disconnect() }
}

@Composable
fun UpdateControl(showDetails: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager }
    var update by remember { mutableStateOf<AuriUpdate?>(null) }
    var checking by remember { mutableStateOf(true) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(-1L) }
    var downloadId by remember { mutableLongStateOf(-1L) }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var message by remember { mutableStateOf("Проверяю обновления…") }
    var showDownloadDialog by remember { mutableStateOf(false) }

    fun installPending() {
        val uri = pendingUri ?: return
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            message = "Разреши установку приложений из AURI, затем нажми «Установить обновление»"
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    DisposableEffect(context, downloadId) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
                val completed = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                if (completed != downloadId || completed < 0L) return
                manager.query(DownloadManager.Query().setFilterById(completed))?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                        val status = if (index >= 0) cursor.getInt(index) else -1
                        downloading = false
                        if (status == DownloadManager.STATUS_SUCCESSFUL) {
                            pendingUri = manager.getUriForDownloadedFile(completed)
                            message = if (pendingUri != null) "Обновление скачано" else "Не удалось открыть APK"
                        } else {
                            val reasonIndex = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)
                            val reason = if (reasonIndex >= 0) cursor.getInt(reasonIndex) else -1
                            message = "Ошибка скачивания ($reason)"
                        }
                    }
                }
            }
        }
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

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
            } finally { checking = false }
        }
    }


    LaunchedEffect(downloadId, downloading) {
        if (downloadId < 0L || !downloading) return@LaunchedEffect
        while (downloading) {
            manager.query(DownloadManager.Query().setFilterById(downloadId))?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val downloadedIndex = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    val totalIndex = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    if (downloadedIndex >= 0) downloadedBytes = cursor.getLong(downloadedIndex)
                    if (totalIndex >= 0) totalBytes = cursor.getLong(totalIndex)
                    if (totalBytes > 0L) downloadProgress = (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                    val statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    if (statusIndex >= 0 && cursor.getInt(statusIndex) == DownloadManager.STATUS_FAILED) {
                        downloading = false
                        val reasonIndex = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)
                        val reason = if (reasonIndex >= 0) cursor.getInt(reasonIndex) else -1
                        message = "Ошибка скачивания ($reason)"
                    }
                }
            }
            delay(350)
        }
    }

    LaunchedEffect(Unit) { checkUpdates() }

    if (showDownloadDialog) {
        AlertDialog(
            onDismissRequest = { if (!downloading) showDownloadDialog = false },
            title = { Text("Обновление AURI") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (downloading) "Скачиваю новую версию…" else message)
                    LinearProgressIndicator(
                        progress = { downloadProgress },
                        modifier = Modifier.fillMaxWidth().height(6.dp)
                    )
                    Text(
                        if (totalBytes > 0L) {
                            "${(downloadProgress * 100).toInt()}% · ${downloadedBytes / 1024 / 1024} из ${totalBytes / 1024 / 1024} МБ"
                        } else {
                            "${downloadedBytes / 1024 / 1024} МБ скачано"
                        }
                    )
                }
            },
            confirmButton = {
                if (!downloading) {
                    TextButton(onClick = { showDownloadDialog = false }) { Text("Закрыть") }
                }
            },
            dismissButton = {
                if (downloading) {
                    TextButton(onClick = {
                        if (downloadId >= 0L) manager.remove(downloadId)
                        downloading = false
                        showDownloadDialog = false
                        message = "Скачивание отменено"
                    }) { Text("Отмена") }
                }
            }
        )
    }

    // Show update prompt globally as soon as a newer release is found.
    if (showDetails || update?.available == true) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Обновления AURI")
        Text(update?.let { "Установлена: v${it.installedVersion} · Последняя: v${it.latestVersion}" } ?: "Версия: проверка…")
        Text(message)
        if (downloading) {
            LinearProgressIndicator(progress = { downloadProgress }, modifier = Modifier.fillMaxWidth())
            Text(if (totalBytes > 0L) "${(downloadProgress * 100).toInt()}% · ${downloadedBytes / 1024 / 1024} / ${totalBytes / 1024 / 1024} МБ" else "${downloadedBytes / 1024 / 1024} МБ скачано")
        }
        Button(
            enabled = !checking && !downloading && (pendingUri != null || update?.available == true),
            onClick = {
                if (pendingUri != null) runCatching { installPending() }
                    .onFailure { message = "Не удалось открыть установку APK" }
                else {
                    val found = update ?: return@Button
                    val request = DownloadManager.Request(Uri.parse(found.apkUrl))
                        .setTitle("AURI").setDescription("Скачивание обновления")
                        .setMimeType("application/vnd.android.package-archive")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setAllowedOverMetered(true).setAllowedOverRoaming(false)
                    try {
                        val id = manager.enqueue(request)
                        downloadId = id
                        downloading = true
                        showDownloadDialog = true
                        downloadProgress = 0f
                        downloadedBytes = 0L
                        totalBytes = -1L
                        message = "Скачиваю обновление…"
                    } catch (error: Exception) {
                        downloading = false
                        showDownloadDialog = false
                        message = "Не удалось начать скачивание: ${error.message?.take(120) ?: error.javaClass.simpleName}"
                    }
                }
            }
        ) {
            Text(when {
                checking -> "Проверяю…"
                downloading -> "Скачиваю…"
                pendingUri != null -> "Установить обновление"
                update?.available == true -> "Обновить"
                else -> "Обновлений нет"
            })
        }
        OutlinedButton(enabled = !checking && !downloading, onClick = { checkUpdates() }) {
            Text("Проверить обновления")
        }
    }
    }
}
