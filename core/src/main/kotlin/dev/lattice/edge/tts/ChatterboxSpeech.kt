package dev.lattice.edge.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Saved Chatterbox server settings (#114), decoded and normalized. Secrets are not here: the
 * Cloudflare service token is the one shared with Open WebUI (D2) and the API key lives in the
 * app's SecretStore.
 */
data class ChatterboxSettings(
    val baseUrl: String = ChatterboxConfig.DEFAULT_BASE_URL,
    /** Synthesis path (D1), OpenAI-style body. */
    val speechPath: String = ChatterboxConfig.DEFAULT_SPEECH_PATH,
    val healthPath: String = ChatterboxConfig.DEFAULT_HEALTH_PATH,
    /** Voice by name (D3); "" = the server's default voice. */
    val voiceName: String = "",
) {
    companion object {
        const val MAX_VOICE_NAME = 200

        /** Blank or missing values take the defaults; paths always start with "/". */
        fun decode(baseUrl: String?, speechPath: String?, healthPath: String?, voiceName: String?): ChatterboxSettings =
            ChatterboxSettings(
                baseUrl = normalizeBaseUrl(baseUrl),
                speechPath = normalizePath(speechPath, ChatterboxConfig.DEFAULT_SPEECH_PATH),
                healthPath = normalizePath(healthPath, ChatterboxConfig.DEFAULT_HEALTH_PATH),
                voiceName = normalizeVoice(voiceName),
            )

        fun normalizeBaseUrl(v: String?): String =
            v?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: ChatterboxConfig.DEFAULT_BASE_URL

        fun normalizePath(v: String?, default: String): String {
            val t = v?.trim().orEmpty()
            if (t.isEmpty() || t == "/") return default
            return if (t.startsWith("/")) t else "/$t"
        }

        fun normalizeVoice(v: String?): String = v?.trim().orEmpty().take(MAX_VOICE_NAME)
    }
}

/** What Settings and Status show for the Chatterbox server, from a [HealthResult]. */
enum class ChatterboxStatus(
    /** Settings wording (Test connection / Save & Initialize). */
    val label: String,
    /** Status screen "Health" readout wording. */
    val statusLabel: String = label,
) {
    ONLINE("Online"),
    OFFLINE("Offline", "Offline (server down)"),
    ACCESS_DENIED("Access denied"),
    UNAUTHORIZED("Unauthorized"),
    BLOCKED_PRIVATE("Blocked by private mode"),
    NOT_CONFIGURED("Not configured"),
    TIMEOUT("Timed out", "Offline (timed out)"),
    ERROR("Server error");

    val ok: Boolean get() = this == ONLINE

    companion object {
        fun of(r: HealthResult): ChatterboxStatus = when (r) {
            ChatterboxOnline -> ONLINE
            ChatterboxFailure.Offline -> OFFLINE
            ChatterboxFailure.AccessRejected -> ACCESS_DENIED
            is ChatterboxFailure.Unauthorized -> UNAUTHORIZED
            ChatterboxFailure.BlockedPrivate -> BLOCKED_PRIVATE
            ChatterboxFailure.NotConfigured -> NOT_CONFIGURED
            ChatterboxFailure.Timeout -> TIMEOUT
            is ChatterboxFailure.HttpError, is ChatterboxFailure.BadAudio, is ChatterboxFailure.BadResponse -> ERROR
        }

        /**
         * Status header subtitle. [chatterbox] is null when Chatterbox is not the chosen voice, so
         * the header only mentions it when it matters ("Online · Chatterbox offline").
         */
        fun headerSubtitle(online: Boolean, chatterbox: ChatterboxStatus?): String {
            val base = if (online) "Online" else "Offline, on-device engines only"
            val voice = when (chatterbox) {
                null -> return base
                ONLINE -> "Chatterbox online"
                OFFLINE, TIMEOUT -> "Chatterbox offline"
                BLOCKED_PRIVATE -> "Chatterbox blocked (private mode)"
                NOT_CONFIGURED -> "Chatterbox not configured"
                ACCESS_DENIED -> "Chatterbox access denied"
                UNAUTHORIZED -> "Chatterbox unauthorized"
                ERROR -> "Chatterbox error"
            }
            return "$base · $voice"
        }
    }
}

/** Plays decoded PCM. The app's implementation is an AudioTrack with USAGE_ASSISTANT attributes. */
interface PcmSink {
    /** Plays [audio] and returns when it has finished. Cancelling the caller stops it. */
    suspend fun play(audio: PcmAudio)

    /** Stops any audio now; safe from any thread. */
    fun stop()
}

/** A typed Chatterbox failure thrown from [ChatterboxSynthesizer], so SpeechPlayer falls back to the system voice. */
class ChatterboxSpeechException(val failure: ChatterboxFailure) :
    Exception("Chatterbox: " + ChatterboxStatus.of(failure).label)

/**
 * Chatterbox as a #112 [SpeechSynthesizer] (#114). Each chunk from SpeechPlayer is cut into short
 * pieces ([maxPiece] characters, at sentence ends); the next piece is synthesized while the current
 * one plays. Every failure is thrown as a [ChatterboxSpeechException], and so is waiting more than
 * [noAudioTimeoutMs] for a piece's audio (D4), which makes SpeechPlayer hand the rest of the reply
 * to the on-device voice.
 *
 * The text goes only to [synthesize]; it is never logged or put in an exception message.
 * [SpeechOptions.voice] names an on-device voice, so the Chatterbox voice comes from [voiceName].
 */
class ChatterboxSynthesizer(
    private val synthesize: suspend (text: String, voiceName: String) -> SynthesisResult,
    private val sink: PcmSink,
    private val voiceName: () -> String = { "" },
    /** Health probe run in [prepare] (the client caches it), so a server known to be down falls back at once. */
    private val precheck: suspend () -> HealthResult = { ChatterboxOnline },
    private val noAudioTimeoutMs: Long = NO_AUDIO_TIMEOUT_MS,
    private val maxPiece: Int = MAX_PIECE,
) : SpeechSynthesizer {

    override suspend fun prepare() {
        val r = withTimeoutOrNull(noAudioTimeoutMs) { precheck() }
            ?: throw ChatterboxSpeechException(ChatterboxFailure.Timeout)
        if (r is ChatterboxFailure && blocksSpeech(r)) throw ChatterboxSpeechException(r)
    }

    override suspend fun speak(text: String, opts: SpeechOptions) {
        val pieces = SpeechText.pieces(text, maxPiece)
        if (pieces.isEmpty()) return
        val voice = voiceName()
        coroutineScope {
            var next: Deferred<SynthesisResult> = async { synthesize(pieces[0], voice) }
            for (i in pieces.indices) {
                val current = next
                val result = withTimeoutOrNull(noAudioTimeoutMs) { current.await() }
                if (result == null) {
                    current.cancel()
                    throw ChatterboxSpeechException(ChatterboxFailure.Timeout)
                }
                val audio = audioOrThrow(result)
                // Fetch the next piece while this one plays.
                if (i + 1 < pieces.size) next = async { synthesize(pieces[i + 1], voice) }
                try {
                    sink.play(audio.audio)
                } catch (e: CancellationException) {
                    sink.stop()
                    throw e
                }
            }
        }
    }

    override fun stop() = sink.stop()

    companion object {
        /** D4: fall back to the on-device voice after this long with no audio. */
        const val NO_AUDIO_TIMEOUT_MS = 8_000L

        /** Short requests come back quickly; 300 characters is a few sentences. */
        const val MAX_PIECE = 300

        /** The audio, or the typed failure thrown. */
        fun audioOrThrow(r: SynthesisResult): ChatterboxAudio = when (r) {
            is ChatterboxAudio -> r
            is ChatterboxFailure -> throw ChatterboxSpeechException(r)
        }

        /**
         * Whether a failed health probe should skip Chatterbox before speaking. An HTTP error or an
         * odd body only says the health path is wrong (it is configurable), not that speech fails.
         */
        fun blocksSpeech(f: ChatterboxFailure): Boolean = when (f) {
            is ChatterboxFailure.HttpError, is ChatterboxFailure.BadResponse, is ChatterboxFailure.BadAudio -> false
            else -> true
        }
    }
}
