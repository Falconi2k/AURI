package com.falconi.auri.speech

/** Common contract for local and cloud speech engines. */
interface SpeechEngine {
    val isReady: Boolean
    val status: String

    fun speak(request: SpeechRequest)
    fun stop()
    fun release()
}
