package dev.lattice.edge.tts

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A voice the picker can offer: [name] is what is saved, [label] what is shown. */
data class TtsVoice(val name: String, val label: String)

/**
 * The on-device voice (#112): Android [TextToSpeech], bound lazily on first use. Audio goes out with
 * [attrs] (USAGE_ASSISTANT), the same attributes the controller requests audio focus with.
 * Only voices that work without a network connection are offered, so speech never leaves the phone.
 */
class AndroidTts(private val ctx: Context, private val attrs: AudioAttributes) : SpeechSynthesizer {
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready: CompletableDeferred<Boolean>? = null
    @Volatile private var appliedVoice: String? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val ids = AtomicLong()

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit
        override fun onDone(utteranceId: String?) { utteranceId?.let { pending[it]?.complete(Unit) } }
        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) { fail(utteranceId, TextToSpeech.ERROR) }
        override fun onError(utteranceId: String?, errorCode: Int) { fail(utteranceId, errorCode) }
        // Stopped (by us or by a newer utterance): the chunk is over, not failed.
        override fun onStop(utteranceId: String?, interrupted: Boolean) { utteranceId?.let { pending[it]?.complete(Unit) } }
    }

    private fun fail(id: String?, code: Int) {
        id?.let { pending[it]?.completeExceptionally(IllegalStateException("Speech engine error $code")) }
    }

    /** The engine and its init result, creating it on first use (or after a failed init). Main thread. */
    private fun engine(): Pair<TextToSpeech, CompletableDeferred<Boolean>> = synchronized(lock) {
        val t = tts
        val r = ready
        if (t != null && r != null) return t to r
        val d = CompletableDeferred<Boolean>()
        val engine = TextToSpeech(ctx.applicationContext) { status -> d.complete(status == TextToSpeech.SUCCESS) }
        engine.setAudioAttributes(attrs)
        engine.setOnUtteranceProgressListener(listener)
        appliedVoice = null
        tts = engine; ready = d
        engine to d
    }

    /** Binds the engine and waits for it; throws when no engine answers. */
    private suspend fun awaitEngine(): TextToSpeech {
        val (t, r) = withContext(Dispatchers.Main.immediate) { engine() }
        val ok = withTimeoutOrNull(INIT_TIMEOUT_MS) { r.await() } ?: false
        if (!ok) {
            synchronized(lock) {
                if (tts === t) { runCatching { t.shutdown() }; tts = null; ready = null }
            }
            throw IllegalStateException("No text-to-speech engine")
        }
        return t
    }

    override suspend fun prepare() {
        awaitEngine()
    }

    override suspend fun speak(text: String, opts: SpeechOptions) {
        val t = awaitEngine()
        t.setSpeechRate(opts.rate)
        applyVoice(t, opts.voice)
        val id = "lattice-" + ids.incrementAndGet()
        val done = CompletableDeferred<Unit>()
        pending[id] = done
        try {
            val rc = t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
            if (rc != TextToSpeech.SUCCESS) throw IllegalStateException("Speech engine refused the text")
            done.await()
        } catch (e: CancellationException) {
            runCatching { t.stop() }
            throw e
        } finally {
            pending.remove(id)
        }
    }

    override fun stop() {
        val t = synchronized(lock) { tts } ?: return
        runCatching { t.stop() }
    }

    /** Voices that work offline, current language first. Empty when no engine answers. */
    suspend fun voices(): List<TtsVoice> {
        val t = runCatching { awaitEngine() }.getOrNull() ?: return emptyList()
        val all: Set<Voice> = runCatching { t.voices }.getOrNull().orEmpty()
        val lang = Locale.getDefault().language
        return all.asSequence()
            .filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .sortedWith(compareBy<Voice>({ it.locale.language != lang }, { it.locale.toLanguageTag() }, { it.name }))
            .map { TtsVoice(it.name, "${it.locale.displayName} · ${it.name}") }
            .toList()
    }

    /** Releases the engine; the next use binds it again. */
    fun shutdown() {
        synchronized(lock) {
            runCatching { tts?.shutdown() }
            tts = null; ready = null
        }
        pending.values.forEach { it.complete(Unit) }
    }

    private fun applyVoice(t: TextToSpeech, name: String) {
        if (name == appliedVoice) return
        val v: Voice? = runCatching {
            if (name.isBlank()) t.defaultVoice
            else t.voices?.firstOrNull { it.name == name && !it.isNetworkConnectionRequired }
        }.getOrNull()
        if (v != null) runCatching { t.setVoice(v) }
        appliedVoice = name
    }

    private companion object { const val INIT_TIMEOUT_MS = 8_000L }
}
