package dev.lattice.edge.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live loudness for the Hub waveform, 0..1, process-wide. Only levels live here: no audio and no text
 * is ever kept or logged.
 */
object AudioLevels {
    private val _mic = MutableStateFlow(0f)
    private val _micListening = MutableStateFlow(false)
    private val _speaker = MutableStateFlow(0f)

    /** The Hub's mic while it listens (SpeechRecognizer onRmsChanged), 0 when not listening. */
    val mic: StateFlow<Float> = _mic.asStateFlow()

    /** True while the Hub speech recognizer is actively listening. */
    val micListening: StateFlow<Boolean> = _micListening.asStateFlow()

    /** Val's voice as it is written to the speaker (neural voice and Chatterbox PCM), 0 when silent. */
    val speaker: StateFlow<Float> = _speaker.asStateFlow()

    fun setMic(level: Float) { _mic.value = level.coerceIn(0f, 1f) }
    fun setMicListening(listening: Boolean) { _micListening.value = listening }
    fun setSpeaker(level: Float) { _speaker.value = level.coerceIn(0f, 1f) }
}

/**
 * Whether an activity of this app is started (on screen). The overlay bubble hides while it is. A stop for a
 * configuration change (rotation) is not counted, so the bubble does not flash on during the re-creation.
 * Split screen counts as in the app.
 */
object AppPresence {
    private var started = 0
    private var restarting = false
    private val _inApp = MutableStateFlow(false)
    val inApp: StateFlow<Boolean> = _inApp.asStateFlow()

    @Synchronized fun onStart() {
        if (restarting) restarting = false else started++
        _inApp.value = started > 0
    }

    @Synchronized fun onStop(changingConfigurations: Boolean) {
        if (changingConfigurations) { restarting = true; return }
        started = (started - 1).coerceAtLeast(0)
        _inApp.value = started > 0
    }
}
