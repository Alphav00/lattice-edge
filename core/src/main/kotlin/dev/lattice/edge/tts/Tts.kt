package dev.lattice.edge.tts

/**
 * Text-to-speech (#112): the provider-agnostic layer shared by Chat and the overlay. The Android
 * engine lives in :app (AndroidTts); every other voice plugs in as one more [SpeechSynthesizer]
 * under its [TtsProvider].
 *
 * #125 D3: the fallback order is the on-device neural voice, then the system voice. Chatterbox
 * (#114) is a remote voice that Settings offers again: it is never used in private mode, offline or
 * for a reply that must stay on the phone, and the neural voice, then the system voice, speak in its
 * place; see [CHATTERBOX] and [TtsRouting].
 */
enum class TtsProvider(val label: String, val remote: Boolean) {
    /** Android TextToSpeech on the phone. Always available; the fallback for every other provider. */
    SYSTEM("On-device", remote = false),
    /**
     * On-device neural voice (#125), running in the app's own process. The app registers it once its
     * synthesizer is built; while it is not registered, routing falls back to [SYSTEM].
     */
    NEURAL("Neural", remote = false),
    /**
     * Self-hosted Chatterbox server (#114), registered by the app's SpeechController when its client
     * is built. Remote, so [TtsRouting.select] uses it only when it was chosen, the phone is online,
     * private mode is off and the reply may leave the phone. #125 D3 had retired it; it is one of
     * [choices] again.
     */
    CHATTERBOX("Chatterbox", remote = true);

    companion object {
        /** The providers offered as a choice in Settings, in display order. */
        val choices: List<TtsProvider> = listOf(SYSTEM, NEURAL, CHATTERBOX)

        /**
         * The provider when none is saved (#125 D2/D3): the neural voice, which routing replaces with
         * the system voice while no neural model is present or it failed.
         */
        val DEFAULT: TtsProvider = NEURAL

        /**
         * Decodes a saved provider name. A missing name is [DEFAULT]; an unknown one is [SYSTEM]. A
         * saved "CHATTERBOX" stays [CHATTERBOX] (it is the user's own choice, and it was only mapped
         * to [NEURAL] while #125 D3 had it retired). A saved "SYSTEM" is only ever written by the
         * user's own choice in Settings, so it stays [SYSTEM].
         */
        fun fromStored(v: String?): TtsProvider =
            if (v == null) DEFAULT else entries.firstOrNull { it.name == v } ?: SYSTEM
    }
}

/** How one utterance is spoken. [voice] "" = the engine's default voice. */
data class SpeechOptions(val rate: Float = 1f, val voice: String = "") {
    fun clamped(): SpeechOptions = copy(rate = TtsPrefs.clampRate(rate))
}

/** One speech engine. Implementations must be safe to [stop] from any thread. */
interface SpeechSynthesizer {
    /** Gets the engine ready (binds, loads a voice). Called once per playback before the first chunk. */
    suspend fun prepare() {}

    /**
     * Speaks [text] and returns when it has finished playing. Throws when the engine fails.
     * Cancelling the caller stops the audio.
     */
    suspend fun speak(text: String, opts: SpeechOptions)

    /** Stops any audio now. */
    fun stop()

    /**
     * False while this engine cannot speak at all (no model file, a failed load, #125 D3), so routing
     * picks the system voice instead. Must be cheap and safe from any thread.
     */
    fun available(): Boolean = true
}

/** What the shared speech player is doing. [id] names what is being read (a chat message, the overlay answer). */
sealed interface PlaybackState {
    data object Idle : PlaybackState
    data class Preparing(val id: String) : PlaybackState
    data class Speaking(val id: String) : PlaybackState
    data class Error(val id: String, val message: String) : PlaybackState

    /** True while [id] is preparing or speaking, so its control should read "Stop". */
    fun isActive(id: String): Boolean = (this is Preparing && this.id == id) || (this is Speaking && this.id == id)

    /** True while anything is preparing or speaking. */
    val busy: Boolean get() = this is Preparing || this is Speaking
}

