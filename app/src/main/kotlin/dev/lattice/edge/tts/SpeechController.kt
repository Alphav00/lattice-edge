package dev.lattice.edge.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import dev.lattice.edge.chat.StreamingReply
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.overlay.ScreenGuard
import dev.lattice.edge.router.NetworkMonitor
import dev.lattice.edge.router.StoredReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/**
 * The one playback owner (#112, D4), shared by Chat and the overlay through AppGraph. Wraps the pure
 * [SpeechPlayer] with Android audio focus (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, USAGE_ASSISTANT; given
 * back when an utterance ends, fails or is stopped; losing it stops speech) and the saved voice
 * settings. Nothing is spoken during a call.
 *
 * Both voices run on the phone (Chatterbox was removed with N2). The provider setting applies everywhere,
 * the overlay included (D4). A voice that is not available or fails falls back to the neural voice when
 * it can speak, then the system voice (#125 D3). Every speak call still says whether the text answers a
 * screen or image turn ([speak]'s onDeviceOnly), which no longer changes routing: all voices are local.
 *
 * The neural voice (#125) is always registered. It counts as available only while a model file is
 * in models/tts/ and has not failed to load (NeuralSynthesizer); it loads on first use and is freed
 * when the provider is switched back to the system voice.
 */
class SpeechController(
    ctx: Context,
    settings: SettingsRepository,
    private val scope: CoroutineScope,
    /** True while a chat turn is streaming (ChatRepository.streaming), so auto-speak never talks over it. */
    private val turnRunning: () -> Boolean = { false },
    /** Why a reply was silenced (one word: call, focus_loss, turn_stopped; never text), for the Debug panel. */
    private val onSilenced: (String) -> Unit = {},
) {
    private val audio: AudioManager? = ctx.getSystemService(AudioManager::class.java)
    private val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** The on-device voice; also lists voices for Settings. */
    val system = AndroidTts(ctx, attrs)

    private val focus: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener(
            { change ->
                // Another app (a call, a navigation prompt, music) took the speaker: stop, don't resume.
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    onSilenced("focus_loss")
                    stopAll()
                }
            },
            Handler(Looper.getMainLooper()),
        )
        .build()

    private val hooks = object : PlaybackHooks {
        override fun acquire(): Boolean =
            audio?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        override fun release() { audio?.abandonAudioFocusRequest(focus) }
    }

    @Volatile private var prefs = TtsPrefs()
    @Volatile private var neuralChosen = false

    private val neuralDir: File = NeuralTtsModels.dir(File(ctx.filesDir, "models"))
    private val neuralCache: File = File(ctx.cacheDir, "mediapipe-tts")

    /**
     * The on-device neural voice (#125): MediaPipe TTS on a Kokoro or Phonon bundle in models/tts/,
     * played through its own AudioTrack with the focus request's attributes.
     */
    private val neural = NeuralSynthesizer(
        sink = AndroidPcmPlayer(attrs),
        ttsDir = { neuralDir },
        open = { load, rate -> MediaPipeNeuralEngine.open(load, rate, neuralCache) },
        rate = { prefs.rate },
    )

    /** What the neural voice is doing (no model, loading, ready on GPU or CPU, failed). */
    val neuralStatus: StateFlow<NeuralStatus> = neural.status

    /**
     * Providers that can speak now, from [neuralStatus] (the system voice always can). Reads no files,
     * so the UI can follow it in composition; [refreshNeural] brings it up to date with models/tts/.
     */
    val providers: StateFlow<Set<TtsProvider>> = neural.status.map { it.providers }
        .stateIn(scope, SharingStarted.Eagerly, setOf(TtsProvider.SYSTEM))

    /** Re-reads models/tts/ off the main thread (after an import, or when a screen opens). */
    fun refreshNeural() {
        scope.launch(Dispatchers.IO) { neural.refresh() }
    }

    private val player = SpeechPlayer(
        scope,
        buildMap<TtsProvider, SpeechSynthesizer> {
            put(TtsProvider.SYSTEM, system)
            put(TtsProvider.NEURAL, neural)
        },
        hooks,
    )

    val state: StateFlow<PlaybackState> = player.state

    /** Memory pressure: free the neural engine unless it is speaking; it reloads on next use. */
    fun trimNeural() { if (!state.value.busy) scope.launch(Dispatchers.IO) { neural.release() } }

    init {
        settings.flow.onEach {
            prefs = it.tts
            // The chosen Android TTS engine (#127); the on-device voice rebinds on its next use.
            system.setEngine(it.tts.engine)
            // Switched back to the system voice: free the neural engine's memory (it reloads on next use).
            val chosen = it.tts.provider == TtsProvider.NEURAL
            if (neuralChosen && !chosen) scope.launch(Dispatchers.IO) { neural.release() }
            // Warm Kokoro in the background at app start or when Neural is picked, so the first reply speaks at once.
            if (chosen && !neuralChosen) scope.launch(Dispatchers.IO) { runCatching { neural.prepare() } }
            neuralChosen = chosen
        }.launchIn(scope)
        refreshNeural()
        // A call starting silences the assistant at once.
        ScreenGuard.inCall.filter { it }.onEach { stopAll() }.launchIn(scope)
    }

    /**
     * Providers that can speak right now, read from the files (the player routes with this). Not for
     * composition: the UI follows [providers].
     */
    val available: Set<TtsProvider> get() = player.available

    /**
     * Reads [markdown] aloud as [id], replacing anything playing. False (and silent) during a call.
     * [onDeviceOnly] is true when the text answers a screen or image turn. Every voice is on the phone now,
     * so it changes nothing here; the caller still says, so a future off-device voice cannot read it by default.
     */
    fun speak(id: String, markdown: String, onDeviceOnly: Boolean): Boolean {
        if (inCall()) { onSilenced("call"); stopAll(); return false }
        val p = prefs
        system.setEngine(p.engine)
        player.speak(
            SpeechRequest(
                id = id, markdown = markdown, preferred = p.provider, options = p.options,
            ),
        )
        return true
    }

    /** Speak/Stop button: stops [id] when it is playing, otherwise reads [markdown] (see [speak] for [onDeviceOnly]). */
    fun toggle(id: String, markdown: String, onDeviceOnly: Boolean) {
        if (state.value.isActive(id)) stop(id) else speak(id, markdown, onDeviceOnly)
    }

    /**
     * Auto-speak (off by default, D1) for a turn that is already over: reads a finished, successful
     * reply when the setting is on. Skipped when the next queued turn has already started streaming:
     * that turn stopped read-aloud and its own reply is the one to read.
     */
    fun autoSpeak(id: String, reply: StoredReply) {
        if (!prefs.autoSpeak || reply.isError || reply.text.isBlank()) return
        if (turnRunning()) return
        speak(id, reply.text, onDeviceOnly = reply.onDeviceOnly)
    }

    /** Bumped by [stopAll]: a turn followed from before a stop stays quiet. */
    @Volatile private var epoch = 0L

    /**
     * Auto-speak while the reply streams (#126). Call before ChatRepository.send, with [texts] the
     * streaming reply's text (ChatRepository.streaming mapped to its text), then [TurnSpeech.end]
     * with the stored reply (or [TurnSpeech.cancel] when the send threw). Each finished sentence is
     * spoken as soon as it is complete, under [id] until the reply lands.
     *
     * When another turn is already streaming (a queued send), this turn is read once it is finished
     * instead, as [autoSpeak] does, since the stream shown now belongs to the earlier turn.
     * After an engine fallback the new reply is read from its start, so its opening may be heard
     * twice in substance (see [TurnSpeech]).
     *
     * Each [StreamedText] says whether the reply it belongs to must stay on the phone (see [speak]);
     * [TurnSpeech] routes the utterance with the flag of the text that opens it, and with the stored
     * reply's own flag at the end of the turn.
     */
    fun followTurn(id: String, texts: Flow<StreamedText?>, always: Boolean = false): TurnSpeech {
        val follow = (always || prefs.autoSpeak) && !turnRunning() && !inCall()
        val startEpoch = epoch
        return TurnSpeech(
            scope = scope, id = id, follow = follow, texts = texts,
            // Each is read until it first says yes; the turn then stays quiet, so each logs at most once.
            stopped = { (epoch != startEpoch).also { if (it) onSilenced("turn_stopped") } },
            inCall = { inCall().also { if (it) onSilenced("call") } },
            open = { uid, onDeviceOnly -> openStream(uid, onDeviceOnly) },
            readAtEnd = { finalId, reply -> if (always) readFinished(finalId, reply) else autoSpeak(finalId, reply) },
            context = Dispatchers.Default,
        )
    }

    /** [autoSpeak] without the setting: a voice turn is always answered aloud. */
    private fun readFinished(id: String, reply: StoredReply) {
        if (reply.isError || reply.text.isBlank()) return
        if (turnRunning()) return
        speak(id, reply.text, onDeviceOnly = reply.onDeviceOnly)
    }

    private fun openStream(id: String, onDeviceOnly: Boolean): SpeechPlayer.SpeechStream {
        val p = prefs
        system.setEngine(p.engine)
        return player.open(
            SpeechRequest(
                id = id, markdown = "", preferred = p.provider, options = p.options,
            ),
        )
    }

    /**
     * Runs [send] (a ChatRepository.send call) as a followed turn: stops any reply still being read
     * aloud (a new turn silences the last one), then [followTurn] on [streaming] before it starts,
     * [TurnSpeech.end] with its reply shown as [finalId], [TurnSpeech.cancel] when it throws.
     * [always] reads this turn aloud even with auto-speak off (a spoken Hub turn).
     *
     * The stop happens here, before the turn's epoch is taken, and never once the turn has started:
     * a stop after [followTurn] would silence this very turn for good (the bug behind "Read replies
     * aloud" never speaking, 2026-12-13).
     */
    suspend fun sendSpoken(
        streaming: Flow<StreamingReply?>,
        id: String = turnId(),
        finalId: (StoredReply) -> String = { chatId(it.content) },
        always: Boolean = false,
        send: suspend () -> StoredReply,
    ): StoredReply {
        stopAll()
        // Each snapshot of the streamed reply carries its own on-device-only flag.
        val turn = followTurn(id, streaming.map { r -> r?.let { StreamedText(it.text, it.onDeviceOnly) } }, always)
        val reply = try {
            send()
        } catch (e: Throwable) {
            turn.cancel()
            throw e
        }
        turn.end(reply, finalId(reply))
        return reply
    }

    /** Stops [id] only, leaving other playback alone. */
    fun stop(id: String) = player.stop(id)

    /** Stops whatever is playing (barge-in, a new turn, teardown). */
    fun stopAll() {
        epoch++
        player.stop()
    }

    /** Settings' Test button. */
    fun test() { speak(TEST_ID, "Hi, this is how I sound.", onDeviceOnly = false) }

    private fun inCall(): Boolean {
        if (ScreenGuard.inCall.value) return true
        val mode = audio?.mode ?: return false
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE
    }

    companion object {
        /** The overlay panel's answer. */
        const val OVERLAY_ID = "overlay"
        const val TEST_ID = "settings-test"

        private val turns = java.util.concurrent.atomic.AtomicLong()

        /** A streaming chat turn whose row has not landed yet (#126); [TurnSpeech.end] renames it to [chatId]. */
        fun turnId(): String = "turn:" + turns.incrementAndGet()

        /** A chat reply, keyed by its text so the same row shows Stop whether auto-speak or the button started it. */
        fun chatId(content: String): String = "chat:" + content.hashCode()
    }
}
