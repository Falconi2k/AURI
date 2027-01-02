package com.falconi.auri.speech

/** A single subtitle prepared for speech synthesis. */
data class SpeechRequest(
    val text: String,
    val speaker: String? = null,
    val voiceId: String? = null,
    val rate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val volume: Float = 1.0f,
    val requestId: String = "auri-subtitle"
) {
    fun isValid(): Boolean = text.isNotBlank()
}
