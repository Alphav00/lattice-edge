package dev.lattice.edge.tts

/**
 * Text-to-speech (#112): the provider-agnostic layer shared by Chat and the overlay. The Android
 * engine lives in :app (AndroidTts); the neural voice plugs in as one more [SpeechSynthesizer].
 *
 * The order is the on-device neural voice, then the system voice. Both run on the phone: no reply text
 * is ever sent to a voice server (Chatterbox was removed with N2).
 */
enum class TtsProvider(val label: String) {
    /** Android TextToSpeech on the phone. Always available; the fallback for the neural voice. */
    SYSTEM("On-device"),
    /**
     * On-device neural voice (#125), running in the app's own process. The app registers it once its
     * synthesizer is built; while it is not registered, routing falls back to [SYSTEM].
     */
    NEURAL("Neural");

    companion object {
        /** The providers offered as a choice in Settings, in display order. */
        val choices: List<TtsProvider> = listOf(SYSTEM, NEURAL)

        /**
         * The provider when none is saved (#125 D2/D3): the neural voice, which routing replaces with
         * the system voice while no neural model is present or it failed.
         */
        val DEFAULT: TtsProvider = NEURAL

        /**
         * Decodes a saved provider name. A missing name, and the retired "CHATTERBOX" choice, are [DEFAULT];
         * any other unknown name is [SYSTEM]. A saved "SYSTEM" is only ever written by the user's own choice
         * in Settings, so it stays [SYSTEM].
         */
        fun fromStored(v: String?): TtsProvider = when (v) {
            null, "CHATTERBOX" -> DEFAULT
            else -> entries.firstOrNull { it.name == v } ?: SYSTEM
        }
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

/** Which provider speaks a reply. Pure, so the routing rules are tested on the JVM. */
object TtsRouting {
    /**
     * The provider to use: [TtsProvider.SYSTEM] stays SYSTEM. The neural voice is used only when it is in
     * [available], else SYSTEM.
     */
    fun select(preferred: TtsProvider, available: Set<TtsProvider>): TtsProvider =
        if (preferred == TtsProvider.SYSTEM) TtsProvider.SYSTEM
        else if (preferred in available) preferred else TtsProvider.SYSTEM

    /** The voice that takes over when [from] fails part-way through a reply: always the system voice. */
    @Suppress("UNUSED_PARAMETER")
    fun fallback(from: TtsProvider): TtsProvider = TtsProvider.SYSTEM
}
