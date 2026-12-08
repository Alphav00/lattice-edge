package dev.lattice.edge.tts

import java.util.Locale

/** Where a remote voice was when it gave up. */
enum class SpeechPhase(val label: String) {
    /** Before any request: private mode, offline, or a cached health verdict. */
    PREPARE("prepare"),
    /** Waiting for (or playing) the first piece of a chunk. */
    FIRST_PIECE("first piece"),
    /** Waiting for (or playing) a later piece. */
    LATER_PIECE("later piece"),
}

/**
 * How a remote voice (Chatterbox) did on one chunk of a reply, for the Debug panel and the Status
 * "Last reply" readout. That readout shows the latest chunk's outcome, so for a reply of several
 * chunks it reflects the last chunk. Holds timings, a failure label and a piece length only: never
 * reply text, voice names or secrets.
 */
sealed interface RemoteSpeechOutcome {
    val provider: TtsProvider

    /** The first audio of a chunk came back [latencyMs] after the chunk started. */
    data class FirstAudio(override val provider: TtsProvider, val latencyMs: Long) : RemoteSpeechOutcome

    /**
     * The remote voice failed and the on-device voice takes over: [reason] (a status label, with
     * an HTTP code where there is one) during [phase], on a piece of [pieceChars] characters (null
     * before any piece), [elapsedMs] after waiting for that piece began.
     */
    data class FellBack(
        override val provider: TtsProvider,
        val reason: String,
        val phase: SpeechPhase,
        val pieceChars: Int?,
        val elapsedMs: Long,
    ) : RemoteSpeechOutcome

    /** DebugLog kind. */
    val debugKind: String get() = when (this) {
        is FirstAudio -> "tts_first_audio"
        is FellBack -> "tts_fallback"
    }

    /** DebugLog duration: the first-audio latency, or the time waited before falling back. */
    val durationMs: Long get() = when (this) {
        is FirstAudio -> latencyMs
        is FellBack -> elapsedMs
    }

    /** DebugLog detail. */
    val debugDetail: String get() = when (this) {
        is FirstAudio -> "first audio"
        is FellBack -> buildString {
            append(reason).append(", ").append(phase.label)
            pieceChars?.let { append(", ").append(it).append(" chars") }
            append(", to ").append(TtsProvider.SYSTEM.label)
        }
    }

    /** Status readout, e.g. "Chatterbox, first audio 2.1 s" or "Fell back: Timed out on a 78-char first piece after 8.0 s". */
    fun summary(): String = when (this) {
        is FirstAudio -> "${provider.label}, first audio ${seconds(latencyMs)}"
        is FellBack -> if (pieceChars == null) {
            "Fell back: $reason before speaking"
        } else {
            "Fell back: $reason on a $pieceChars-char ${phase.label} after ${seconds(elapsedMs)}"
        }
    }

    companion object {
        private const val MAX_REASON_DETAIL = 60

        fun seconds(ms: Long): String = String.format(Locale.US, "%.1f s", ms.coerceAtLeast(0) / 1000.0)

        /** A short failure label for [f]: the status label, with the HTTP code or a fixed reason where there is one. */
        fun reason(f: ChatterboxFailure): String {
            val label = ChatterboxStatus.of(f).label
            return when (f) {
                is ChatterboxFailure.HttpError -> "$label (HTTP ${f.code})"
                is ChatterboxFailure.Unauthorized -> "$label (HTTP ${f.code})"
                is ChatterboxFailure.BadAudio -> "Bad audio (${f.reason.take(MAX_REASON_DETAIL)})"
                is ChatterboxFailure.BadResponse -> "Bad response (${f.reason.take(MAX_REASON_DETAIL)})"
                else -> label
            }
        }
    }
}
