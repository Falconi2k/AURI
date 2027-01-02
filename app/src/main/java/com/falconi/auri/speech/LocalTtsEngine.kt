package com.falconi.auri.speech

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Adapter around Android TextToSpeech.
 * Keeps the existing Android engine while exposing the shared speech contract.
 */
class LocalTtsEngine(
    private val engine: TextToSpeech,
    private val voices: () -> List<Voice>,
    private val defaultVoiceName: () -> String,
    private val ready: () -> Boolean,
    private val currentStatus: () -> String,
    private val onError: (String) -> Unit = {}
) : SpeechEngine {

    override val isReady: Boolean get() = ready()
    override val status: String get() = currentStatus()

    override fun speak(request: SpeechRequest) {
        if (!isReady || !request.isValid()) return

        try {
            val available = voices()
            val requestedName = request.voiceId
                ?.takeIf { name -> available.any { it.name == name } }
                ?: defaultVoiceName().takeIf { name -> available.any { it.name == name } }
            val voice = available.firstOrNull { it.name == requestedName }
                ?: available.firstOrNull { it.locale.language.equals("ru", ignoreCase = true) }

            if (voice != null) {
                if (engine.setVoice(voice) != TextToSpeech.SUCCESS) {
                    engine.setLanguage(voice.locale)
                    if (engine.setVoice(voice) != TextToSpeech.SUCCESS) {
                        onError("Движок не применил выбранный голос")
                    }
                }
            } else {
                engine.setLanguage(Locale("ru", "RU"))
                onError("У выбранного движка нет доступного русского голоса")
            }

            engine.setSpeechRate(request.rate.coerceIn(0.5f, 2.0f))
            engine.setPitch(request.pitch.coerceIn(0.5f, 2.0f))
            val parameters = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, request.volume.coerceIn(0.1f, 1.0f))
            }
            engine.speak(request.text, TextToSpeech.QUEUE_FLUSH, parameters, request.requestId)
        } catch (_: Exception) {
            onError("Ошибка применения настроек озвучивания")
        }
    }

    override fun stop() {
        try { engine.stop() } catch (_: Exception) { }
    }

    override fun release() {
        stop()
        try { engine.shutdown() } catch (_: Exception) { }
    }
}
