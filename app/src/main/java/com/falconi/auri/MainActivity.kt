package com.falconi.auri

import android.Manifest
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect as AndroidRect
import android.graphics.YuvImage
import android.os.Bundle
import android.media.MediaPlayer
import android.util.Size
import android.view.TextureView
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.googlecode.tesseract.android.TessBaseAPI
import com.mikimn.droiduvc.compose.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.Date
import java.text.DateFormat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AuriApp() }
    }
}

private data class AuriLogEntry(val type: String, val title: String, val details: String, val time: Long)

private data class SubtitleArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun normalized(): SubtitleArea {
        val l = left.coerceIn(0f, 1f)
        val t = top.coerceIn(0f, 1f)
        val r = right.coerceIn(l + 0.05f, 1f)
        val b = bottom.coerceIn(t + 0.04f, 1f)
        return SubtitleArea(l, t, r, b)
    }
}

private fun engineLanguage(engine: TextToSpeech?): Int =
    try { engine?.setLanguage(Locale("ru", "RU")) ?: TextToSpeech.LANG_MISSING_DATA }
    catch (_: Exception) { TextToSpeech.LANG_MISSING_DATA }

// Resolve a speaker label at the beginning of an OCR block and remove it from speech.
private data class ParsedSubtitle(val speaker: String?, val text: String)

private fun parseSpeakerSubtitle(raw: String, maleNames: List<String>, femaleNames: List<String>): ParsedSubtitle {
    val lines = raw.replace('\r', '\n').split('\n').map { it.trim() }.filter { it.isNotBlank() }
    if (lines.isEmpty()) return ParsedSubtitle(null, "")
    val allNames = (maleNames.map { it to "male" } + femaleNames.map { it to "female" })
        .filter { it.first.isNotBlank() }
        .sortedByDescending { it.first.length }
    for ((name, gender) in allNames) {
        val escaped = Regex.escape(name.trim())
        val inline = Regex("^$escaped\\s*[:：\\-–—]\\s*(.*)$", RegexOption.IGNORE_CASE)
        val separate = Regex("^$escaped\\s*[:：]?$", RegexOption.IGNORE_CASE)
        val first = lines.first()
        val inlineMatch = inline.matchEntire(first)
        if (inlineMatch != null) {
            val speech = (listOf(inlineMatch.groupValues[1]) + lines.drop(1)).joinToString(" ").trim()
            return ParsedSubtitle(gender, speech)
        }
        if (separate.matches(first) && lines.size > 1) {
            return ParsedSubtitle(gender, lines.drop(1).joinToString(" ").trim())
        }
    }
    return ParsedSubtitle(null, lines.joinToString(" "))
}

