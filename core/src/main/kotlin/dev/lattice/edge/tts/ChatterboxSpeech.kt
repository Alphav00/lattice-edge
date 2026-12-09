package dev.lattice.edge.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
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
    /**
     * Starts a new chunk: clears an earlier [stop], so a stop is only ever forgotten here and never
     * in the middle of a chunk's pieces.
     */
    fun begin() {}

    /**
     * Plays [audio]. With [last] true it returns once the audio has been heard and the output is
     * released. With [last] false the output stays open so the next piece follows with no gap, and
     * this may return while the end of [audio] is still in the output buffer; the caller then ends
     * with a [last] piece, [finish] or [stop]. Cancelling the caller stops it and releases the output.
     */
    suspend fun play(audio: PcmAudio, last: Boolean = true)

    /** Lets audio already written play out, then releases the output. Does nothing when none is open. */
    suspend fun finish() {}

    /** Stops any audio now and releases an idle output; safe from any thread. */
    fun stop()
}

/**
 * A typed Chatterbox failure thrown from [ChatterboxSynthesizer], so SpeechPlayer falls back to the
 * system voice. [remaining] is the part of the chunk not yet played (the failed piece and everything
 * after it), so the fallback does not repeat what was already heard. It is never in [message].
 */
class ChatterboxSpeechException(
    val failure: ChatterboxFailure,
    val remaining: String? = null,
    cause: Throwable? = null,
) : Exception("Chatterbox: " + ChatterboxStatus.of(failure).label, cause)

/**
 * Chatterbox as a #112 [SpeechSynthesizer] (#114). Each chunk from SpeechPlayer is cut into pieces
 * at sentence ends that grow ([SpeechText.growingSizes]: a short first piece of at most 80
 * characters, cut at a clause if need be, so the first audio comes back quickly, then 200, then
 * [maxPiece]); the next piece is
 * synthesized while the current one plays, and the pieces of a chunk share one audio output so there
 * is no gap between them.
 *
 * D4: one [noAudioTimeoutMs] deadline runs from the start of a chunk to its first audio and covers
 * both the health probe and the first synthesis, which run at the same time. A probe that says the
 * server is down, blocked or refusing drops the synthesis result. After that, a later piece times out
 * once there has been [noAudioTimeoutMs] of silence: the wait allows for the audio already written
 * and still to be heard (the sink may return while it is buffered), plus [noAudioTimeoutMs]. Every
 * failure is thrown as a [ChatterboxSpeechException] carrying the unplayed text, which SpeechPlayer
 * hands to the on-device voice.
 *
 * Each chunk's outcome goes to [report]: the first-audio latency (time to the first audio, reported
 * once the sink has played it without error), or the failure label, phase, piece length and time
 * waited. A chunk reports at most one of each, and never a first audio when its first piece failed. The text goes only to [synthesize]; it is never logged, reported or put in
 * an exception message.
 * [SpeechOptions.voice] names an on-device voice, so the Chatterbox voice comes from [voiceName].
 */
