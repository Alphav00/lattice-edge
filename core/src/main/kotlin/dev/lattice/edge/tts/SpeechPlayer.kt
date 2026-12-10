package dev.lattice.edge.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** One request to read text aloud. */
data class SpeechRequest(
    val id: String,
    val markdown: String,
    val preferred: TtsProvider = TtsProvider.SYSTEM,
    val options: SpeechOptions = SpeechOptions(),
    val privateMode: Boolean = false,
    val online: Boolean = true,
)

/**
 * Audio focus (or any other per-playback resource), taken once the engine is ready and before the first
 * chunk, and given back after the last. [release] is called only after an [acquire] that returned true.
 */
interface PlaybackHooks {
    /** False when playback may not start (focus refused). */
    fun acquire(): Boolean
    fun release()

    object None : PlaybackHooks {
        override fun acquire() = true
        override fun release() = Unit
    }
}

/**
 * The pure playback core behind the app's SpeechController: one utterance at a time, chunked text,
 * provider routing with fallback to [TtsProvider.SYSTEM], and a [state] the UI follows.
 *
 * A new [speak] replaces whatever was playing; [stop] silences it at once. Any other provider that
 * fails mid-reply (the neural voice, #125) hands the rest of the reply to the system voice.
 */
class SpeechPlayer(
    private val scope: CoroutineScope,
    private val synthesizers: Map<TtsProvider, SpeechSynthesizer>,
    private val hooks: PlaybackHooks = PlaybackHooks.None,
) {
    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val lock = Any()
    private var generation = 0L
    private var job: Job? = null
    @Volatile private var active: SpeechSynthesizer? = null

    /**
     * Providers that have a synthesizer that can speak now ([SpeechSynthesizer.available]; the
     * system voice always counts).
     */
    val available: Set<TtsProvider>
        get() = synthesizers.filter { (p, s) -> p == TtsProvider.SYSTEM || runCatching { s.available() }.getOrDefault(false) }.keys

    /** Starts reading [req], replacing any current playback. Returns the playback job. */
    fun speak(req: SpeechRequest): Job = synchronized(lock) {
        val gen = ++generation
        val prev = job
        prev?.cancel()
        active?.stop()
        _state.value = PlaybackState.Preparing(req.id)
        // UNDISPATCHED: the body is entered now, so even a job cancelled before it was dispatched still
        // waits for its predecessor, and finishing implies the predecessor has finished too.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // One utterance at a time: the old one has fully let go (focus, engine) before this starts.
            // The wait itself cannot be cut short, or a third request would join this job, see it end
            // early, and take focus while the first is still cleaning up (and then lose it to that cleanup).
            withContext(NonCancellable) { prev?.join() }
            // Checks for cancellation, and moves play() off the caller's stack (speak() holds the lock).
            yield()
            play(gen, req)
        }.also { job = it }
    }

    /** Stops any playback now. */
    fun stop() {
        synchronized(lock) {
            generation++
            // The cancelled job is kept: the next speak() joins it, so its cleanup (engine stop, focus
            // release) has finished before the new utterance takes focus.
            job?.cancel()
            active?.stop()
            _state.value = PlaybackState.Idle
        }
    }

    /** Stops only when [id] is the one preparing or speaking. */
    fun stop(id: String) {
        synchronized(lock) {
            if (_state.value.isActive(id)) stop()
        }
    }

    private fun set(gen: Long, s: PlaybackState) {
        synchronized(lock) {
            if (gen == generation) _state.value = s
        }
    }

    private suspend fun play(gen: Long, req: SpeechRequest) {
        val chunks = SpeechText.chunks(req.markdown)
        if (chunks.isEmpty()) { set(gen, PlaybackState.Idle); return }
        val system = synthesizers[TtsProvider.SYSTEM]
        // select() only returns a provider that has a synthesizer, or SYSTEM.
        var provider = TtsRouting.select(req.preferred, req.privateMode, req.online, available)
        var synth: SpeechSynthesizer = synthesizers[provider]
            ?: run { set(gen, PlaybackState.Error(req.id, "No speech engine")); return }
        val opts = req.options.clamped()
        // A non-system voice that fails hands the rest of the reply to the system voice: the failed chunk
        // and every later chunk are spoken with it, even when the failure was only that chunk's text.
        // When the failure says how much of the chunk was not played yet, the system voice starts the
        // chunk there (step gets it as its second argument; null means the whole step again).
        suspend fun attempt(step: suspend (SpeechSynthesizer, String?) -> Unit) {
            try {
                step(synth, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (provider == TtsProvider.SYSTEM || system == null) throw e
                provider = TtsProvider.SYSTEM
                synth = system
                active = system
                system.prepare()
                val rest = when (e) {
                    is ChatterboxSpeechException -> e.remaining
                    is NeuralSpeechException -> e.remaining
                    else -> null
                }
                if (rest == null || rest.isNotBlank()) step(system, rest)
            }
        }
        // Only this utterance's own focus is given back, and only once it was granted.
        var focused = false
        try {
            active = synth
            // Focus only once the engine is ready: binding can take seconds, and other audio should
            // not be ducked meanwhile.
            attempt { s, _ -> s.prepare() }
            if (!hooks.acquire()) { set(gen, PlaybackState.Error(req.id, "Audio is busy")); return }
            focused = true
            set(gen, PlaybackState.Speaking(req.id))
            for (chunk in chunks) attempt { s, rest -> s.speak(rest ?: chunk, opts) }
            set(gen, PlaybackState.Idle)
        } catch (e: CancellationException) {
            synth.stop()
            throw e
        } catch (e: Exception) {
            set(gen, PlaybackState.Error(req.id, e.message ?: e.javaClass.simpleName))
        } finally {
            if (active === synth) active = null
            if (focused) hooks.release()
        }
    }
}
