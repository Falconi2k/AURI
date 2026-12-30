package com.falconi.auri

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AuriApp() }
    }
}

private fun engineLanguage(engine: TextToSpeech?): Int =
    try { engine?.setLanguage(Locale("ru", "RU")) ?: TextToSpeech.LANG_MISSING_DATA }
    catch (_: Exception) { TextToSpeech.LANG_MISSING_DATA }

@Composable
private fun AuriApp() {
    val context = LocalContext.current
    var ttsReady by remember { mutableStateOf(false) }
    var ttsStatus by remember { mutableStateOf("Запуск системной озвучки…") }
    var ocrStatus by remember { mutableStateOf("Подготовка офлайн OCR…") }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var selectedTab by remember { mutableStateOf(0) }
    var source by remember { mutableStateOf("Тест") }
    var running by remember { mutableStateOf(false) }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        if (!granted) running = false
    }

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
                            when (source) {
                                "Тест" -> TestPreview()
                                "Камера" -> {
                                    if (cameraGranted) {
                                        if (running) CameraPreview(Modifier.fillMaxSize())
                                        else Text("Нажми «Начать захват»", color = Color(0xFF64748B))
                                    } else {
                                        Text("Для камеры нужно разрешение", color = Color(0xFF64748B))
                                    }
                                }
                                else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("HDMI / USB", color = Color(0xFF64748B), fontSize = 18.sp)
                                    Text("Подключи USB-карту захвата", color = Color(0xFF94A3B8), fontSize = 12.sp)
                                }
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
                                FilterChip(selected = source == item, onClick = { source = item; running = false }, label = { Text(item) })
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = {
                                if (source == "Камера" && !cameraGranted) cameraPermission.launch(Manifest.permission.CAMERA)
                                else running = !running
                            },
                            modifier = Modifier.fillMaxWidth().height(58.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = if (running) Color(0xFFE34B55) else blue)
                        ) {
                            Text(if (running) "ОСТАНОВИТЬ ЗАХВАТ" else "НАЧАТЬ ЗАХВАТ", fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            when {
                                running -> if (source == "Камера") "Камера активна" else "Тестовый просмотр активен"
                                else -> "Захват остановлен"
                            },
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                            color = Color(0xFF718096), fontSize = 12.sp
                        )
                    }
                    1 -> Text("Настройки озвучки появятся здесь", color = Color(0xFF64748B))
                    2 -> Text("История фраз появится здесь", color = Color(0xFF64748B))
                    else -> Text("Обновления AURI")
                }
                UpdateControl(showDetails = selectedTab == 3)
            }
        }
    }
}

@Composable
private fun TestPreview() {
    Box(Modifier.fillMaxSize().background(Color(0xFF17243A)), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val step = 42.dp.toPx()
            var x = 0f
            while (x < size.width) {
                drawLine(Color(0xFF2B3B55), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), 1f)
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(Color(0xFF2B3B55), androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1f)
                y += step
            }
            drawRoundRect(Color(0xFF58A6FF), style = Stroke(width = 3.dp.toPx()), topLeft = androidx.compose.ui.geometry.Offset(size.width * .08f, size.height * .68f), size = androidx.compose.ui.geometry.Size(size.width * .84f, size.height * .22f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()))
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
private fun CameraPreview(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val view = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                try {
                    val provider = future.get()
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                } catch (_: Exception) { }
            }, ContextCompat.getMainExecutor(ctx))
            view
        },
        update = { }
    )
}
