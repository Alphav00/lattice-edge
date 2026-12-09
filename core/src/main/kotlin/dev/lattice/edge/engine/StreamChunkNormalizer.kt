package dev.lattice.edge.engine

/**
 * Turns a text stream whose chunks are either deltas ("Hel", "lo") or cumulative snapshots
 * ("Hel", "Hello") into deltas. Use one instance per stream: pass each chunk to [next], emit what
 * it returns, and emit what [finish] returns when the stream ends (or fails).
 *
 * Deltas are the default, because the ML Kit Prompt API sample appends every chunk
 * (`fullResponse += newChunkReceived`). The stream counts as cumulative only on strong evidence.
 *
 * Rules (S is the latest snapshot; empty chunks change nothing):
 * - The first chunk is emitted whole and becomes S.
 * - Until the mode is known, a chunk that extends S (starts with all of S and is longer) or repeats
 *   S is held back, not emitted. Two chunks in a row that each extend S switch to
 *   [Mode.CUMULATIVE] (a repeat in between restarts the count); the second one emits only the
 *   text past what was already emitted, and the held chunks, earlier snapshots, are dropped.
 * - Any other chunk switches to [Mode.DELTA] for good: the held chunks are emitted whole, then the
 *   chunk. [finish] emits held chunks the same way when the stream ends undecided.
 * - In CUMULATIVE mode a chunk that extends S emits its new suffix. Any other chunk (a repeat, a
 *   shorter or rewritten snapshot, or plain new text) switches to DELTA for good and is emitted
 *   whole, so no chunk is ever silently dropped.
 *
 * Ambiguity that the text cannot resolve:
 * - A delta stream whose chunks each start with the whole reply so far ("a", "ab", "abc") reads as
 *   cumulative.
 * - A cumulative stream that ends after one extension ("Hel", "Hello") reads as deltas.
 * - A cumulative stream that repeats or rewrites its snapshot reads as deltas from that chunk on,
 *   which shows text twice instead of losing it.
 */
class StreamChunkNormalizer {
    enum class Mode { UNKNOWN, DELTA, CUMULATIVE }

    var mode: Mode = Mode.UNKNOWN
        private set

    /** Everything emitted so far. */
    var text: String = ""
        private set

    private var snapshot = ""
    private val held = ArrayList<String>()
    private var extensions = 0

    fun next(chunk: String): String {
        if (chunk.isEmpty()) return ""
        val out = when (mode) {
            Mode.DELTA -> chunk
            Mode.CUMULATIVE -> cumulative(chunk)
            Mode.UNKNOWN -> undecided(chunk)
        }
        text += out
        return out
    }

    /** Text still held back when the stream ends: read as deltas, so it is emitted. */
    fun finish(): String {
        if (mode != Mode.UNKNOWN || held.isEmpty()) return ""
        mode = Mode.DELTA
        val out = held.joinToString("")
        held.clear()
        text += out
        return out
    }

    private fun undecided(chunk: String): String {
        if (snapshot.isEmpty()) {
            snapshot = chunk
            return chunk
        }
        return when {
            chunk == snapshot -> {
                held += chunk
                extensions = 0
                ""
            }
            extends(snapshot, chunk) -> {
                extensions++
                snapshot = chunk
                if (extensions >= 2) {
                    mode = Mode.CUMULATIVE
                    held.clear()
                    chunk.substring(text.length)
                } else {
                    held += chunk
                    ""
                }
            }
            else -> {
                mode = Mode.DELTA
                val out = held.joinToString("") + chunk
                held.clear()
                out
            }
        }
    }

    private fun cumulative(chunk: String): String =
        if (extends(snapshot, chunk)) {
            chunk.substring(snapshot.length).also { snapshot = chunk }
        } else {
            mode = Mode.DELTA
            chunk
        }

    private fun extends(prev: String, next: String) = next.length > prev.length && next.startsWith(prev)
}
