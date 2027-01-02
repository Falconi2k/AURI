package com.falconi.auri.speech

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Adapter around Android TextToSpeech.
 * The app can keep using its existing TTS initialization while speech routing is migrated safely.
 */
class LocalTtsEngine(
    private val engine: TextToSpeech,
    private val voices: () -> List<Voice>,
    private val defaultVoiceName: () -> String,
    override val isReady: Boolean,
    override val status: String
) : SpeechEngine {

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
                    engine.setVoice(voice)
                }
            } else {
                engine.setLanguage(Locale("ru", "RU"))
            }

            engine.setSpeechRate(request.rate.coerceIn(0.5f, 2.0f))
            engine.setPitch(request.pitch.coerceIn(0.5f, 2.0f))
            val parameters = Bundle().apply {
                putFloat(
                    TextToSpeech.Engine.KEY_PARAM_VOLUME,
                    request.volume.coerceIn(0.1f, 1.0f)
                )
            }
            engine.speak(
                request.text,
                TextToSpeech.QUEUE_FLUSH,
                parameters,
                request.requestId
            )
        } catch (_: Exception) {
            // Keep speech failures from crashing subtitle capture.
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
