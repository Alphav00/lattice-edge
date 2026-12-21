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
 * The Hub's ear (H1): Android's on-device speech recognizer, restarted after every silence so the Hub keeps
 * listening while it is on screen. Audio never leaves the phone (createOnDeviceSpeechRecognizer) and is
 * never stored; only the recognized text is handed to [onHeard], and the mic level goes to [AudioLevels].
 * MediaPipe's transcriber (Parakeet) replaces this once its model can be downloaded (plan slice H2).
 *
 * Main thread only. [start] and [stop] are idempotent; [stop] always releases the recognizer. After a
 * result is handed over the listener stops itself, so the next [start] begins a fresh turn. A recognizer
 * that keeps failing ([MAX_ERRORS] in a row, or a permission or language error) calls [onGaveUp] once
 * and stays off until [start] is called again. Giving up is reported apart from [onState], so a later
 * [stop] (which reports OFF) never hides it.
 */
class HubListener(
    private val ctx: Context,
    private val onHeard: (String) -> Unit,
    private val onState: (Hearing) -> Unit,
    /** A recognizer error code, for the debug log (never any text). */
    private val onFailure: (Int) -> Unit = {},
    private val onGaveUp: () -> Unit = {},
    /**
     * Listen once (HexCore's panel, Chi 2026-12-19): silence or a hiccup ends it instead of restarting. Every restart of the
     * on-device recognizer plays its start beep, so the always-on Hub loop beeped over and over inside the panel.
     */
    private val oneShot: Boolean = false,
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

    fun stop() = halt(gaveUp = false)

    private fun halt(gaveUp: Boolean) {
        wanted = false
        main.removeCallbacks(restart)
        release()
        AudioLevels.setMic(0f)
        AudioLevels.setMicListening(false)
        onState(Hearing.OFF)
        if (gaveUp) onGaveUp()
    }

    private fun release() {
        recognizer?.let { r -> runCatching { r.cancel() }; runCatching { r.destroy() } }
        recognizer = null
    }

    private fun begin() {
        val r = recognizer ?: runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) }.getOrNull()?.also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        if (r == null) { onFailure(SpeechRecognizer.ERROR_CLIENT); halt(gaveUp = true); return }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        runCatching { r.startListening(intent) }
            .onSuccess { AudioLevels.setMicListening(true) }
            .onFailure { again(error = true) }
    }

    /**
     * Listen again: shortly after silence, after a growing wait after a real error (with a fresh recognizer,
     * since one that reported busy or a client error tends to keep failing). Too many errors: give up.
     */
    private fun again(error: Boolean) {
        AudioLevels.setMic(0f)
        if (!wanted) return
        if (oneShot) {
            if (error) onFailure(SpeechRecognizer.ERROR_CLIENT)
            halt(gaveUp = error)
            return
        }
        main.removeCallbacks(restart)
        if (error) {
            errorsInARow++
            release()
            if (errorsInARow >= MAX_ERRORS) { halt(gaveUp = true); return }
        } else {
            errorsInARow = 0
        }
        main.postDelayed(restart, if (error) HubVoice.backoffMs(errorsInARow) else QUIET_RESTART_MS)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { AudioLevels.setMicListening(true); onState(Hearing.LISTENING) }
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
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> { onFailure(error); halt(gaveUp = true) }
                else -> { onFailure(error); again(error = true) }
            }
        }
    }

    companion object {
        /** Whether this phone has an on-device recognizer at all (API 31+, the app's minSdk). */
        fun available(ctx: Context): Boolean = runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx) }.getOrDefault(false)

        /** Real errors in a row before the Hub stops trying and says so. */
        const val MAX_ERRORS = 5

        /** Pause before listening again after silence, so back-to-back sessions do not report busy. */
        const val QUIET_RESTART_MS = 150L
    }
}
