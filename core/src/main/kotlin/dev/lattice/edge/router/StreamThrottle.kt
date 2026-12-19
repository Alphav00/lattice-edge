package dev.lattice.edge.router

/**
 * Limits how often a streaming reply is handed to the screen (hardening r1). Engines can send several
 * tokens per frame; building the reply's text and publishing it for each one costs a copy of the whole
 * reply every time. [due] says yes at most once per [intervalMs]; the caller still publishes at once on
 * any event that is not a token, so the end of a reply, a tool call or a fallback is never held back.
 */
class StreamThrottle(
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var last = Long.MIN_VALUE

    /** True when at least [intervalMs] has passed since the last time this said true (the first call says true). */
    fun due(): Boolean {
        val now = clock()
        if (last != Long.MIN_VALUE && now - last < intervalMs) return false
        last = now
        return true
    }

    /** Counts a publish made for another reason, so the next token waits a full interval after it. */
    fun mark() { last = clock() }

    companion object {
        /** About two frames at 60 Hz: the text still reads as live, at a fraction of the copies. */
        const val DEFAULT_INTERVAL_MS = 33L
    }
}
