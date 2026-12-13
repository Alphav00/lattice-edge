package dev.lattice.edge.voice

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The Hub listens while it is on screen (Chi 2026-12-13): everything said there becomes a turn in the
 * main chat. These are the pure rules behind it, tested on the JVM; the app side is HubListener.
 */
object HubVoice {
    /** Why the Hub is not listening right now, most important first. Null: listen. */
    enum class Pause { NO_PERMISSION, MUTED, NOT_VISIBLE, IN_CALL, NO_RECOGNIZER, RECOGNIZER_FAILED, SPEAKING, BUSY }

    /**
     * Whether the Hub's mic may be on. [visible] is the Hub tab being resumed (the app on screen, screen on);
     * [speaking] is Val reading aloud (half-duplex: Val never hears itself); [busy] is a chat turn running,
     * so a second voice turn never queues behind it. [failed] is the recognizer having given up (errors);
     * it clears when the Hub is opened again.
     */
    fun pause(
        granted: Boolean,
        enabled: Boolean,
        visible: Boolean,
        inCall: Boolean,
        recognizer: Boolean,
        failed: Boolean,
        speaking: Boolean,
        busy: Boolean,
    ): Pause? = when {
        !granted -> Pause.NO_PERMISSION
        !enabled -> Pause.MUTED
        !visible -> Pause.NOT_VISIBLE
        inCall -> Pause.IN_CALL
        !recognizer -> Pause.NO_RECOGNIZER
        failed -> Pause.RECOGNIZER_FAILED
        speaking -> Pause.SPEAKING
        busy -> Pause.BUSY
        else -> null
    }

    /**
     * The text to send for what was heard, or null to drop it: blank results and a lone character or
     * symbol (a cough or a click the recognizer turned into "a" or ".") are dropped.
     */
    fun accept(heard: String?): String? {
        val t = heard?.trim()?.replace(WS, " ") ?: return null
        if (t.count { it.isLetterOrDigit() } < MIN_CHARS) return null
        return t.take(MAX_CHARS)
    }

    /**
     * SpeechRecognizer's onRmsChanged value (roughly -2 dB in silence to 10 dB when speaking, not
     * calibrated) as a 0..1 level for the waveform.
     */
    fun micLevel(rmsDb: Float): Float =
        if (rmsDb.isNaN()) 0f else ((rmsDb - MIC_FLOOR_DB) / (MIC_TOP_DB - MIC_FLOOR_DB)).coerceIn(0f, 1f)

    /**
     * Loudness of [len] bytes of 16-bit little-endian PCM from [off] as 0..1 (-60 dBFS and below is 0,
     * full scale is 1). A trailing odd byte is ignored; an empty slice is 0.
     */
    fun pcmLevel(pcm: ByteArray, off: Int = 0, len: Int = pcm.size): Float {
        val start = off.coerceIn(0, pcm.size)
        val end = (start + len.coerceAtLeast(0)).coerceAtMost(pcm.size)
        val samples = (end - start) / 2
        if (samples == 0) return 0f
        var sum = 0.0
        var i = start
        repeat(samples) {
            val s = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toDouble() / 32768.0
            sum += s * s
            i += 2
        }
        val rms = sqrt(sum / samples)
        if (rms <= 0.0) return 0f
        val db = 20.0 * log10(rms)
        return ((db + 60.0) / 60.0).toFloat().coerceIn(0f, 1f)
    }

    /**
     * The level the waveform shows: the mic while listening, Val's voice while it plays, and for the
     * system voice (which gives the app no audio) a soft pulse from [pulsePhase] (radians) while speaking.
     */
    fun shown(mic: Float, speaker: Float, speaking: Boolean, pulsePhase: Float): Float {
        val heard = maxOf(mic, speaker)
        if (!speaking || speaker > 0f) return heard.coerceIn(0f, 1f)
        val pulse = 0.25f + 0.15f * kotlin.math.sin(pulsePhase)
        return maxOf(heard, pulse).coerceIn(0f, 1f)
    }

    /**
     * How long the mic stays off after Val stops speaking. "Idle" means the last sample was handed to the
     * output, not that the room is quiet: speaker latency (Bluetooth adds 150 to 300 ms), the system voice
     * reporting done a little early, and room echo can all still reach the mic. Without this gap the
     * recognizer starts on Val's last words and sends them back as a turn (Chi 2026-12-13: "she answers
     * herself like an echo").
     */
    const val ECHO_TAIL_MS = 800L

    /**
     * True when [heard] is most likely Val's own [spoken] reply picked up by the mic. A second guard behind
     * [ECHO_TAIL_MS], for echo that arrives later (a long room tail, a speaker in another room); the caller
     * only asks within [ECHO_WINDOW_MS] of Val stopping. All of these must hold:
     * - at least [ECHO_RUN] heard words appear in the reply one after another, in order;
     * - at least [ECHO_SHARE] (70 percent) of the heard words appear in the reply.
     * A real follow-up that reuses a few of the reply's words ("is the weather today sunny" after "The weather
     * today is sunny") is kept. An echo shorter than [ECHO_RUN] words is not caught here: only the tail stops it.
     */
    fun isEcho(heard: String?, spoken: String?): Boolean {
        if (heard.isNullOrBlank() || spoken.isNullOrBlank()) return false
        val said = words(heard)
        if (said.size < ECHO_RUN) return false
        val reply = words(spoken)
        val inReply = reply.toHashSet()
        if (said.count { it in inReply } < said.size * ECHO_SHARE) return false
        return longestRun(said, reply) >= ECHO_RUN
    }

    /** Longest run of consecutive words of [a] that also appears consecutively in [b]. */
    private fun longestRun(a: List<String>, b: List<String>): Int {
        var best = 0
        val prev = IntArray(b.size + 1)
        for (i in a.indices) {
            var diag = 0
            for (j in b.indices) {
                val keep = prev[j + 1]
                prev[j + 1] = if (a[i] == b[j]) diag + 1 else 0
                if (prev[j + 1] > best) best = prev[j + 1]
                diag = keep
            }
        }
        return best
    }

    private fun words(text: String): List<String> =
        WORD.findAll(text.lowercase()).map { it.value }.toList()

    private val WORD = Regex("[\\p{L}\\p{N}']+")
    const val ECHO_RUN = 4
    const val ECHO_SHARE = 0.7

    /** After this long since Val stopped, nothing heard is treated as an echo any more. */
    const val ECHO_WINDOW_MS = 10_000L

    /** Wait before restarting the recognizer after an error, doubling to a cap so a broken service never spins. */
    fun backoffMs(errorsInARow: Int): Long =
        if (errorsInARow <= 0) 0L else minOf(MAX_BACKOFF_MS, 250L shl (errorsInARow - 1).coerceAtMost(6))

    private val WS = Regex("\\s+")
    private const val MIN_CHARS = 2
    /** One spoken turn never needs more; keeps a runaway result from flooding the chat. */
    const val MAX_CHARS = 2_000
    private const val MIC_FLOOR_DB = 0f
    private const val MIC_TOP_DB = 10f
    const val MAX_BACKOFF_MS = 8_000L
}