// Remove OCR noise before showing or speaking subtitles.
private fun cleanOcrText(raw: String): String {
    val normalized = raw
        .replace('’', '\'')
        .replace('“', '"').replace('”', '"')
        .replace(Regex("[^\\p{L}\\p{N}\\s.,!?;:'\"()\\-—…]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
    return normalized
        .split(Regex("(?<=[.!?])\\s+|\\n+"))
        .map { it.trim().replace(Regex("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}.,!?…]+$"), "") }
        .filter { line ->
            val words = line.split(Regex("\\s+")).filter { it.isNotBlank() }
            val letters = line.count { it.isLetter() }
            // Ignore isolated OCR fragments such as random one- or two-letter marks.
            words.isNotEmpty() && letters >= 3 &&
                words.any { word -> word.any(Char::isLetter) } &&
                words.none { it.length == 1 && !it[0].isLetter() }
        }
        .joinToString(" ")
}

@Composable
private fun AuriApp() {
    val context = LocalContext.current
    val cloudScope = rememberCoroutineScope()
    val cloudPrefs = remember { context.getSharedPreferences("auri_cloud", android.content.Context.MODE_PRIVATE) }
    var cloudToken by remember { mutableStateOf(cloudPrefs.getString("token", "") ?: "") }
    var cloudEmail by remember { mutableStateOf(cloudPrefs.getString("email", "") ?: "") }
    var cloudPassword by remember { mutableStateOf("") }
    var elevenLabsApiKey by remember { mutableStateOf("") }
    var elevenLabsKeyConnected by remember { mutableStateOf(com.falconi.auri.speech.AuriCloudTts.hasSavedApiKey(context)) }
    var elevenLabsKeyBusy by remember { mutableStateOf(false) }
    var elevenLabsKeyEntryExpanded by remember { mutableStateOf(!elevenLabsKeyConnected) }
    var showElevenLabsHelp by remember { mutableStateOf(false) }
    var cloudMode by remember { mutableStateOf(cloudPrefs.getBoolean("enabled", false)) }
    var cloudStatus by remember { mutableStateOf(if (elevenLabsKeyConnected) "Личный ElevenLabs подключён" else "Подключите личный ключ ElevenLabs") }
    var cloudBusy by remember { mutableStateOf(false) }
    var accountBusy by remember { mutableStateOf(false) }
    var accountRegisterMode by remember { mutableStateOf(false) }
    var accountSettingsLoaded by remember { mutableStateOf(false) }
    var previousTab by remember { mutableIntStateOf(0) }
    var accountStatus by remember { mutableStateOf(if (cloudToken.isNotBlank()) "Аккаунт AURI подключён" else "Войдите или создайте аккаунт AURI") }

    var cloudPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var ttsReady by remember { mutableStateOf(false) }
    var ttsStatus by remember { mutableStateOf("Запуск системной озвучки…") }
    val ttsPrefs = remember { context.getSharedPreferences("auri_tts", android.content.Context.MODE_PRIVATE) }
    var speechRate by remember { mutableFloatStateOf(ttsPrefs.getFloat("speech_rate", 1.15f).coerceIn(0.5f, 2.0f)) }
    var speechPitch by remember { mutableFloatStateOf(ttsPrefs.getFloat("speech_pitch", 1.0f).coerceIn(0.5f, 2.0f)) }
    var speechVolume by remember { mutableFloatStateOf(ttsPrefs.getFloat("speech_volume", 1.0f).coerceIn(0.1f, 1.0f)) }
    var availableVoices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var selectedVoiceName by remember { mutableStateOf(ttsPrefs.getString("voice_name", "") ?: "") }
    var maleVoiceName by remember { mutableStateOf(ttsPrefs.getString("male_voice_name", "") ?: "") }
    var femaleVoiceName by remember { mutableStateOf(ttsPrefs.getString("female_voice_name", "") ?: "") }
    var maleSpeakerNames by remember { mutableStateOf(ttsPrefs.getString("male_speaker_names", "") ?: "") }
    var femaleSpeakerNames by remember { mutableStateOf(ttsPrefs.getString("female_speaker_names", "") ?: "") }
    var availableEngines by remember { mutableStateOf<List<TextToSpeech.EngineInfo>>(emptyList()) }
    var selectedEngine by remember { mutableStateOf(ttsPrefs.getString("engine_name", "") ?: "") }
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    var engineMenuExpanded by remember { mutableStateOf(false) }
    val latestSpeechRate by rememberUpdatedState(speechRate)
    val latestSpeechPitch by rememberUpdatedState(speechPitch)
    val latestSpeechVolume by rememberUpdatedState(speechVolume)
    val latestVoiceName by rememberUpdatedState(selectedVoiceName)
    val latestVoices by rememberUpdatedState(availableVoices)
    val latestMaleVoiceName by rememberUpdatedState(maleVoiceName)
    val latestFemaleVoiceName by rememberUpdatedState(femaleVoiceName)
    val latestMaleSpeakerNames by rememberUpdatedState(maleSpeakerNames)
    val latestFemaleSpeakerNames by rememberUpdatedState(femaleSpeakerNames)
    var ocrStatus by remember { mutableStateOf("Подготовка офлайн OCR…") }
    var ocrEngine by remember { mutableStateOf<TessBaseAPI?>(null) }
    var recognizedText by remember { mutableStateOf("Здесь появится распознанный текст") }
    val logPrefs = remember { context.getSharedPreferences("auri_history", android.content.Context.MODE_PRIVATE) }
    val logEntries = remember {
        mutableStateListOf<AuriLogEntry>().apply {
            try {
                val saved = org.json.JSONArray(logPrefs.getString("entries", "[]") ?: "[]")
                for (i in 0 until saved.length()) {
                    val item = saved.getJSONObject(i)
                    add(AuriLogEntry(item.optString("type"), item.optString("title"),
                        item.optString("details"), item.optLong("time")))
                }
            } catch (_: Exception) { }
        }
    }
    var historyFilter by remember { mutableStateOf("Озвучка") }
    fun addLog(type: String, title: String, details: String) {
        logEntries.add(0, AuriLogEntry(type, title, details, System.currentTimeMillis()))
        while (logEntries.size > 150) logEntries.removeAt(logEntries.lastIndex)
        val saved = org.json.JSONArray()
        logEntries.forEach { entry ->
            saved.put(org.json.JSONObject().put("type", entry.type).put("title", entry.title)
                .put("details", entry.details).put("time", entry.time))
        }
        logPrefs.edit().putString("entries", saved.toString()).apply()
    }
    var lastSpoken by remember { mutableStateOf("") }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var selectedTab by remember { mutableStateOf(0) }
    var advancedAudioSettingsExpanded by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf("Тест OCR") }
    val usbDevices by rememberUvcDevices()
    var selectedUsbDeviceId by remember { mutableStateOf<String?>(null) }
    var hdmiPreviewView by remember { mutableStateOf<TextureView?>(null) }
    val usbDevice = usbDevices.firstOrNull { it.deviceId.toString() == selectedUsbDeviceId } ?: usbDevices.firstOrNull()
    var testFrame by remember { mutableStateOf<Bitmap?>(null) }
    var testSpeaker by remember { mutableStateOf("Мужчина") }
    var running by remember { mutableStateOf(false) }
    var autoSubtitleMode by remember { mutableStateOf(false) }
    var areaLocked by remember { mutableStateOf(true) }
    var fullFrameMode by remember { mutableStateOf(false) }
    val autoSubtitleArea = SubtitleArea(0.08f, 0.62f, 0.92f, 0.97f)
    var area by remember { mutableStateOf(SubtitleArea(0.06f, 0.68f, 0.94f, 0.94f)) }
    fun moveArea(dx: Float, dy: Float) {
        val a = area
        val w = a.right - a.left
        val h = a.bottom - a.top
        val l = (a.left + dx).coerceIn(0f, 1f - w)
        val t = (a.top + dy).coerceIn(0f, 1f - h)
        area = SubtitleArea(l, t, l + w, t + h)
        autoSubtitleMode = false
    }
    fun resizeArea(dw: Float, dh: Float) {
        val a = area
        val cx = (a.left + a.right) / 2f
        val cy = (a.top + a.bottom) / 2f
        val w = (a.right - a.left + dw).coerceIn(0.08f, 0.98f)
        val h = (a.bottom - a.top + dh).coerceIn(0.05f, 0.98f)
        val l = (cx - w / 2f).coerceIn(0f, 1f - w)
        val t = (cy - h / 2f).coerceIn(0f, 1f - h)
        area = SubtitleArea(l, t, l + w, t + h)
        autoSubtitleMode = false
    }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        if (!granted) running = false
    }

    DisposableEffect(context, selectedEngine) {
        ttsReady = false
        ttsStatus = "Запуск синтезатора речи…"
        lateinit var engine: TextToSpeech
        val requestedEngine = selectedEngine.takeIf { it.isNotBlank() }
        engine = TextToSpeech(context, { result ->
            if (result == TextToSpeech.SUCCESS) {
                val language = engineLanguage(engine)
                val russianVoices = try {
                    engine.voices?.filter { it.locale.language.equals("ru", ignoreCase = true) }
                        ?.sortedBy { it.name.lowercase(Locale.ROOT) } ?: emptyList()
                } catch (_: Exception) { emptyList() }
                availableEngines = try { engine.engines ?: emptyList() } catch (_: Exception) { emptyList() }
                availableVoices = russianVoices
                val savedVoiceExists = russianVoices.any { it.name == selectedVoiceName }
                val chosen = if (savedVoiceExists) selectedVoiceName
                    else russianVoices.firstOrNull { it.isNetworkConnectionRequired.not() }?.name
                        ?: russianVoices.firstOrNull()?.name.orEmpty()
                selectedVoiceName = chosen
                if (chosen.isNotBlank()) ttsPrefs.edit().putString("voice_name", chosen).apply()
                ttsReady = language >= TextToSpeech.LANG_AVAILABLE && russianVoices.isNotEmpty()
                ttsStatus = when {
                    ttsReady -> "Готово · доступно русских голосов: ${russianVoices.size}"
                    language < TextToSpeech.LANG_AVAILABLE -> "Русский язык не поддерживается этим движком"
                    else -> "В движке не найден русский голос"
                }
            } else {
                ttsReady = false
                ttsStatus = "Не удалось запустить выбранный TTS-движок"
            }
        }, requestedEngine)
        tts = engine
        onDispose {
            engine.stop()
            engine.shutdown()
            if (tts === engine) tts = null
            ttsReady = false
        }
    }

    LaunchedEffect(context) {
        val result = withContext(Dispatchers.IO) {
            try {
                val root = File(context.filesDir, "tesseract")
                val data = File(root, "tessdata")
                data.mkdirs()
                listOf("eng", "rus").forEach { language ->
                    val model = File(data, "$language.traineddata")
                    if (!model.exists() || model.length() < 1_000_000L) {
                        context.assets.open("tessdata/$language.traineddata").use { input ->
                            model.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
                val api = TessBaseAPI()
                if (api.init(root.absolutePath, "eng+rus")) {
                    api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)
                    api
                } else null
            } catch (_: Exception) { null }
        }
        ocrEngine = result
        ocrStatus = if (result != null) "Офлайн распознавание готово" else "Не удалось запустить OCR"
    }

    val latestOcrEngine by rememberUpdatedState(ocrEngine)
    DisposableEffect(Unit) {
        onDispose {
            latestOcrEngine?.let { engine ->
                synchronized(engine) { engine.recycle() }
            }
        }
    }

    var pendingSpeechText by remember { mutableStateOf("") }
    var pendingSpeechCount by remember { mutableIntStateOf(0) }

    fun speakText(text: String, utteranceId: String, voiceOverride: String? = null, speakerOverride: String? = null) {
        addLog("Озвучка", text, if (cloudMode) "ElevenLabs • запрос отправлен" else "Локальный голос • запрос отправлен")
        if (cloudMode) {
            cloudScope.launch {
                try {
                    val userApiKey = com.falconi.auri.speech.AuriCloudTts.getSavedApiKey(context)
                        ?: throw IllegalStateException("Сначала подключите свой ключ ElevenLabs")
                    val bytes = com.falconi.auri.speech.AuriCloudTts.synthesize(
                        userApiKey, text, speakerOverride ?: "male"
                    )
                    val audioFile = withContext(Dispatchers.IO) {
                        File(context.cacheDir, "auri_cloud_audio.mp3").apply { writeBytes(bytes) }
                    }
                    withContext(Dispatchers.Main) {
                        cloudPlayer?.release()
                        cloudPlayer = MediaPlayer().apply {
                            setDataSource(audioFile.absolutePath)
                            setOnCompletionListener { player ->
                                player.release()
                                audioFile.delete()
                                if (cloudPlayer === player) cloudPlayer = null
                            }
                            setOnErrorListener { player, _, _ ->
                                player.release()
                                audioFile.delete()
                                if (cloudPlayer === player) cloudPlayer = null
                                cloudStatus = "Ошибка воспроизведения аудио"
                                addLog("Ошибка", "Воспроизведение аудио", "MediaPlayer сообщил об ошибке воспроизведения")
                                true
                            }
                            prepare()
                            start()
                        }
                        cloudStatus = "Нейросетевая озвучка работает"
                    }
                } catch (error: Exception) {
                    withContext(Dispatchers.Main) {
                        cloudStatus = "Ошибка ElevenLabs: ${error.message ?: "нет ответа"} · включён локальный голос"
                        addLog("Ошибка", "ElevenLabs", "${error.javaClass.simpleName}: ${error.message ?: "нет ответа"}\\nТекст: $text")
                        val engine = tts
                        if (engine != null) {
                            com.falconi.auri.speech.LocalTtsEngine(
                                engine = engine,
                                voices = { latestVoices },
                                defaultVoiceName = { latestVoiceName },
                                ready = { ttsReady },
                                currentStatus = { ttsStatus },
                                onError = { message -> ttsStatus = message; addLog("Ошибка", "Локальная озвучка", message) }
                            ).speak(com.falconi.auri.speech.SpeechRequest(
                                text = text, voiceId = voiceOverride, rate = latestSpeechRate,
                                pitch = latestSpeechPitch, volume = latestSpeechVolume, requestId = utteranceId
                            ))
                        }
                    }
                }
            }
            return
        }
        val engine = tts ?: return
        val localSpeech = com.falconi.auri.speech.LocalTtsEngine(
            engine = engine,
            voices = { latestVoices },
            defaultVoiceName = { latestVoiceName },
            ready = { ttsReady },
            currentStatus = { ttsStatus },
            onError = { message -> ttsStatus = message; addLog("Ошибка", "Локальная озвучка", message) }
        )
        localSpeech.speak(
            com.falconi.auri.speech.SpeechRequest(
                text = text,
                voiceId = voiceOverride,
                rate = latestSpeechRate,
                pitch = latestSpeechPitch,
                volume = latestSpeechVolume,
                requestId = utteranceId
            )
        )
    }

    fun onRecognized(text: String) {
        val parsed = parseSpeakerSubtitle(
            text,
            latestMaleSpeakerNames.split(Regex("[,;\\n]")).map { it.trim() }.filter { it.isNotBlank() },
            latestFemaleSpeakerNames.split(Regex("[,;\\n]")).map { it.trim() }.filter { it.isNotBlank() }
        )
        val clean = cleanOcrText(parsed.text)
        if (clean.isNotBlank()) {
            if (clean == lastSpoken) {
                pendingSpeechText = ""
                pendingSpeechCount = 0
            } else if (clean == pendingSpeechText) {
                pendingSpeechCount++
            } else {
                pendingSpeechText = clean
                pendingSpeechCount = 1
            }
            // Display and speak only after the same plausible subtitle is seen twice.
            if (pendingSpeechCount >= 2) recognizedText = clean
            if ((ttsReady || (cloudMode && elevenLabsKeyConnected)) && clean != lastSpoken && pendingSpeechCount >= 2) {
                lastSpoken = clean
                pendingSpeechText = ""
                pendingSpeechCount = 0
                val voiceForSpeaker = when (parsed.speaker) {
                    "male" -> latestMaleVoiceName
                    "female" -> latestFemaleVoiceName
                    else -> latestVoiceName
                }.takeIf { it.isNotBlank() }
                speakText(clean, "auri_subtitle", voiceForSpeaker, parsed.speaker)
            }
        }
    }


    LaunchedEffect(selectedTab, source, running, ocrEngine) {
        if (selectedTab == 0 && source == "Тест OCR" && running && ocrEngine != null) {
            val dialogue = listOf(
                "Мужчина" to "Куда ты идёшь? Нам нужно поговорить.",
                "Женщина" to "Я же сказала, что не вернусь.",
                "Мужчина" to "Ты не понимаешь, что сейчас происходит.",
                "Женщина" to "Тогда объясни мне. Прямо сейчас.",
                "Мужчина" to "У нас нет времени. Они уже здесь.",
                "Женщина" to "Хорошо. Я слушаю. Каков план?"
            )
            var index = 0
            while (true) {
                val (speaker, line) = dialogue[index % dialogue.size]
                val frame = withContext(Dispatchers.Default) { makeTestSubtitleBitmap(line) }
                testFrame = frame
                testSpeaker = speaker
                val recognized = withContext(Dispatchers.Default) {
                    val activeArea = if (fullFrameMode) SubtitleArea(0f, 0f, 1f, 1f) else area
                    val l = (frame.width * activeArea.left).toInt().coerceIn(0, frame.width - 1)
                    val t = (frame.height * activeArea.top).toInt().coerceIn(0, frame.height - 1)
                    val rr = (frame.width * activeArea.right).toInt().coerceIn(l + 1, frame.width)
                    val bb = (frame.height * activeArea.bottom).toInt().coerceIn(t + 1, frame.height)
                    val crop = Bitmap.createBitmap(frame, l, t, rr - l, bb - t)
                    try {
                        ocrEngine?.let { engine ->
                            synchronized(engine) {
                                engine.setImage(crop)
                                val text = engine.utF8Text ?: ""
                                val confidence = engine.meanConfidence()
                                engine.clear()
                                if (confidence >= 45) text else ""
                            }
                        }.orEmpty()
                    } finally {
                        if (crop !== frame && !crop.isRecycled) crop.recycle()
                    }
                }
                if (recognized.isNotBlank()) {
                    onRecognized(recognized)
                    onRecognized(recognized)
                } else {
                    recognizedText = "Тест OCR: текст не распознан"
                    addLog("Ошибка", "Тест OCR", "Демо-субтитр не распознан Tesseract")
                }
                index++
                delay(3200L)
            }
        }
    }
    LaunchedEffect(selectedTab, source, running, ocrEngine, hdmiPreviewView, autoSubtitleMode) {
        if (selectedTab != 0 || source != "HDMI" || !running || ocrEngine == null || hdmiPreviewView == null) return@LaunchedEffect
        val engine = ocrEngine ?: return@LaunchedEffect
        val preview = hdmiPreviewView ?: return@LaunchedEffect
        ocrStatus = "HDMI подключён • распознаю субтитры"
        while (true) {
            var frame: Bitmap? = null
            var crop: Bitmap? = null
            try {
                frame = preview.getBitmap(960, 540)
                if (frame != null) {
                    val activeArea = if (autoSubtitleMode) autoSubtitleArea else area
                    val left = (activeArea.left * frame.width).toInt().coerceIn(0, frame.width - 1)
                    val top = (activeArea.top * frame.height).toInt().coerceIn(0, frame.height - 1)
                    val right = (activeArea.right * frame.width).toInt().coerceIn(left + 1, frame.width)
                    val bottom = (activeArea.bottom * frame.height).toInt().coerceIn(top + 1, frame.height)
                    val frameCrop = Bitmap.createBitmap(frame, left, top, right - left, bottom - top)
                    crop = frameCrop
                    val recognized = withContext(Dispatchers.Default) {
                        val prepared = prepareOcrBitmap(frameCrop)
                        try {
                            synchronized(engine) {
                                engine.setImage(prepared)
                                val text = engine.utF8Text ?: ""
                                val confidence = engine.meanConfidence()
                                engine.clear()
                                if (confidence >= 45) text else ""
                            }
                        } finally {
                            if (!prepared.isRecycled) prepared.recycle()
                        }
                    }
                    onRecognized(recognized)
                }
            } catch (_: Exception) {
                // Ignore transient USB frame drops; the next frame may be valid.
            } finally {
                if (crop != null && crop !== frame && !crop.isRecycled) crop.recycle()
                if (frame != null && !frame.isRecycled) frame.recycle()
            }
            delay(600L)
        }
    }

    LaunchedEffect(cloudToken) {
        if (cloudToken.isBlank()) {
            accountSettingsLoaded = false
        } else {
            try {
                val remote = com.falconi.auri.speech.AuriCloudTts.loadSettings(cloudToken)
                if (remote.length() > 0) {
                    val editor = ttsPrefs.edit()
                    val keys = remote.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        when (val value = remote.get(key)) {
                            is String -> editor.putString(key, value)
                            is Boolean -> editor.putBoolean(key, value)
                            is Int -> editor.putInt(key, value)
                            is Long -> editor.putLong(key, value)
                            is Double -> editor.putFloat(key, value.toFloat())
                        }
                    }
                    editor.apply()
                    cloudMode = remote.optBoolean("cloud_enabled", cloudMode)
                    cloudPrefs.edit().putBoolean("enabled", cloudMode).apply()
                    speechRate = remote.optDouble("speech_rate", speechRate.toDouble()).toFloat()
                    speechPitch = remote.optDouble("speech_pitch", speechPitch.toDouble()).toFloat()
                    speechVolume = remote.optDouble("speech_volume", speechVolume.toDouble()).toFloat()
                    selectedVoiceName = remote.optString("voice_name", selectedVoiceName)
                    maleVoiceName = remote.optString("male_voice_name", maleVoiceName)
                    femaleVoiceName = remote.optString("female_voice_name", femaleVoiceName)
                    maleSpeakerNames = remote.optString("male_speaker_names", maleSpeakerNames)
                    femaleSpeakerNames = remote.optString("female_speaker_names", femaleSpeakerNames)
                    selectedEngine = remote.optString("engine_name", selectedEngine)
                    accountStatus = "Настройки синхронизированы"
                } else {
                    val snapshot = org.json.JSONObject()
                    ttsPrefs.all.forEach { (key, value) ->
                        when (value) {
                            is String -> snapshot.put(key, value)
                            is Boolean -> snapshot.put(key, value)
                            is Int -> snapshot.put(key, value)
                            is Long -> snapshot.put(key, value)
                            is Float -> snapshot.put(key, value.toDouble())
                        }
                    }
                    snapshot.put("cloud_enabled", cloudMode)
                    com.falconi.auri.speech.AuriCloudTts.saveSettings(cloudToken, snapshot)
                    accountStatus = "Аккаунт подключён"
                }
            } catch (e: Exception) {
                accountStatus = e.message ?: "Не удалось синхронизировать настройки"
            } finally {
                accountSettingsLoaded = true
            }
        }
    }

    LaunchedEffect(selectedTab, accountSettingsLoaded, cloudToken) {
        if (previousTab == 1 && selectedTab != 1 && accountSettingsLoaded && cloudToken.isNotBlank()) {
            try {
                val snapshot = org.json.JSONObject()
                ttsPrefs.all.forEach { (key, value) ->
                    when (value) {
                        is String -> snapshot.put(key, value)
                        is Boolean -> snapshot.put(key, value)
                        is Int -> snapshot.put(key, value)
                        is Long -> snapshot.put(key, value)
                        is Float -> snapshot.put(key, value.toDouble())
                    }
                }
                snapshot.put("cloud_enabled", cloudMode)
                com.falconi.auri.speech.AuriCloudTts.saveSettings(cloudToken, snapshot)
                accountStatus = "Настройки сохранены"
            } catch (e: Exception) {
                accountStatus = e.message ?: "Не удалось сохранить настройки"
            }
        }
        previousTab = selectedTab
    }

    val blue = Color(0xFF3478E8)
    val ink = Color(0xFF1F2A3D)
    val muted = Color(0xFF748096)
    val glass = Color(0xEFFFFFFF)
    MaterialTheme(colorScheme = lightColorScheme(primary = blue)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFFF3F6FC)) {
            Column(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFFF5F7FB), Color(0xFFEAF1FA), Color(0xFFF7F9FC))))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                if (showElevenLabsHelp) {
                    AlertDialog(
                        onDismissRequest = { showElevenLabsHelp = false },
                        title = { Text("Как подключить ElevenLabs") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("1. Войдите или создайте аккаунт ElevenLabs")
                                Text("2. Откройте раздел API Keys и нажмите Create Key")
                                Text("3. В поле Name напишите AURI")
                                Text("4. В разрешениях включите Text to Speech и User")
                                Text("5. Нажмите Create Key и сразу скопируйте ключ")
                                Text("6. Вернитесь в AURI, вставьте ключ и нажмите «Подключить»")
                                Text("Остальные разрешения можно не включать. Ключ показывается полностью только один раз.")
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showElevenLabsHelp = false
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://elevenlabs.io/app/settings/api-keys")))
                            }) { Text("Открыть страницу ключей") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showElevenLabsHelp = false }) { Text("Закрыть") }
                        }
                    )
                }
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(42.dp))
                    Spacer(Modifier.weight(1f))
                    Text("AURI", fontSize = 29.sp, fontWeight = FontWeight.Light, letterSpacing = 5.sp, color = Color(0xFF52647D))
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(42.dp).clip(CircleShape).background(glass)
                        .border(1.dp, Color.White.copy(alpha = 0.8f), CircleShape)
                        .clickable { selectedTab = 3 }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Настройки", tint = ink, modifier = Modifier.size(25.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (selectedTab == 0) {
                    Column(
                        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    ) {
                    UpdateControl(showDetails = false)
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(365.dp).clip(RoundedCornerShape(27.dp)).background(Brush.verticalGradient(listOf(Color(0xFF17263D), Color(0xFF263A58))))) {
                        when (source) {
                            "Тест OCR" -> {
                                testFrame?.let { frame ->
                                    Image(bitmap = frame.asImageBitmap(), contentDescription = "Тестовые субтитры", modifier = Modifier.fillMaxSize())
                                } ?: ModePlaceholder(
                                    title = "Тестовый режим",
                                    description = "Проверка распознавания и озвучивания текста"
                                )
                            }
                            "Камера" -> {
                                if (cameraGranted && running && ocrEngine != null) {
                                    CameraPreview(Modifier.fillMaxSize(), ocrEngine!!, area, fullFrameMode, autoSubtitleMode, ::onRecognized)
                                } else if (!cameraGranted) {
                                    ModePlaceholder("Доступ к камере", "Разреши AURI использовать камеру")
                                } else if (ocrEngine == null) {
                                    ModePlaceholder("Загрузка распознавания", "Подготавливается OCR-модель")
                                } else {
                                    ModePlaceholder("Режим камеры", "Наведи камеру на экран с субтитрами")
                                }
                            }
                            "HDMI" -> {
                                if (usbDevice == null) {
                                    Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("Режим HDMI", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                                        Text("Подключи USB-карту захвата через OTG, чтобы передавать изображение с игрового устройства", color = Color(0xFFCCD5E8), fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
                                    }
                                } else {
                                    val usbPermission = rememberUsbPermission(usbDevice)
                                    if (!usbPermission.granted) {
                                        Button(onClick = usbPermission.request, modifier = Modifier.align(Alignment.Center)) { Text("Разрешить доступ к HDMI-карте") }
                                    } else {
                                        when (val usbCamera = rememberUvcCamera(usbDevice)) {
                                            UvcCameraState.Opening -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                                            is UvcCameraState.Failed -> Text("Ошибка UVC: \${usbCamera.message}", Modifier.align(Alignment.Center), color = Color.White)
                                            is UvcCameraState.Ready -> {
                                                if (usbCamera.modes.isEmpty()) {
                                                    Text("Нет поддерживаемых видеорежимов", Modifier.align(Alignment.Center), color = Color.White)
                                                } else UvcCameraPreview(
                                                    camera = usbCamera.camera, modifier = Modifier.fillMaxSize(),
                                                    requestedMode = usbCamera.modes.first(),
                                                    onError = { _, error -> ocrStatus = "Ошибка HDMI: \${error.message ?: error.javaClass.simpleName}" },
                                                    onTextureViewCreated = { view -> hdmiPreviewView = view }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Row(Modifier.align(Alignment.TopStart).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(Icons.Outlined.Fullscreen to (if (fullFrameMode) "Область\nэкрана" else "Во весь\nэкран"), Icons.Outlined.CropFree to "Сбросить\nобласть", Icons.Outlined.Tune to (if (areaLocked) "Изменить\nрамку" else "Закрепить\nрамку"), Icons.Outlined.AutoAwesome to "Авто\nопределение").forEachIndexed { index, item ->
                                val autoSelected = (index == 3 && autoSubtitleMode) || (index == 0 && fullFrameMode) || (index == 2 && !areaLocked)
                                Column(
                                    Modifier.width(when (index) { 2 -> 86.dp; 3 -> 76.dp; else -> 61.dp }).height(54.dp)
                                        .clip(RoundedCornerShape(15.dp))
                                        .background(if (autoSelected) Color(0xFF3978F6).copy(alpha = 0.92f) else Color(0x992A344B))
                                        .then(if (autoSelected) Modifier.border(1.5.dp, Color(0xFFBBD1FF), RoundedCornerShape(15.dp)) else Modifier)
                                        .clickable {
                                            when (index) {
                                                0 -> { fullFrameMode = !fullFrameMode; if (fullFrameMode) autoSubtitleMode = false }
                                                1 -> { autoSubtitleMode = false; fullFrameMode = false; areaLocked = true; area = SubtitleArea(0.06f, 0.68f, 0.94f, 0.94f) }
                                                2 -> { areaLocked = !areaLocked; autoSubtitleMode = false; fullFrameMode = false }
                                                3 -> {
                                                    if (autoSubtitleMode) {
                                                        autoSubtitleMode = false
                                                        areaLocked = false
                                                    } else {
                                                        autoSubtitleMode = true
                                                        fullFrameMode = false
                                                        areaLocked = true
                                                        area = autoSubtitleArea
                                                    }
                                                }
                                            }
                                        }.padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(item.first, contentDescription = item.second.replace("\n", " "), tint = if (autoSelected) Color.White else Color.White.copy(alpha = 0.92f), modifier = Modifier.size(if (index == 3) 20.dp else 21.dp))
                                    Text(item.second, color = Color.White, fontSize = when (index) { 2 -> 8.5.sp; 3 -> 9.5.sp; else -> 10.sp }, lineHeight = 11.sp, letterSpacing = (-0.15).sp, textAlign = TextAlign.Center, maxLines = 2, fontWeight = if (autoSelected) FontWeight.Bold else FontWeight.Normal)
                                }
                            }
                        }
                        if (source in setOf("Камера", "HDMI", "Тест OCR") && running && !fullFrameMode && !autoSubtitleMode) {
                            AreaSelector(area, { area = it; autoSubtitleMode = false }, areaLocked, Modifier.fillMaxSize())
                        }
                        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(13.dp))
                            .background(Color(0xD91B2030)).border(2.dp, Color(0xFF4387FF), RoundedCornerShape(13.dp))
                            .padding(horizontal = 12.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (autoSubtitleMode) "Автоопределение включено · нижняя зона экрана" else recognizedText.takeIf { it.isNotBlank() } ?: "Здесь появятся субтитры", color = Color.White, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 3)
                        }
                    }
                    if (source in setOf("Камера", "HDMI", "Тест OCR") && !areaLocked) {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.White).border(1.dp, Color(0xFFE1E8F2), RoundedCornerShape(20.dp)).padding(12.dp)) {
                            Text("Настройка области субтитров", color=ink, fontWeight=FontWeight.SemiBold, fontSize=13.sp)
                            Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f), horizontalAlignment=Alignment.CenterHorizontally) {
                                    AreaControlButton("↑") { moveArea(0f,-0.02f) }
                                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                        AreaControlButton("←") { moveArea(-0.02f,0f) }
                                        AreaControlButton("•") { area=SubtitleArea(0.06f,0.68f,0.94f,0.94f); areaLocked=false; autoSubtitleMode=false; fullFrameMode=false }
                                        AreaControlButton("→") { moveArea(0.02f,0f) }
                                    }
                                    AreaControlButton("↓") { moveArea(0f,0.02f) }
                                }
                                Column(Modifier.weight(1.2f), verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                    Text("Ширина", color=muted, fontSize=10.sp)
                                    Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) { AreaControlButton("−") { resizeArea(-0.04f,0f) }; AreaControlButton("+") { resizeArea(0.04f,0f) } }
                                    Text("Высота", color=muted, fontSize=10.sp)
                                    Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) { AreaControlButton("−") { resizeArea(0f,-0.03f) }; AreaControlButton("+") { resizeArea(0f,0.03f) } }
                                }
                            }
                            Text(if (areaLocked) "Рамка закреплена" else "Перетаскивай рамку и её углы на экране", color=muted, fontSize=10.sp)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(glass)
                        .border(1.dp, Color.White, RoundedCornerShape(22.dp)).padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf("HDMI", "Камера", "Тест OCR").forEach { item ->
                            val active = source == item
                            Box(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(17.dp))
                                .background(if (active) Color(0xFFDCE7FF) else Color(0x66FFFFFF))
                                .border(if (active) 1.5.dp else 0.5.dp, if (active) Color(0xFF8EB3FF) else Color.White, RoundedCornerShape(17.dp))
                                .clickable { source = item; running = false },
                                contentAlignment = Alignment.Center) {
                                Icon(when (item) { "HDMI" -> Icons.Outlined.Tv; "Камера" -> Icons.Outlined.CameraAlt; else -> Icons.Outlined.Science }, contentDescription = item, modifier = Modifier.size(27.dp), tint = if (active) blue else ink)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth().height(94.dp).clip(RoundedCornerShape(23.dp))
                            .background(glass)
                            .border(1.dp, Color.White, RoundedCornerShape(23.dp))
                            .clickable {
                                if (running) {
                                    running = false
                                } else if (source == "Камера" && !cameraGranted) {
                                    cameraPermission.launch(Manifest.permission.CAMERA)
                                } else {
                                    running = true
                                }
                            }.padding(horizontal = 15.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(62.dp).clip(CircleShape).background(
                                if (running) Brush.linearGradient(listOf(Color(0xFFFF6868), Color(0xFFE51D35)))
                                else Brush.linearGradient(listOf(Color(0xFF5D91FF), Color(0xFF1758E8)))
                            ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (running) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                contentDescription = if (running) "Остановить захват" else "Начать захват",
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (running) "Остановить захват" else "Начать захват",
                                color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            Text(
                                if (running) "Идёт распознавание экрана…" else "Готов к распознаванию субтитров",
                                color = muted, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 2
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        AuriWaveform(running = running, modifier = Modifier.width(58.dp).height(44.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(if (!running) "Захват остановлен" else if (source == "Тест OCR") "Тестовый диалог воспроизводится" else if (source == "HDMI") "HDMI активен • распознавание субтитров" else "Камера активна • наведи её на субтитры",
                        modifier = Modifier.align(Alignment.CenterHorizontally), color = muted, fontSize = 11.sp)
                    }
                } else {
                    Column(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(25.dp)).background(glass)
                        .border(1.dp, Color.White, RoundedCornerShape(25.dp)).padding(18.dp).verticalScroll(rememberScrollState())) {
                        when (selectedTab) {
                            1 -> {
                                Text("Настройка озвучки", color = ink, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(6.dp))
                                Text("Сначала выберите, каким голосом озвучивать игровые субтитры", color = muted, fontSize = 12.sp)
                                Spacer(Modifier.height(16.dp))
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                                        .background(Color.White.copy(alpha = 0.88f))
                                        .border(1.dp, Color(0xFFE3EAF4), RoundedCornerShape(18.dp)).padding(14.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Outlined.CenterFocusStrong, contentDescription = null, tint = blue, modifier = Modifier.size(25.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text("РАСПОЗНАВАНИЕ СУБТИТРОВ", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            Text("Распознавание текста", color = ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    Spacer(Modifier.height(7.dp))
                                    Text("Считывает субтитры с изображения и превращает их в текст.", color = ink, fontSize = 12.sp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(ocrStatus, color = muted, fontSize = 11.sp)
                                    Spacer(Modifier.height(10.dp))
                                    Text("Другие движки распознавания — в будущих версиях", color = muted, fontSize = 11.sp)
                                }
                                Spacer(Modifier.height(12.dp))
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                                        .background(Color.White.copy(alpha = 0.88f))
                                        .border(1.dp, Color(0xFFE3EAF4), RoundedCornerShape(18.dp)).padding(14.dp)
                                ) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (!cloudMode) {
                                            Button(
                                                onClick = {
                                                    cloudMode = false
                                                    cloudPrefs.edit().putBoolean("enabled", false).apply()
                                                    cloudStatus = "Используется локальная озвучка Android"
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) { Text("Стандартная") }
                                        } else {
                                            OutlinedButton(
                                                onClick = {
                                                    cloudMode = false
                                                    cloudPrefs.edit().putBoolean("enabled", false).apply()
                                                    cloudStatus = "Используется локальная озвучка Android"
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) { Text("Стандартная") }
                                        }
                                        if (cloudMode) {
                                            Button(
                                                onClick = {
                                                    cloudMode = true
                                                    cloudPrefs.edit().putBoolean("enabled", true).apply()
                                                    cloudStatus = if (elevenLabsKeyConnected) "Используется ваш аккаунт ElevenLabs" else "Подключите свой API-ключ ElevenLabs"
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) { Text("ElevenLabs") }
                                        } else {
                                            OutlinedButton(
                                                onClick = {
                                                    cloudMode = true
                                                    cloudPrefs.edit().putBoolean("enabled", true).apply()
                                                    cloudStatus = if (elevenLabsKeyConnected) "Используется ваш аккаунт ElevenLabs" else "Подключите свой API-ключ ElevenLabs"
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) { Text("ElevenLabs") }
                                        }
                                    }
                                    if (!cloudMode) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Outlined.VolumeUp, contentDescription = null, tint = blue, modifier = Modifier.size(25.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text("ЛОКАЛЬНАЯ ОЗВУЧКА", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            Text("Голос телефона", color = ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    Spacer(Modifier.height(7.dp))
                                    Text("Произносит распознанные субтитры выбранным системным голосом.", color = ink, fontSize = 12.sp)
                                    Spacer(Modifier.height(6.dp))
                                    Text(ttsStatus, color = muted, fontSize = 11.sp)
                                    Spacer(Modifier.height(12.dp))
                                    }
                                    Divider(color = Color(0xFFDCE2F2))
                                    Spacer(Modifier.height(12.dp))
                                    if (cloudMode) {
                                    Text("ELEVENLABS", color = ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Нужны интернет, аккаунт AURI и личный API-ключ ElevenLabs.", color = muted, fontSize = 11.sp)
                                    Spacer(Modifier.height(8.dp))
                                    if (elevenLabsKeyConnected && !elevenLabsKeyEntryExpanded) {
                                            Text("Личный аккаунт ElevenLabs подключён", color = Color(0xFF16845B), fontSize = 12.sp)
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedButton(onClick = { elevenLabsKeyEntryExpanded = true }, modifier = Modifier.weight(1f)) { Text("Сменить ключ") }
                                                OutlinedButton(onClick = {
                                                    com.falconi.auri.speech.AuriCloudTts.clearSavedApiKey(context)
                                                    elevenLabsKeyConnected = false
                                                    elevenLabsKeyEntryExpanded = true
                                                    elevenLabsApiKey = ""
                                                    cloudStatus = "Ключ ElevenLabs отключён"
                                                }, modifier = Modifier.weight(1f)) { Text("Отключить") }
                                            }
                                            Button(
                                                onClick = { speakText("Проверка нейросетевого голоса AURI. Приятной игры!", "auri_cloud_test", speakerOverride = "male") },
                                                enabled = !cloudBusy,
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Text("Проверить голос ElevenLabs") }
                                        } else {
                                            Text("Нужен ваш аккаунт ElevenLabs и личный API-ключ. Озвучка расходует кредиты вашего аккаунта.", color = muted, fontSize = 11.sp)
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(onClick = { showElevenLabsHelp = true }, modifier = Modifier.weight(1f)) {
                                                    Text("Как получить ключ?")
                                                }
                                                TextButton(onClick = {
                                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://elevenlabs.io/app/settings/api-keys")))
                                                }, modifier = Modifier.weight(1f)) { Text("Создать ключ") }
                                            }
                                            OutlinedTextField(
                                                value = elevenLabsApiKey,
                                                onValueChange = { elevenLabsApiKey = it.trim() },
                                                modifier = Modifier.fillMaxWidth(),
                                                label = { Text("Личный API-ключ ElevenLabs") },
                                                singleLine = true,
                                                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation()
                                            )
                                            Text("Ключ хранится зашифрованно на телефоне и не сохраняется на сервере AURI.", color = muted, fontSize = 10.sp)
                                            Button(
                                                onClick = {
                                                    cloudScope.launch {
                                                        elevenLabsKeyBusy = true
                                                        cloudStatus = "Проверяем ключ ElevenLabs…"
                                                        try {
                                                            val account = com.falconi.auri.speech.AuriCloudTts.validateApiKey(elevenLabsApiKey)
                                                            com.falconi.auri.speech.AuriCloudTts.saveApiKey(context, elevenLabsApiKey)
                                                            elevenLabsKeyConnected = true
                                                            elevenLabsKeyEntryExpanded = false
                                                            elevenLabsApiKey = ""
                                                            cloudStatus = if (account.isNotBlank()) "ElevenLabs подключён: $account" else "ElevenLabs подключён"
                                                        } catch (error: Exception) {
                                                            cloudStatus = error.message ?: "Не удалось подключить ElevenLabs"
                                                        } finally { elevenLabsKeyBusy = false }
                                                    }
                                                },
                                                enabled = !elevenLabsKeyBusy && elevenLabsApiKey.length >= 20,
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Text(if (elevenLabsKeyBusy) "Проверка…" else "Подключить свой ElevenLabs") }
                                    }
                                    Text(cloudStatus, color = muted, fontSize = 11.sp)
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    if (!cloudMode) {
                                    Button(onClick = { speakText("Проверка озвучки AURI", "auri_test") },
                                        enabled = ttsReady, modifier = Modifier.fillMaxWidth()) { Text("Проверить русский голос") }
                                    Spacer(Modifier.height(14.dp))
                                    Divider(color = Color(0xFFDCE2F2))
                                    Spacer(Modifier.height(14.dp))
                                    TextButton(onClick = { advancedAudioSettingsExpanded = !advancedAudioSettingsExpanded }, modifier = Modifier.fillMaxWidth()) { Text(if (advancedAudioSettingsExpanded) "Скрыть дополнительные настройки" else "Настроить голоса и персонажей") }
                                    if (advancedAudioSettingsExpanded) {
                                    Text("ГОЛОСА ПЕРСОНАЖЕЙ", color = ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Добавь имена так, как они отображаются в начале субтитров. Можно несколько — через запятую.", color = muted, fontSize = 11.sp)
                                    Spacer(Modifier.height(8.dp))
                                    Text("МУЖСКИЕ ПЕРСОНАЖИ", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    OutlinedTextField(
                                        value = maleSpeakerNames,
                                        onValueChange = {
                                            maleSpeakerNames = it
                                            ttsPrefs.edit().putString("male_speaker_names", it).apply()
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = { Text("Например: Джейсон, Майкл") },
                                        minLines = 1,
                                        maxLines = 3,
                                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp)
                                    )
                                    Text("ЖЕНСКИЕ ПЕРСОНАЖИ", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    OutlinedTextField(
                                        value = femaleSpeakerNames,
                                        onValueChange = {
                                            femaleSpeakerNames = it
                                            ttsPrefs.edit().putString("female_speaker_names", it).apply()
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = { Text("Например: Люси, Сара") },
                                        minLines = 1,
                                        maxLines = 3,
                                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp)
                                    )
                                    Text("ГОЛОС ДЛЯ МУЖСКИХ ПЕРСОНАЖЕЙ", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    var maleVoiceMenu by remember { mutableStateOf(false) }
                                    Box {
                                        OutlinedButton(onClick = { maleVoiceMenu = true }, enabled = ttsReady, modifier = Modifier.fillMaxWidth()) {
                                            Text(availableVoices.firstOrNull { it.name == maleVoiceName }?.name ?: "Выбрать мужской голос", maxLines = 1)
                                        }
                                        DropdownMenu(expanded = maleVoiceMenu, onDismissRequest = { maleVoiceMenu = false }) {
                                            availableVoices.forEach { voice ->
                                                DropdownMenuItem(text = { Text(voice.name) }, onClick = {
                                                    maleVoiceName = voice.name
                                                    ttsPrefs.edit().putString("male_voice_name", voice.name).apply()
                                                    maleVoiceMenu = false
                                                })
                                            }
                                        }
                                    }
                                    Text("ГОЛОС ДЛЯ ЖЕНСКИХ ПЕРСОНАЖЕЙ", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    var femaleVoiceMenu by remember { mutableStateOf(false) }
                                    Box {
                                        OutlinedButton(onClick = { femaleVoiceMenu = true }, enabled = ttsReady, modifier = Modifier.fillMaxWidth()) {
                                            Text(availableVoices.firstOrNull { it.name == femaleVoiceName }?.name ?: "Выбрать женский голос", maxLines = 1)
                                        }
                                        DropdownMenu(expanded = femaleVoiceMenu, onDismissRequest = { femaleVoiceMenu = false }) {
                                            availableVoices.forEach { voice ->
                                                DropdownMenuItem(text = { Text(voice.name) }, onClick = {
                                                    femaleVoiceName = voice.name
                                                    ttsPrefs.edit().putString("female_voice_name", voice.name).apply()
                                                    femaleVoiceMenu = false
                                                })
                                            }
                                        }
                                    }
                                    Text("Если имя не найдено в списках, используется основной голос. Имя персонажа не озвучивается.", color = muted, fontSize = 11.sp)
                                    Spacer(Modifier.height(10.dp))
                                    Text("ДВИЖОК СИНТЕЗА", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    Box {
                                        OutlinedButton(onClick = { engineMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                            Text(availableEngines.firstOrNull { it.name == selectedEngine }?.label
                                                ?: if (selectedEngine.isBlank()) "Системный движок по умолчанию" else selectedEngine,
                                                maxLines = 1)
                                        }
                                        DropdownMenu(expanded = engineMenuExpanded, onDismissRequest = { engineMenuExpanded = false }) {
                                            DropdownMenuItem(
                                                text = { Text("Системный движок по умолчанию") },
                                                onClick = {
                                                    selectedEngine = ""
                                                    ttsPrefs.edit().remove("engine_name").apply()
                                                    engineMenuExpanded = false
                                                }
                                            )
                                            availableEngines.forEach { info ->
                                                DropdownMenuItem(
                                                    text = { Text(info.label) },
                                                    onClick = {
                                                        selectedEngine = info.name
                                                        ttsPrefs.edit().putString("engine_name", info.name).apply()
                                                        engineMenuExpanded = false
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text("РУССКИЙ ГОЛОС", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    Box {
                                        OutlinedButton(
                                            onClick = { voiceMenuExpanded = true },
                                            enabled = ttsReady && availableVoices.isNotEmpty(),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(availableVoices.firstOrNull { it.name == selectedVoiceName }?.let {
                                                "${it.name} · ${if (it.isNetworkConnectionRequired) "онлайн" else "офлайн"}"
                                            } ?: "Русские голоса не найдены", maxLines = 1)
                                        }
                                        DropdownMenu(expanded = voiceMenuExpanded, onDismissRequest = { voiceMenuExpanded = false }) {
                                            availableVoices.forEach { voice ->
                                                DropdownMenuItem(
                                                    text = {
                                                        Column {
                                                            Text(voice.name)
                                                            Text(if (voice.isNetworkConnectionRequired) "Требуется интернет" else "Работает офлайн",
                                                                color = muted, fontSize = 10.sp)
                                                        }
                                                    },
                                                    onClick = {
                                                        selectedVoiceName = voice.name
                                                        ttsPrefs.edit().putString("voice_name", voice.name).apply()
                                                        val result = try { tts?.setVoice(voice) ?: TextToSpeech.ERROR } catch (_: Exception) { TextToSpeech.ERROR }
                                                        ttsStatus = if (result == TextToSpeech.SUCCESS) "Выбран голос: ${voice.name}" else "Движок пока не применил этот голос"
                                                        voiceMenuExpanded = false
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Button(
                                        onClick = { speakText("Проверка выбранного русского голоса. Скорость, тон и громкость применены.", "auri_voice_preview") },
                                        enabled = ttsReady,
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("Прослушать выбранный голос") }
                                    Spacer(Modifier.height(8.dp))
                                    Text("Настройки автоматически сохраняются и применяются к каждой новой игровой фразе, а также к проверке голоса.", color = muted, fontSize = 11.sp)
                                    }

                                    }
                                }
                            }
                            2 -> {
                                Text("История", color = ink, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                                Text("Озвучка и технические ошибки AURI", color = muted, fontSize = 12.sp)
                                Spacer(Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = historyFilter == "Озвучка", onClick = { historyFilter = "Озвучка" }, label = { Text("Озвучка") })
                                    FilterChip(selected = historyFilter == "Ошибки", onClick = { historyFilter = "Ошибки" }, label = { Text("Ошибки") })
                                }
                                Spacer(Modifier.height(8.dp))
                                val visibleLogs = logEntries.filter { it.type == if (historyFilter == "Ошибки") "Ошибка" else "Озвучка" }
                                if (visibleLogs.isEmpty()) {
                                    Text(if (historyFilter == "Ошибки") "Ошибок пока нет" else "История озвучки пока пуста",
                                        color = muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 18.dp))
                                } else {
                                    visibleLogs.forEach { entry ->
                                        Column(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                                .background(Color.White).border(1.dp, Color(0xFFE3EAF4), RoundedCornerShape(16.dp))
                                                .padding(13.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(entry.time)),
                                                color = muted, fontSize = 10.sp)
                                            Text(entry.title, color = ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                            Text(entry.details, color = if (entry.type == "Ошибка") Color(0xFFB54747) else muted,
                                                fontSize = 11.sp, lineHeight = 16.sp)
                                            if (entry.type == "Ошибка") {
                                                TextButton(onClick = {
                                                    val report = "AURI — отчёт об ошибке\\nВремя: ${Date(entry.time)}\\nОшибка: ${entry.title}\\nПодробности: ${entry.details}\\nВерсия приложения:  ${BuildConfig.VERSION_NAME}"
                                                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                    clipboard.setPrimaryClip(ClipData.newPlainText("Отчёт AURI", report))
                                                }) { Text("Копировать отчёт") }
                                            }
                                        }
                                        Spacer(Modifier.height(8.dp))
                                    }
                                }
                            }
                            else -> {
                                Text("Аккаунт AURI", color = ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                                Text("Сохраняйте настройки и переносите их на другое устройство", color = muted, fontSize = 12.sp)
                                Spacer(Modifier.height(10.dp))
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                                        .background(Color.White).border(1.dp, Color(0xFFE3EAF4), RoundedCornerShape(20.dp))
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (cloudToken.isNotBlank()) {
                                        Text("Вы вошли как $cloudEmail", color = Color(0xFF16845B), fontSize = 13.sp)
                                        Text(accountStatus, color = muted, fontSize = 11.sp)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = {
                                                    cloudScope.launch {
                                                        accountBusy = true
                                                        try {
                                                            val snapshot = org.json.JSONObject()
                                                            ttsPrefs.all.forEach { (key, value) ->
                                                                when (value) {
                                                                    is String -> snapshot.put(key, value)
                                                                    is Boolean -> snapshot.put(key, value)
                                                                    is Int -> snapshot.put(key, value)
                                                                    is Long -> snapshot.put(key, value)
                                                                    is Float -> snapshot.put(key, value.toDouble())
                                                                }
                                                            }
                                                            snapshot.put("cloud_enabled", cloudMode)
                                                            com.falconi.auri.speech.AuriCloudTts.saveSettings(cloudToken, snapshot)
                                                            accountStatus = "Настройки сохранены"
                                                        } catch (e: Exception) {
                                                            accountStatus = e.message ?: "Не удалось сохранить настройки"
                                                        } finally { accountBusy = false }
                                                    }
                                                },
                                                enabled = !accountBusy,
                                                modifier = Modifier.weight(1f)
                                            ) { Text(if (accountBusy) "Сохранение…" else "Сохранить настройки") }
                                            OutlinedButton(
                                                onClick = {
                                                    cloudToken = ""
                                                    cloudEmail = ""
                                                    cloudPrefs.edit().remove("token").remove("email").apply()
                                                    accountStatus = "Вы вышли из аккаунта"
                                                }
                                            ) { Text("Выйти") }
                                        }
                                    } else {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilterChip(selected = !accountRegisterMode, onClick = { accountRegisterMode = false }, label = { Text("Войти") })
                                            FilterChip(selected = accountRegisterMode, onClick = { accountRegisterMode = true }, label = { Text("Регистрация") })
                                        }
                                        OutlinedTextField(
                                            value = cloudEmail,
                                            onValueChange = { cloudEmail = it.trim() },
                                            modifier = Modifier.fillMaxWidth(),
                                            label = { Text("Электронная почта") },
                                            singleLine = true
                                        )
                                        OutlinedTextField(
                                            value = cloudPassword,
                                            onValueChange = { cloudPassword = it },
                                            modifier = Modifier.fillMaxWidth(),
                                            label = { Text("Пароль (от 8 символов)") },
                                            singleLine = true,
                                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation()
                                        )
                                        Button(
                                            onClick = {
                                                cloudScope.launch {
                                                    accountBusy = true
                                                    accountStatus = "Подключаем аккаунт…"
                                                    try {
                                                        val result = com.falconi.auri.speech.AuriCloudTts.authenticate(cloudEmail, cloudPassword, accountRegisterMode)
                                                        cloudToken = result.token
                                                        cloudEmail = result.email
                                                        cloudPassword = ""
                                                        cloudPrefs.edit().putString("token", result.token).putString("email", result.email).apply()
                                                        accountSettingsLoaded = false
                                                        accountStatus = "Аккаунт подключён"
                                                    } catch (e: Exception) {
                                                        accountStatus = e.message ?: "Не удалось подключить аккаунт"
                                                        addLog("Ошибка", if (accountRegisterMode) "Регистрация аккаунта" else "Вход в аккаунт",
                                                            "${e.javaClass.simpleName}: ${e.message ?: "Нет подробностей"}\\nEmail: ${cloudEmail.trim()}\\nРежим: ${if (accountRegisterMode) "регистрация" else "вход"}")
                                                    } finally { accountBusy = false }
                                                }
                                            },
                                            enabled = !accountBusy && cloudEmail.contains("@") && cloudPassword.length >= 8,
                                            modifier = Modifier.fillMaxWidth()
                                        ) { Text(if (accountBusy) "Подключение…" else if (accountRegisterMode) "Создать аккаунт" else "Войти") }
                                        Text(accountStatus, color = muted, fontSize = 11.sp)
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                                Text("Настройки", color = ink, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                                Text("Состояние компонентов и обновление приложения", color = muted, fontSize = 12.sp)
                                Spacer(Modifier.height(14.dp))
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                                        .background(Color.White).border(1.dp, Color(0xFFE3EAF4), RoundedCornerShape(20.dp))
                                        .padding(15.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text("СОСТОЯНИЕ AURI", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Outlined.CenterFocusStrong, contentDescription = null, tint = blue)
                                        Spacer(Modifier.width(9.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text("Распознавание", color = ink, fontWeight = FontWeight.Medium)
                                            Text(ocrStatus, color = muted, fontSize = 11.sp)
                                        }
                                    }
                                    Divider(color = Color(0xFFE8EDF4))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Outlined.VolumeUp, contentDescription = null, tint = blue)
                                        Spacer(Modifier.width(9.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text("Озвучивание", color = ink, fontWeight = FontWeight.Medium)
                                            Text(ttsStatus, color = muted, fontSize = 11.sp)
                                        }
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                                        .background(Color.White).border(1.dp, Color(0xFFE3EAF4), RoundedCornerShape(20.dp))
                                        .padding(horizontal = 14.dp, vertical = 4.dp)
                                ) {
                                    UpdateControl(showDetails = true)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(22.dp))
                        .background(Color(0xF7FFFFFF)).border(1.dp, Color(0xFFE1E8F2), RoundedCornerShape(22.dp))
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(Icons.Outlined.CenterFocusStrong to "Захват", Icons.Outlined.VolumeUp to "Звук", Icons.Outlined.History to "История", Icons.Outlined.Settings to "Настройки").forEachIndexed { index, item ->
                        Column(Modifier.weight(1f).clickable { selectedTab = index }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(item.first, contentDescription = item.second, tint = if (selectedTab == index) blue else muted, modifier = Modifier.size(28.dp))
                            Text(item.second, color = if (selectedTab == index) blue else muted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}


/**
 * Upscale small subtitle crops and increase luminance contrast before OCR.
 * This keeps the fast offline model while making thin game subtitle glyphs easier to read.
 */
private fun prepareOcrBitmap(source: Bitmap): Bitmap {
    val targetWidth = 1200
    val scale = if (source.width in 1 until targetWidth) {
        (targetWidth.toFloat() / source.width.toFloat()).coerceAtMost(2f)
    } else 1f
    val width = (source.width * scale).toInt().coerceAtLeast(1)
    val height = (source.height * scale).toInt().coerceAtLeast(1)
    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(output)
    val offset = -57.375f
    val matrix = ColorMatrix(floatArrayOf(
        0.3190f, 0.4785f, 0.2025f, 0f, offset,
        0.3190f, 0.4785f, 0.2025f, 0f, offset,
        0.3190f, 0.4785f, 0.2025f, 0f, offset,
        0f, 0f, 0f, 1f, 0f
    ))
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(matrix)
    }
    canvas.drawBitmap(source, null, AndroidRect(0, 0, width, height), paint)
    return output
}

@Composable
private fun SingleThumbSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    activeColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier.fillMaxWidth().height(40.dp)
) {
    val latestValue by rememberUpdatedState(value)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val minValue = valueRange.start
    val maxValue = valueRange.endInclusive

    fun updateValue(x: Float, width: Float) {
        val thumbRadius = 7.dp.value
        val usable = (width - thumbRadius * 2f).coerceAtLeast(1f)
        val fraction = ((x - thumbRadius) / usable).coerceIn(0f, 1f)
        latestOnValueChange(minValue + (maxValue - minValue) * fraction)
    }

    Canvas(
        modifier = modifier
            .pointerInput(minValue, maxValue) {
                detectTapGestures { point -> updateValue(point.x, size.width.toFloat()) }
            }
            .pointerInput(minValue, maxValue) {
                detectDragGestures(
                    onDragStart = { point -> updateValue(point.x, size.width.toFloat()) },
                    onDrag = { change, _ ->
                        change.consume()
                        updateValue(change.position.x, size.width.toFloat())
                    }
                )
            }
    ) {
        val thumbRadius = 7.dp.toPx()
        val centerY = size.height / 2f
        val usableWidth = (size.width - thumbRadius * 2f).coerceAtLeast(1f)
        val fraction = ((latestValue - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
        val thumbX = thumbRadius + usableWidth * fraction
        val trackHeight = 4.dp.toPx()

        drawRoundRect(
            color = trackColor,
            topLeft = Offset(thumbRadius, centerY - trackHeight / 2f),
            size = androidx.compose.ui.geometry.Size(usableWidth, trackHeight),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeight / 2f)
        )
        drawRoundRect(
            color = activeColor,
            topLeft = Offset(thumbRadius, centerY - trackHeight / 2f),
            size = androidx.compose.ui.geometry.Size((thumbX - thumbRadius).coerceAtLeast(0f), trackHeight),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeight / 2f)
        )
        drawCircle(color = activeColor, radius = thumbRadius, center = Offset(thumbX, centerY))
    }
}

@Composable
private fun AreaSelector(area: SubtitleArea, onAreaChange: (SubtitleArea) -> Unit, locked: Boolean, modifier: Modifier = Modifier) {
    var mode by remember { mutableStateOf("move") }
    val liveArea by rememberUpdatedState(area)
    Canvas(modifier.pointerInput(locked) {
        if (!locked) detectDragGestures(
            onDragStart = { point ->
                val a = liveArea
                val l=a.left*size.width; val t=a.top*size.height; val r=a.right*size.width; val b=a.bottom*size.height
                val hit=30.dp.toPx()
                mode = when {
                    kotlin.math.abs(point.x-l)<hit && kotlin.math.abs(point.y-t)<hit -> "tl"
                    kotlin.math.abs(point.x-r)<hit && kotlin.math.abs(point.y-t)<hit -> "tr"
                    kotlin.math.abs(point.x-l)<hit && kotlin.math.abs(point.y-b)<hit -> "bl"
                    kotlin.math.abs(point.x-r)<hit && kotlin.math.abs(point.y-b)<hit -> "br"
                    point.x in l..r && point.y in t..b -> "move"
                    else -> "move"
                }
            },
            onDrag = { change, delta ->
                change.consume()
                val a=liveArea; val dx=delta.x/size.width.coerceAtLeast(1); val dy=delta.y/size.height.coerceAtLeast(1)
                val next = when(mode) {
                    "tl" -> SubtitleArea((a.left+dx).coerceIn(0f,a.right-0.08f),(a.top+dy).coerceIn(0f,a.bottom-0.05f),a.right,a.bottom)
                    "tr" -> SubtitleArea(a.left,(a.top+dy).coerceIn(0f,a.bottom-0.05f),(a.right+dx).coerceIn(a.left+0.08f,1f),a.bottom)
                    "bl" -> SubtitleArea((a.left+dx).coerceIn(0f,a.right-0.08f),a.top,a.right,(a.bottom+dy).coerceIn(a.top+0.05f,1f))
                    "br" -> SubtitleArea(a.left,a.top,(a.right+dx).coerceIn(a.left+0.08f,1f),(a.bottom+dy).coerceIn(a.top+0.05f,1f))
                    else -> { val w=a.right-a.left; val h=a.bottom-a.top; val x=(a.left+dx).coerceIn(0f,1f-w); val y=(a.top+dy).coerceIn(0f,1f-h); SubtitleArea(x,y,x+w,y+h) }
                }
                onAreaChange(next.normalized())
            }
        )
    }) {
        val l=area.left*size.width; val t=area.top*size.height; val r=area.right*size.width; val b=area.bottom*size.height
        val blue=Color(0xFF58A6FF)
        drawRect(blue, topLeft=Offset(l,t), size=androidx.compose.ui.geometry.Size(r-l,b-t), style=Stroke(width=3.dp.toPx()))
        if (!locked) listOf(Offset(l,t),Offset(r,t),Offset(l,b),Offset(r,b)).forEach { p ->
            drawCircle(Color.White, 9.dp.toPx(), p)
            drawCircle(blue, 5.dp.toPx(), p)
        }
    }
}

@Composable
private fun AreaControlButton(label: String, onClick: () -> Unit) {
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFF0F4FA)).border(1.dp, Color(0xFFDCE5F0), RoundedCornerShape(10.dp)).clickable(onClick=onClick), contentAlignment=Alignment.Center) {
        Text(label, color=Color(0xFF263A58), fontSize=19.sp, fontWeight=FontWeight.SemiBold)
    }
}

@Composable
private fun TestPreview() {
    Box(Modifier.fillMaxSize().background(Color(0xFF17243A)), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val step = 42.dp.toPx()
            var x = 0f
            while (x < size.width) {
                drawLine(Color(0xFF2B3B55), Offset(x, 0f), Offset(x, size.height), 1f)
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(Color(0xFF2B3B55), Offset(0f, y), Offset(size.width, y), 1f)
                y += step
            }
            drawRoundRect(Color(0xFF58A6FF), style = Stroke(width = 3.dp.toPx()), topLeft = Offset(size.width * .08f, size.height * .68f), size = androidx.compose.ui.geometry.Size(size.width * .84f, size.height * .22f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("AURI • TEST", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Spacer(Modifier.height(28.dp))
            Text("The quick brown fox jumps over the lazy dog", color = Color.White, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            Text("Тестовое изображение", color = Color(0xFF9DB8DD), fontSize = 12.sp)
        }
    }
}

@Composable
private fun ModePlaceholder(title: String, description: String) {
    Box(
        Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text(description, color = Color(0xFFCCD5E8), fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun CameraPreview(
    modifier: Modifier = Modifier,
    engine: TessBaseAPI,
    area: SubtitleArea,
    fullFrame: Boolean = false,
    autoDetect: Boolean = false,
    onText: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentArea by rememberUpdatedState(area)
    val currentAutoDetect by rememberUpdatedState(autoDetect)
    val currentOnText by rememberUpdatedState(onText)
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val lastRun = remember { AtomicLong(0L) }
    val cameraActive = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    val cameraProviderRef = remember { AtomicReference<ProcessCameraProvider?>(null) }

    DisposableEffect(lifecycleOwner) {
        onDispose {
            cameraActive.set(false)
            cameraProviderRef.getAndSet(null)?.unbindAll()
            analyzerExecutor.shutdownNow()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val view = PreviewView(ctx).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                try {
                    val provider = future.get()
                    cameraProviderRef.set(provider)
                    val preview = Preview.Builder()
                        .setTargetResolution(Size(960, 540))
                        .build()
                        .also { it.setSurfaceProvider(view.surfaceProvider) }

                    val analysis = ImageAnalysis.Builder()
                        .setTargetResolution(Size(640, 480))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    analysis.setAnalyzer(analyzerExecutor) { image ->
                        var bitmap: Bitmap? = null
                        var rotated: Bitmap? = null
                        var crop: Bitmap? = null
                        try {
                            val now = System.currentTimeMillis()
                            if (cameraActive.get() && now - lastRun.get() >= 900L) {
                                lastRun.set(now)
                                bitmap = image.toBitmapSafe()
                                if (bitmap != null) {
                                    rotated = if (image.imageInfo.rotationDegrees != 0) {
                                        Bitmap.createBitmap(
                                            bitmap!!, 0, 0, bitmap!!.width, bitmap!!.height,
                                            Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) },
                                            true
                                        )
                                    } else bitmap

                                    val frame = rotated!!
                                    val activeArea = if (currentAutoDetect) SubtitleArea(0.08f, 0.62f, 0.92f, 0.97f) else currentArea
                                    val l = if (fullFrame) 0 else (activeArea.left * frame.width).toInt().coerceIn(0, frame.width - 1)
                                    val t = if (fullFrame) 0 else (activeArea.top * frame.height).toInt().coerceIn(0, frame.height - 1)
                                    val r = if (fullFrame) frame.width else (activeArea.right * frame.width).toInt().coerceIn(l + 1, frame.width)
                                    val b = if (fullFrame) frame.height else (activeArea.bottom * frame.height).toInt().coerceIn(t + 1, frame.height)
                                    val cropFrame = Bitmap.createBitmap(frame, l, t, r - l, b - t)
                                    crop = cropFrame

                                    val prepared = prepareOcrBitmap(cropFrame)
                                    try {
                                        synchronized(engine) {
                                            if (cameraActive.get()) {
                                                engine.setImage(prepared)
                                                val text = engine.utF8Text ?: ""
                                                val confidence = engine.meanConfidence()
                                                engine.clear()
                                                if (confidence >= 45 && cleanOcrText(text).isNotBlank() && cameraActive.get()) {
                                                    ContextCompat.getMainExecutor(ctx).execute {
                                                        if (cameraActive.get()) currentOnText(text)
                                                    }
                                                }
                                            }
                                        }
                                    } finally {
                                        if (!prepared.isRecycled) prepared.recycle()
                                    }
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            if (crop != null && crop !== rotated && crop !== bitmap && !crop!!.isRecycled) crop!!.recycle()
                            if (rotated != null && rotated !== bitmap && !rotated!!.isRecycled) rotated!!.recycle()
                            if (bitmap != null && !bitmap!!.isRecycled) bitmap!!.recycle()
                            image.close()
                        }
                    }

                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (_: Exception) {
                    cameraProviderRef.getAndSet(null)?.unbindAll()
                }
            }, ContextCompat.getMainExecutor(ctx))
            view
        },
        update = { }
    )
}

@Composable
private fun AuriSettingsSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0.5f..2.0f
) {
    val minValue = valueRange.start
    val maxValue = valueRange.endInclusive
    val fraction = ((value - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
    val blue = Color(0xFF397DEB)
    val paleTrack = Color(0xFFDCE6F5)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .pointerInput(Unit) {
                detectTapGestures { point ->
                    val radius = 11.dp.toPx()
                    val usableWidth = (size.width - radius * 2f).coerceAtLeast(1f)
                    val fraction = ((point.x - radius) / usableWidth).coerceIn(0f, 1f)
                    onValueChange(minValue + fraction * (maxValue - minValue))
                }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val radius = 11.dp.toPx()
                    val usableWidth = (size.width - radius * 2f).coerceAtLeast(1f)
                    val fraction = ((change.position.x - radius) / usableWidth).coerceIn(0f, 1f)
                    onValueChange(minValue + fraction * (maxValue - minValue))
                }
            }
    ) {
        val centerY = size.height / 2f
        val trackHeight = 7.dp.toPx()
        val radius = 11.dp.toPx()
        val thumbX = radius + fraction * (size.width - radius * 2f)
        drawRoundRect(
            color = paleTrack,
            topLeft = Offset(radius, centerY - trackHeight / 2f),
            size = androidx.compose.ui.geometry.Size(size.width - radius * 2f, trackHeight),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeight / 2f)
        )
        drawRoundRect(
            brush = Brush.horizontalGradient(listOf(Color(0xFF65B8F4), blue, Color(0xFF756BE8))),
            topLeft = Offset(radius, centerY - trackHeight / 2f),
            size = androidx.compose.ui.geometry.Size((size.width - radius * 2f) * fraction, trackHeight),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeight / 2f)
        )
        for (tick in 0..6) {
            val x = radius + (size.width - radius * 2f) * tick / 6f
            drawCircle(
                color = if (tick / 6f <= fraction) Color.White.copy(alpha = 0.85f) else Color(0xFFB8C8DD),
                radius = 1.25.dp.toPx(),
                center = Offset(x, centerY)
            )
        }
        drawCircle(
            color = Color(0x22345A91),
            radius = radius + 3.dp.toPx(),
            center = Offset(thumbX, centerY + 1.dp.toPx())
        )
        drawCircle(color = Color.White, radius = radius, center = Offset(thumbX, centerY))
        drawCircle(
            color = blue,
            radius = radius - 2.dp.toPx(),
            center = Offset(thumbX, centerY),
            style = Stroke(width = 2.dp.toPx())
        )
        drawCircle(
            color = Color(0xFF756BE8),
            radius = 3.dp.toPx(),
            center = Offset(thumbX, centerY)
        )
    }
}

@Composable
private fun AuriWaveform(running: Boolean, modifier: Modifier = Modifier) {
    // One lightweight animation drives all bars; no microphone/audio analysis is used.
    val phase = remember { Animatable(0.12f) }
    LaunchedEffect(running) {
        if (running) {
            while (true) {
                phase.animateTo(1f, animationSpec = tween(durationMillis = 720, easing = LinearEasing))
                phase.snapTo(0f)
            }
        } else {
            phase.snapTo(0.12f)
        }
    }
    val barColors = listOf(
        Color(0xFF3BA6C8),
        Color(0xFF398CCB),
        Color(0xFF527BD8),
        Color(0xFF7768D9),
        Color(0xFF9A5DCE)
    )
    Canvas(modifier) {
        val count = 5
        val barWidth = size.width * 0.085f
        val gap = (size.width - barWidth * count) / (count + 1)
        val maxHeight = size.height * 0.9f
        for (index in 0 until count) {
            val wave = if (running) {
                (kotlin.math.sin(phase.value * 6.28318f + index * 0.92f) + 1f) / 2f
            } else {
                listOf(0.28f, 0.46f, 0.34f, 0.58f, 0.32f)[index]
            }
            val barHeight = maxHeight * (0.2f + wave * 0.8f)
            val x = gap * (index + 1) + barWidth * index
            drawRoundRect(
                color = barColors[index],
                topLeft = androidx.compose.ui.geometry.Offset(x, (size.height - barHeight) / 2f),
                size = androidx.compose.ui.geometry.Size(barWidth, barHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f)
            )
        }
    }
}

private fun makeTestSubtitleBitmap(text: String): Bitmap {
    val width = 1280
    val height = 300
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(android.graphics.Color.rgb(18, 25, 38))
    val panel = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(5, 8, 14)
        alpha = 235
    }
    canvas.drawRoundRect(36f, 36f, width - 36f, height - 36f, 24f, 24f, panel)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = 54f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        textAlign = android.graphics.Paint.Align.CENTER
    }
    val words = text.split(" ")
    val lines = mutableListOf<String>()
    var line = ""
    for (word in words) {
        val candidate = if (line.isEmpty()) word else "$line $word"
        if (paint.measureText(candidate) > width - 150 && line.isNotEmpty()) {
            lines.add(line)
            line = word
        } else line = candidate
    }
    if (line.isNotEmpty()) lines.add(line)
    val lineHeight = 70f
    val startY = height / 2f - (lines.size - 1) * lineHeight / 2f + 18f
    lines.forEachIndexed { index, value ->
        canvas.drawText(value, width / 2f, startY + index * lineHeight, paint)
    }
    return bitmap
}

private fun ImageProxy.toBitmapSafe(): Bitmap? {
    val image = image ?: return null
    if (image.format != ImageFormat.YUV_420_888) return null
    val y = planes[0]
    val u = planes[1]
    val v = planes[2]
    val width = image.width
    val height = image.height
    val nv21 = ByteArray(width * height * 3 / 2)
    var output = 0
    val yBuffer = y.buffer.duplicate()
    for (row in 0 until height) {
        val rowStart = row * y.rowStride
        for (col in 0 until width) nv21[output++] = yBuffer.get(rowStart + col * y.pixelStride)
    }
    val chromaHeight = height / 2
    val chromaWidth = width / 2
    val uBuffer = u.buffer.duplicate()
    val vBuffer = v.buffer.duplicate()
    for (row in 0 until chromaHeight) {
        for (col in 0 until chromaWidth) {
            nv21[output++] = vBuffer.get(row * v.rowStride + col * v.pixelStride)
            nv21[output++] = uBuffer.get(row * u.rowStride + col * u.pixelStride)
        }
    }
    val stream = ByteArrayOutputStream()
    YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(AndroidRect(0, 0, width, height), 90, stream)
    val bytes = stream.toByteArray()
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}