class ChatterboxSynthesizer(
    private val synthesize: suspend (text: String, voiceName: String) -> SynthesisResult,
    private val sink: PcmSink,
    private val voiceName: () -> String = { "" },
    /**
     * Health probe run alongside the first synthesis of each chunk. The client caches it (a timed-out
     * probe included), so a server known to be down falls back at once.
     */
    private val precheck: suspend () -> HealthResult = { ChatterboxOnline },
    /**
     * The client's fresh cached health verdict, read without suspending (null: none). A cached
     * verdict that blocks speech fails [prepare] and [speak] before any request is sent.
     */
    private val cachedHealth: () -> HealthResult? = { null },
    /**
     * Cheap, non-suspending reasons not to try at all (private mode, no network); null: go ahead.
     * Checked in [prepare] so SpeechPlayer falls back before it takes audio focus.
     */
    private val quickGate: () -> ChatterboxFailure? = { null },
    private val noAudioTimeoutMs: Long = NO_AUDIO_TIMEOUT_MS,
    private val maxPiece: Int = MAX_PIECE,
    /** Milliseconds on a monotonic clock; the same time base as the coroutine delays (virtual in tests). */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Diagnostics for each chunk (never text); exceptions it throws are ignored. */
    private val report: (RemoteSpeechOutcome) -> Unit = {},
) : SpeechSynthesizer {

    /**
     * Fails at once, with no network use, when Chatterbox cannot speak now: private mode, offline, or
     * a cached health verdict that blocks speech. SpeechPlayer then uses the system voice from the
     * start, before audio focus is taken.
     */
    override suspend fun prepare() {
        try {
            quickGate()?.let { throw ChatterboxSpeechException(it) }
            cachedHealth()?.let { checkHealth(it) }
        } catch (e: ChatterboxSpeechException) {
            emit(RemoteSpeechOutcome.FellBack(TtsProvider.CHATTERBOX, RemoteSpeechOutcome.reason(e.failure), SpeechPhase.PREPARE, null, 0))
            throw e
        }
    }

    override suspend fun speak(text: String, opts: SpeechOptions) {
        val pieces = SpeechText.pieces(text, SpeechText.growingSizes(maxPiece))
        if (pieces.isEmpty()) return
        val voice = voiceName()
        sink.begin()
        // Index of the piece being fetched or played; everything before it has been played.
        var at = 0
        fun rest(): String = if (at == 0) text else pieces.drop(at).joinToString(" ")
        val start = clock()
        // When waiting for the current piece began, and when the audio written so far ends.
        var waitFrom = start
        var audioEnd = start
        fun fellBack(f: ChatterboxFailure) = emit(
            RemoteSpeechOutcome.FellBack(
                TtsProvider.CHATTERBOX, RemoteSpeechOutcome.reason(f),
                if (at == 0) SpeechPhase.FIRST_PIECE else SpeechPhase.LATER_PIECE,
                pieces.getOrNull(at)?.length, clock() - waitFrom,
            ),
        )
        try {
            coroutineScope {
                // A fresh cached verdict that blocks speech ends the chunk before any request (the real
                // probe suspends on settings even when cached, so it cannot be relied on for this).
                cachedHealth()?.let { checkHealth(it) }
                // Undispatched: a probe that answers without suspending is known before synthesis too.
                val health = async(start = CoroutineStart.UNDISPATCHED) { precheck() }
                if (health.isCompleted) checkHealth(health.await())
                var next: Deferred<SynthesisResult> = async { synthesize(pieces[0], voice) }
                for (i in pieces.indices) {
                    at = i
                    val current = next
                    // A later piece gets the audio still to be heard plus the no-audio allowance, so
                    // the deadline counts from when the speaker goes quiet, not from the last write.
                    if (i > 0) waitFrom = clock()
                    val allowance = if (i == 0) noAudioTimeoutMs else (audioEnd - waitFrom).coerceAtLeast(0) + noAudioTimeoutMs
                    val audio = withTimeoutOrNull(allowance) {
                        if (i == 0) firstAudio(health, current) else audioOrThrow(current.await())
                    } ?: throw ChatterboxSpeechException(ChatterboxFailure.Timeout)
                    // Latency is to when the first audio came back; it is reported only once the sink
                    // has taken it, so a play failure reports a fallback and never a first audio too.
                    val latency = clock() - start
                    // Fetch the next piece while this one plays.
                    val last = i + 1 == pieces.size
                    if (!last) next = async { synthesize(pieces[i + 1], voice) }
                    // This piece is heard after whatever is still buffered.
                    audioEnd = maxOf(clock(), audioEnd) + audio.audio.durationMs
                    sink.play(audio.audio, last)
                    if (i == 0) emit(RemoteSpeechOutcome.FirstAudio(TtsProvider.CHATTERBOX, latency))
                }
                at = pieces.size
                // A probe still in flight is not waited for (or cached) once speech has finished.
                health.cancel()
            }
        } catch (e: CancellationException) {
            sink.stop()
            throw e
        } catch (e: ChatterboxSpeechException) {
            fellBack(e.failure)
            // Let the pieces already written play out before the fallback voice takes over.
            runCatching { sink.finish() }
            throw ChatterboxSpeechException(e.failure, rest())
        } catch (e: Exception) {
            // Anything else (an audio output failure, say) still hands over only the unplayed text.
            val failure = ChatterboxFailure.BadAudio("playback failed")
            fellBack(failure)
            runCatching { sink.finish() }
            throw ChatterboxSpeechException(failure, rest(), e)
        }
    }

    private fun emit(o: RemoteSpeechOutcome) {
        runCatching { report(o) }
    }

    /**
     * Audio for the first piece: a synthesis failure ends it at once; audio is used only once the
     * health probe has not said the server is down, blocked or refusing.
     */
    private suspend fun firstAudio(health: Deferred<HealthResult>, first: Deferred<SynthesisResult>): ChatterboxAudio {
        select<Unit> {
            health.onAwait {}
            first.onAwait {}
        }
        if (first.isCompleted) {
            val r = first.await()
            if (r is ChatterboxFailure) throw ChatterboxSpeechException(r)
        }
        checkHealth(health.await())
        return audioOrThrow(first.await())
    }

    private fun checkHealth(h: HealthResult) {
        if (h is ChatterboxFailure && blocksSpeech(h)) throw ChatterboxSpeechException(h)
    }

    override fun stop() = sink.stop()

    companion object {
        /** D4: fall back to the on-device voice after this long with no audio (health probe included). */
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
