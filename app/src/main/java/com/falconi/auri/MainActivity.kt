package com.falconi.auri

import android.os.Bundle
import android.speech.tts.TextToSpeech
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AuriApp() }
    }
}

private fun engineLanguage(engine: TextToSpeech?): Int = try { engine?.setLanguage(Locale("ru", "RU")) ?: TextToSpeech.LANG_MISSING_DATA } catch (_: Exception) { TextToSpeech.LANG_MISSING_DATA }

@Composable
private fun AuriApp() {
    val context = LocalContext.current
    var ttsReady by remember { mutableStateOf(false) }
    var ttsStatus by remember { mutableStateOf("Запуск системной озвучки…") }
    var ocrStatus by remember { mutableStateOf("Подготовка офлайн OCR…") }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }

    DisposableEffect(context) {
        val engine = TextToSpeech(context) { result ->
            if (result == TextToSpeech.SUCCESS) {
                val language = engineLanguage(tts)
                ttsReady = language >= TextToSpeech.LANG_AVAILABLE
                ttsStatus = if (ttsReady) "Русский системный голос готов" else "Русский голос не установлен на устройстве"
            } else {
                ttsReady = false
                ttsStatus = "Системная озвучка недоступна"
            }
        }
        tts = engine
        onDispose {
            engine.stop()
            engine.shutdown()
            tts = null
        }
    }

    LaunchedEffect(context) {
        ocrStatus = withContext(Dispatchers.IO) {
            try {
                val root = File(context.filesDir, "tesseract")
                val data = File(root, "tessdata")
                data.mkdirs()
                val model = File(data, "rus.traineddata")
                if (!model.exists() || model.length() < 1_000_000L) {
                    context.assets.open("tessdata/rus.traineddata").use { input ->
                        model.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                val api = TessBaseAPI()
                val ready = api.init(root.absolutePath, "rus")
                api.recycle()
                if (ready) "Русская OCR-модель загружена офлайн" else "Не удалось загрузить OCR-модель"
            } catch (error: Exception) {
                "Ошибка OCR: ${error.message ?: "неизвестная ошибка"}"
            }
        }
    }

    var selectedTab by remember { mutableStateOf(0) }
    var source by remember { mutableStateOf("HDMI") }
    var running by remember { mutableStateOf(false) }
    val blue = Color(0xFF3978F6)
    MaterialTheme(colorScheme = lightColorScheme(primary = blue)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFFF5F7FB)) {
            Column(Modifier.fillMaxSize().padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("AURI", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color(0xFF17243A))
                    Spacer(Modifier.weight(1f))
                    Text("LIVE SUBTITLE VOICE", fontSize = 10.sp, color = Color(0xFF718096))
                }
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Захват", "Звук", "История", "Настройки").forEachIndexed { index, label ->
                        FilterChip(selected = selectedTab == index, onClick = { selectedTab = index }, label = { Text(label) })
                    }
                }
                Spacer(Modifier.height(18.dp))
                when (selectedTab) {
                    0 -> {
                        Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFFE8EDF5), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Предпросмотр", color = Color(0xFF64748B), fontSize = 18.sp)
                                Spacer(Modifier.height(8.dp))
                                Text("Область субтитров настраивается здесь", color = Color(0xFF94A3B8), fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(ocrStatus, color = Color(0xFF64748B), fontSize = 12.sp)
                        Text(ttsStatus, color = Color(0xFF64748B), fontSize = 12.sp)
                        OutlinedButton(
                            onClick = { tts?.speak("Проверка озвучки AURI", TextToSpeech.QUEUE_FLUSH, null, "auri_test") },
                            enabled = ttsReady,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Проверить русский голос") }
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf("HDMI", "Камера", "Тест").forEach { item ->
                                FilterChip(selected = source == item, onClick = { source = item }, label = { Text(item) })
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = { running = !running }, modifier = Modifier.fillMaxWidth().height(58.dp), shape = RoundedCornerShape(18.dp), colors = ButtonDefaults.buttonColors(containerColor = if (running) Color(0xFFE34B55) else blue)) {
                            Text(if (running) "ОСТАНОВИТЬ ЗАХВАТ" else "НАЧАТЬ ЗАХВАТ", fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(if (running) "Захват включён  •  $source" else "Захват остановлен", modifier = Modifier.align(Alignment.CenterHorizontally), color = Color(0xFF718096), fontSize = 12.sp)
                    }
                    1 -> Text("Настройки озвучки появятся здесь", color = Color(0xFF64748B))
                    2 -> Text("История фраз появится здесь", color = Color(0xFF64748B))
                    else -> Text("Настройки приложения появятся здесь", color = Color(0xFF64748B))
                }
            }
        }
    }
}