/** Saved voice settings, decoded and clamped. */
data class TtsPrefs(
    /** Read each reply aloud as it is written (sentence by sentence, #126). Off by default everywhere (D1). */
    val autoSpeak: Boolean = false,
    val provider: TtsProvider = TtsProvider.DEFAULT,
    val rate: Float = 1f,
    /** Engine voice name; "" = the engine's default voice. */
    val voice: String = "",
    /** Android TTS engine package for the on-device voice (#127); "" = the system default engine. */
    val engine: String = "",
) {
    val options: SpeechOptions get() = SpeechOptions(rate, voice)

    companion object {
        const val MIN_RATE = 0.5f
        const val MAX_RATE = 2.0f

        fun clampRate(v: Float?): Float = if (v == null || v.isNaN()) 1f else v.coerceIn(MIN_RATE, MAX_RATE)

        /** Decodes raw stored values (any of them missing or bad) into settings. */
        fun decode(autoSpeak: Boolean?, provider: String?, rate: Float?, voice: String?, engine: String? = null): TtsPrefs = TtsPrefs(
            autoSpeak = autoSpeak ?: false,
            provider = TtsProvider.fromStored(provider),
            rate = clampRate(rate),
            voice = voice?.trim().orEmpty(),
            engine = engine?.trim().orEmpty(),
        )
    }
}

/**
 * The Android TTS engine to bind (#127). [engine] "" = the system default; [fellBack] is true when
 * a saved engine is no longer installed and the default is used instead.
 */
data class TtsEngineChoice(val engine: String, val fellBack: Boolean) {
    companion object {
        /** The saved engine when it is installed, else the system default. Never throws. */
        fun resolve(saved: String?, installed: Collection<String>): TtsEngineChoice {
            val pkg = saved?.trim().orEmpty()
            return when {
                pkg.isEmpty() -> TtsEngineChoice("", fellBack = false)
                pkg in installed -> TtsEngineChoice(pkg, fellBack = false)
                else -> TtsEngineChoice("", fellBack = true)
            }
        }

        /**
         * True when [a] and [b] name the same engine, "" (or blank) standing for [systemDefault].
         * With [systemDefault] unknown (blank), "" only matches "".
         */
        fun sameEngine(a: String?, b: String?, systemDefault: String = ""): Boolean {
            val def = systemDefault.trim()
            val x = a?.trim().orEmpty().ifEmpty { def }
            val y = b?.trim().orEmpty().ifEmpty { def }
            return x == y
        }
    }
}

/** Which provider speaks a reply. Pure, so the routing and privacy rules are tested on the JVM. */
object TtsRouting {
    /**
     * The provider to use (#125 D3 fallback: remote, then neural, then system).
     *
     * [TtsProvider.SYSTEM] stays SYSTEM. A remote choice ([TtsProvider.CHATTERBOX]) is used only when
     * it has a synthesizer in [available], the phone is [online], [privateMode] is off and the reply
     * is not [onDeviceOnly]; otherwise the neural voice is tried next. The neural voice (also when it
     * was chosen) is used only when it is in [available], else SYSTEM.
     *
     * [onDeviceOnly] is true for a reply that must never leave the phone: one answered from screen
     * text or an image (see LocalOnlyRows), whose stored row carries the "on-device only" mark. A
     * remote voice would send that text to the voice server, so it is blocked there whatever else is
     * set (Chi's standing rule, 2026-12-10).
     */
    fun select(
        preferred: TtsProvider,
        privateMode: Boolean,
        online: Boolean,
        available: Set<TtsProvider>,
        onDeviceOnly: Boolean = false,
    ): TtsProvider {
        if (preferred == TtsProvider.SYSTEM) return TtsProvider.SYSTEM
        val remoteBlocked = privateMode || !online || onDeviceOnly
        val wanted = if (preferred.remote && (preferred !in available || remoteBlocked)) TtsProvider.NEURAL else preferred
        return if (wanted in available) wanted else TtsProvider.SYSTEM
    }

    /**
     * The voice that takes over when [from] fails part-way through a reply: the neural voice after a
     * remote one when it is in [available], else the system voice. A neural or system failure ends at
     * the system voice.
     */
    fun fallback(from: TtsProvider, available: Set<TtsProvider>): TtsProvider =
        if (from.remote && TtsProvider.NEURAL in available) TtsProvider.NEURAL else TtsProvider.SYSTEM
}
