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
    private val _speaker = MutableStateFlow(0f)

    /** The Hub's mic while it listens (SpeechRecognizer onRmsChanged), 0 when not listening. */
    val mic: StateFlow<Float> = _mic.asStateFlow()

    /** Val's voice as it is written to the speaker (neural voice and Chatterbox PCM), 0 when silent. */
    val speaker: StateFlow<Float> = _speaker.asStateFlow()

    fun setMic(level: Float) { _mic.value = level.coerceIn(0f, 1f) }
    fun setSpeaker(level: Float) { _speaker.value = level.coerceIn(0f, 1f) }
}

/** Whether an activity of this app is started (on screen). The overlay bubble hides while it is. */
object AppPresence {
    private val started = MutableStateFlow(0)
    private val _inApp = MutableStateFlow(false)
    val inApp: StateFlow<Boolean> = _inApp.asStateFlow()

    fun onStart() = synchronized(this) { started.value += 1; _inApp.value = started.value > 0 }
    fun onStop() = synchronized(this) { started.value = (started.value - 1).coerceAtLeast(0); _inApp.value = started.value > 0 }
}
