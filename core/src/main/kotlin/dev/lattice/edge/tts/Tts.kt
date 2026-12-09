package dev.lattice.edge.tts

/**
 * Text-to-speech (#112): the provider-agnostic layer shared by Chat and the overlay. The Android
 * engine lives in :app (AndroidTts); a remote provider such as Chatterbox (#114) plugs in as one
 * more [SpeechSynthesizer] under its [TtsProvider].
 */
enum class TtsProvider(val label: String, val remote: Boolean) {
    /** Android TextToSpeech on the phone. Always available; the fallback for every other provider. */
    SYSTEM("On-device", remote = false),
    /** Self-hosted Chatterbox server (#114), registered by the app's SpeechController when its client is built. */
    CHATTERBOX("Chatterbox", remote = true);

    companion object {
        fun fromStored(v: String?): TtsProvider = entries.firstOrNull { it.name == v } ?: SYSTEM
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
    /** Read each finished reply aloud. Off by default everywhere (D1). */
    val autoSpeak: Boolean = false,
    val provider: TtsProvider = TtsProvider.SYSTEM,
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

/** Which provider speaks a reply. Pure, so the privacy rules are tested on the JVM. */
object TtsRouting {
    /**
     * The provider to use. A remote provider is used only when it was chosen, it has a synthesizer,
     * the phone is online and private mode is off (D3: private text never leaves the phone, but the
     * on-device voice is still allowed). Everything else falls back to [TtsProvider.SYSTEM].
     */
    fun select(preferred: TtsProvider, privateMode: Boolean, online: Boolean, available: Set<TtsProvider>): TtsProvider = when {
        preferred == TtsProvider.SYSTEM -> TtsProvider.SYSTEM
        preferred !in available -> TtsProvider.SYSTEM
        preferred.remote && (privateMode || !online) -> TtsProvider.SYSTEM
        else -> preferred
    }
}
