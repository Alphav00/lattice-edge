package dev.lattice.edge.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** [PlaybackState.Error] text when audio focus was refused (a call or another app holds the speaker). */
const val AUDIO_BUSY = "Audio is busy"

/** One request to read text aloud. */
data class SpeechRequest(
    val id: String,
    val markdown: String,
    val preferred: TtsProvider = TtsProvider.SYSTEM,
    val options: SpeechOptions = SpeechOptions(),
    val privateMode: Boolean = false,
    val online: Boolean = true,
    /**
     * The reply must never leave the phone (it answers a screen or image turn): a remote voice is
     * not used for it, whatever else is set ([TtsRouting.select]).
     */
    val onDeviceOnly: Boolean = false,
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
 * A new [speak] replaces whatever was playing; [stop] silences it at once. A provider that fails
 * mid-reply hands the rest of the reply on along [TtsRouting.fallback]: a remote voice (Chatterbox,
 * #114) to the neural voice when it can speak, then to the system voice; the neural voice (#125) to
 * the system voice.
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
    private var current: SpeechStream? = null
    @Volatile private var active: SpeechSynthesizer? = null

    /**
     * Providers that have a synthesizer that can speak now ([SpeechSynthesizer.available]; the
     * system voice always counts).
     */
    val available: Set<TtsProvider>
        get() = synthesizers.filter { (p, s) -> p == TtsProvider.SYSTEM || runCatching { s.available() }.getOrDefault(false) }.keys

    /** Starts reading [req], replacing any current playback. Returns the playback job. */
    fun speak(req: SpeechRequest): Job = synchronized(lock) {
        val stream = openLocked(req)
        for (chunk in SpeechText.chunks(req.markdown)) stream.push(chunk)
        stream.close()
        job!!
    }

    /**
     * Opens an utterance that is fed while it plays (#126): plain text pushed to the returned
     * [SpeechStream] is spoken in order, and it ends once [SpeechStream.close] is called and the
     * queue is drained. [SpeechRequest.markdown] is not read. Replaces any current playback, like
     * [speak]. Audio focus is taken once, before the first text, and held through gaps while the
     * reply is still being written; it is given back when the stream ends, is cancelled or stopped.
     */
    fun open(req: SpeechRequest): SpeechStream = synchronized(lock) { openLocked(req) }

    private fun openLocked(req: SpeechRequest): SpeechStream {
        val gen = ++generation
        val prev = job
        prev?.cancel()
        active?.stop()
        current?.queue?.close()
        val stream = SpeechStream(gen, req.id)
        current = stream
        _state.value = PlaybackState.Preparing(req.id)
        // UNDISPATCHED: the body is entered now, so even a job cancelled before it was dispatched still
        // waits for its predecessor, and finishing implies the predecessor has finished too.
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // One utterance at a time: the old one has fully let go (focus, engine) before this starts.
            // The wait itself cannot be cut short, or a third request would join this job, see it end
            // early, and take focus while the first is still cleaning up (and then lose it to that cleanup).
            withContext(NonCancellable) { prev?.join() }
            // Checks for cancellation, and moves play() off the caller's stack (speak() holds the lock).
            yield()
            play(gen, req, stream)
        }
        return stream
    }

    /**
     * One open utterance from [open]. Pushes after the utterance was replaced, stopped or closed are
     * ignored.
     */
    inner class SpeechStream internal constructor(private val gen: Long, id: String) {
        internal val queue = Channel<String>(Channel.UNLIMITED)

        /** The id the UI sees; [retag] changes it while the utterance plays. */
        @Volatile var id: String = id
            private set

        /** True until this utterance is replaced, stopped or cancelled. */
        val live: Boolean get() = synchronized(lock) { gen == generation }

        /** Queues [text] (plain, not markdown). False when the utterance no longer takes text. */
        fun push(text: String): Boolean = live && queue.trySend(text).isSuccess

        /** No more text: the utterance ends once what is queued has been spoken. */
        fun close() { queue.close() }

        /** Drops what is queued and silences this utterance, only if it is still the current one. */
        fun cancel() {
            synchronized(lock) { if (gen == generation) stop() }
            queue.close()
        }

        /** Shows this utterance as [newId] from now on (a streamed reply that landed as a row). */
        fun retag(newId: String) {
            synchronized(lock) {
                id = newId
                if (gen != generation) return
                _state.value = when (val s = _state.value) {
                    is PlaybackState.Preparing -> PlaybackState.Preparing(newId)
                    is PlaybackState.Speaking -> PlaybackState.Speaking(newId)
                    else -> s
                }
            }
        }
    }

    /** Stops any playback now. */
    fun stop() {
        synchronized(lock) {
            generation++
            // The cancelled job is kept: the next speak() joins it, so its cleanup (engine stop, focus
            // release) has finished before the new utterance takes focus.
            job?.cancel()
            active?.stop()
            current?.queue?.close()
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

    private suspend fun play(gen: Long, req: SpeechRequest, stream: SpeechStream) {
        // Nothing is prepared, and no focus taken, until there is something to say.
        val first = stream.queue.receiveCatching().getOrNull()
        if (first == null) { set(gen, PlaybackState.Idle); return }
        val system = synthesizers[TtsProvider.SYSTEM]
        // select() only returns a provider that has a synthesizer, or SYSTEM.
        var provider = TtsRouting.select(req.preferred, req.privateMode, req.online, available, req.onDeviceOnly)
        var synth: SpeechSynthesizer = synthesizers[provider]
            ?: run { set(gen, PlaybackState.Error(stream.id, "No speech engine")); return }
        val opts = req.options.clamped()
        // A voice that fails hands the rest of the reply to the next one (TtsRouting.fallback: neural after
        // a remote voice, else the system voice): the failed chunk and every later chunk are spoken with
        // it, even when the failure was only that chunk's text. When the failure says how much of the
        // chunk was not played yet, the next voice starts the chunk there (step gets it as its second
        // argument; null means the whole step again). A failure of that voice moves on again, ending
        // at the system voice, whose own failure is the error.
        suspend fun attempt(step: suspend (SpeechSynthesizer, String?) -> Unit) {
            var failure: Exception = try {
                step(synth, null)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            // The unplayed tail of the chunk, kept across hops: a voice that fails without saying how much
            // it played (it never started, or an error of its own) leaves the tail as it was, so the next
            // voice does not repeat what an earlier one already said.
            var rest: String? = null
            while (true) {
                if (provider == TtsProvider.SYSTEM || system == null) throw failure
                val next = TtsRouting.fallback(provider, available).takeIf { synthesizers.containsKey(it) } ?: TtsProvider.SYSTEM
                val nextSynth = synthesizers.getValue(next)
                provider = next
                synth = nextSynth
                active = nextSynth
                val reported = when (val f = failure) {
                    is ChatterboxSpeechException -> f.remaining
                    is NeuralSpeechException -> f.remaining
                    else -> null
                }
                if (reported != null) rest = reported
                val tail = rest
                if (tail != null && tail.isBlank()) return
                try {
                    nextSynth.prepare()
                    step(nextSynth, tail)
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                }
            }
        }
        // Only this utterance's own focus is given back, and only once it was granted.
        var focused = false
        try {
            active = synth
            // Focus only once the engine is ready: binding can take seconds, and other audio should
            // not be ducked meanwhile.
            attempt { s, _ -> s.prepare() }
            if (!hooks.acquire()) { set(gen, PlaybackState.Error(stream.id, AUDIO_BUSY)); return }
            focused = true
            set(gen, PlaybackState.Speaking(stream.id))
            // Once the voice has fallen back to the system voice, later text stays on it.
            suspend fun say(text: String) {
                for (chunk in SpeechText.pieces(text, SpeechText.MAX_CHUNK)) attempt { s, rest -> s.speak(rest ?: chunk, opts) }
            }
            say(first)
            // Waits (holding focus) while a streamed reply is still being written.
            for (text in stream.queue) say(text)
            set(gen, PlaybackState.Idle)
        } catch (e: CancellationException) {
            synth.stop()
            throw e
        } catch (e: Exception) {
            set(gen, PlaybackState.Error(stream.id, e.message ?: e.javaClass.simpleName))
        } finally {
            stream.queue.close()
            if (active === synth) active = null
            if (focused) hooks.release()
        }
    }
}
