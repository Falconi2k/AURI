package com.falconi.auri.speech

/**
 * Available speech backends.
 * LOCAL is fully on-device; NEURAL requires an internet connection and the user's own provider account.
 */
enum class SpeechMode {
    LOCAL,
    NEURAL
}
