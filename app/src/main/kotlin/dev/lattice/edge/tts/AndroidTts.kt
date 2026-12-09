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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A voice the picker can offer: [name] is what is saved, [label] what is shown. */
data class TtsVoice(val name: String, val label: String)

/** An installed Android TTS engine (#127): [name] is its package (what is saved), [label] what is shown. */
data class TtsEngineInfo(val name: String, val label: String)

/**
 * The engine the on-device voice is bound to (#127). [name]/[label] are the engine in use (the
 * system default when none was chosen); [fellBack] is true when the saved engine is not installed
 * and the default is used instead. [engines] lists every installed engine for the picker.
 * Known limit: [fellBack] is read from the installed list only. A saved engine that is installed
 * but fails to connect makes the platform bind the default, while this still names the saved one
 * (there is no public getter for the engine actually bound).
 */
data class ActiveTtsEngine(
    val name: String,
    val label: String,
    val defaultLabel: String,
    val fellBack: Boolean,
    val engines: List<TtsEngineInfo>,
    /** The system default engine's package ("" when unknown). */
    val defaultName: String = "",
)

/**
 * The on-device voice (#112): Android [TextToSpeech], bound lazily on first use (speaking, the
 * Settings voice list, or Status while the on-device voice is the chosen provider). Audio goes out with
 * [attrs] (USAGE_ASSISTANT), the same attributes the controller requests audio focus with.
 * Only voices that work without a network connection are offered, so speech never leaves the phone.
 * App-scoped (one per process, owned by SpeechController): the engine is never shut down explicitly,
 * except to rebind when another TTS engine is chosen ([setEngine], #127), so a switch needs no restart.
 */
class AndroidTts(private val ctx: Context, private val attrs: AudioAttributes) : SpeechSynthesizer {
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready: CompletableDeferred<Boolean>? = null
    @Volatile private var appliedVoice: String? = null
    /** The engine package asked for ("" = system default); the next use rebinds when it changed. */
    @Volatile private var wantedEngine: String = ""
    /** The package [tts] was created for. Guarded by [lock]. */
    private var boundEngine: String? = null
    private val _active = MutableStateFlow<ActiveTtsEngine?>(null)

    /** The engine in use; null until it has bound once (and after a rebind, until the new one answers). */
    val active: StateFlow<ActiveTtsEngine?> = _active.asStateFlow()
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

    /**
     * Chooses the TTS engine package ("" = system default). Takes effect on the next use: the current
     * engine is shut down and the new one bound. An engine that is not installed falls back to the
     * system default (TextToSpeech does this itself), and [active] says so.
     */
    fun setEngine(pkg: String) {
        wantedEngine = pkg.trim()
    }

    /** The engine and its init result, creating it on first use, after a failed init or after an engine change. Main thread. */
    private fun engine(): Pair<TextToSpeech, CompletableDeferred<Boolean>> {
        synchronized(lock) {
            val want = wantedEngine
            val t = tts
            val r = ready
            if (t != null && r != null) {
                if (boundEngine == want) return t to r
                unbindLocked(t)
            }
            val d = CompletableDeferred<Boolean>()
            val onInit = TextToSpeech.OnInitListener { status -> d.complete(status == TextToSpeech.SUCCESS) }
            val engine = if (want.isBlank()) {
                TextToSpeech(ctx.applicationContext, onInit)
            } else {
                TextToSpeech(ctx.applicationContext, onInit, want)
            }
            engine.setAudioAttributes(attrs)
            engine.setOnUtteranceProgressListener(listener)
            // A voice belongs to one engine: the new engine starts on its default voice.
            appliedVoice = null
            tts = engine; ready = d; boundEngine = want
            return engine to d
        }
    }

    /** Shuts [t] down; anything it was still speaking counts as stopped. Callers hold [lock]. */
    private fun unbindLocked(t: TextToSpeech) {
        runCatching { t.stop() }
        runCatching { t.shutdown() }
        tts = null; ready = null; boundEngine = null
        _active.value = null
        pending.values.forEach { it.complete(Unit) }
    }

    /** Binds the engine and waits for it; throws when no engine answers. */
    private suspend fun awaitEngine(): TextToSpeech {
        val (t, r) = withContext(Dispatchers.Main.immediate) { engine() }
        val ok = withTimeoutOrNull(INIT_TIMEOUT_MS) { r.await() } ?: false
        if (!ok) {
            synchronized(lock) {
                if (tts === t) unbindLocked(t)
            }
            throw IllegalStateException("No text-to-speech engine")
        }
        if (_active.value == null) {
            val requested = synchronized(lock) { if (tts === t) boundEngine else null }
            if (requested != null) {
                val info = describe(t, requested)
                synchronized(lock) { if (tts === t) _active.value = info }
            }
        }
        return t
    }

    /** Which engine [t] runs and which are installed (TextToSpeech.getEngines). */
    private fun describe(t: TextToSpeech, requested: String): ActiveTtsEngine {
        val installed = runCatching { t.engines }.getOrNull().orEmpty()
            .map { TtsEngineInfo(it.name, it.label?.takeIf(String::isNotBlank) ?: it.name) }
        val choice = TtsEngineChoice.resolve(requested, installed.map { it.name })
        val def = runCatching { t.defaultEngine }.getOrNull().orEmpty()
        val defLabel = installed.firstOrNull { it.name == def }?.label ?: def
        val name = choice.engine.ifEmpty { def }
        val label = installed.firstOrNull { it.name == name }?.label ?: name
        return ActiveTtsEngine(name, label, defLabel, choice.fellBack, installed, defaultName = def)
    }

    /** Installed engines, binding the chosen engine first. Empty when no engine answers. */
    suspend fun engines(): List<TtsEngineInfo> {
        runCatching { awaitEngine() }.getOrNull() ?: return emptyList()
        return _active.value?.engines.orEmpty()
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
            // Another engine was chosen after [t] was handed out (#127): its unbind already counted
            // pending chunks as stopped, so this one is stopped too rather than an engine error.
            if (!isBound(t)) return
            val rc = t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
            if (rc != TextToSpeech.SUCCESS) {
                if (!isBound(t)) return
                throw IllegalStateException("Speech engine refused the text")
            }
            done.await()
        } catch (e: CancellationException) {
            runCatching { t.stop() }
            throw e
        } finally {
            pending.remove(id)
        }
    }

    /** True while [t] is still the bound engine. */
    private fun isBound(t: TextToSpeech): Boolean = synchronized(lock) { tts === t }

    override fun stop() {
        val t = synchronized(lock) { tts } ?: return
        runCatching { t.stop() }
    }

    /** Voices of the chosen engine that work offline, current language first. Empty when no engine answers. */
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
