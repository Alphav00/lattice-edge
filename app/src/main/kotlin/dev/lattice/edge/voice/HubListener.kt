package dev.lattice.edge.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * The Hub's ear (H1): Android's on-device speech recognizer, restarted after every result so the Hub keeps
 * listening while it is on screen. Audio never leaves the phone (createOnDeviceSpeechRecognizer) and is
 * never stored; only the recognized text is handed to [onHeard], and the mic level goes to [AudioLevels].
 * MediaPipe's transcriber (Parakeet) replaces this once its model can be downloaded (plan slice H2).
 *
 * Main thread only. [start] and [stop] are idempotent; [stop] always releases the recognizer. After a
 * result is handed over the listener stops itself, so the next [start] begins a fresh turn.
 */
class HubListener(
    private val ctx: Context,
    private val onHeard: (String) -> Unit,
    private val onState: (Hearing) -> Unit,
    private val onError: (Int) -> Unit = {},
) {
    enum class Hearing { OFF, LISTENING, HEARING }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var wanted = false
    private var errorsInARow = 0
    private val restart = Runnable { if (wanted) begin() }

    fun start() {
        if (wanted) return
        wanted = true
        errorsInARow = 0
        begin()
    }

    fun stop() {
        wanted = false
        main.removeCallbacks(restart)
        recognizer?.let { r -> runCatching { r.cancel() }; runCatching { r.destroy() } }
        recognizer = null
        AudioLevels.setMic(0f)
        onState(Hearing.OFF)
    }

    private fun begin() {
        val r = recognizer ?: runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) }.getOrNull()?.also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        if (r == null) { stop(); onError(SpeechRecognizer.ERROR_CLIENT); return }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        runCatching { r.startListening(intent) }.onFailure { again(error = true) }
    }

    /** Listen again: at once after a result or silence, after a growing wait after a real error. */
    private fun again(error: Boolean) {
        AudioLevels.setMic(0f)
        if (!wanted) return
        errorsInARow = if (error) errorsInARow + 1 else 0
        main.removeCallbacks(restart)
        main.postDelayed(restart, HubVoice.backoffMs(errorsInARow))
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { onState(Hearing.LISTENING) }
        override fun onBeginningOfSpeech() { onState(Hearing.HEARING) }
        override fun onRmsChanged(rmsdB: Float) { AudioLevels.setMic(HubVoice.micLevel(rmsdB)) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { AudioLevels.setMic(0f) }
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onResults(results: Bundle?) {
            val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            val text = HubVoice.accept(best)
            if (text == null) {
                again(error = false)
            } else {
                // A turn starts: the mic goes off until the Hub asks again (after the reply, see HubVoice.pause).
                stop()
                onHeard(text)
            }
        }

        override fun onError(error: Int) {
            when (error) {
                // Nothing said, or nothing understood: just listen again.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> again(error = false)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> { onError(error); stop() }
                else -> { onError(error); again(error = true) }
            }
        }
    }

    companion object {
        /** Whether this phone has an on-device recognizer at all (API 31+, the app's minSdk). */
        fun available(ctx: Context): Boolean = runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) }.getOrDefault(false)
    }
}
