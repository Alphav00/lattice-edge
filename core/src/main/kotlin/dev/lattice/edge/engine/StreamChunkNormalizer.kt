package dev.lattice.edge.engine

/**
 * Turns a text stream whose chunks are either deltas ("Hel", "lo") or cumulative snapshots
 * ("Hel", "Hello") into deltas. Use one instance per stream: pass each chunk to [next], emit what
 * it returns, and emit what [finish] returns when the stream ends.
 *
 * Deltas are the default, because the ML Kit Prompt API sample appends every chunk
 * (`fullResponse += newChunkReceived`). The stream counts as cumulative only on strong evidence.
 *
 * Rules (S is the latest snapshot, N the next non-empty chunk; empty chunks change nothing):
 * - The first chunk is emitted whole.
 * - Until the mode is known, a chunk that extends S (starts with S and is longer) or repeats S is
 *   held back, not emitted. The second extension in one run of held chunks switches to
 *   [Mode.CUMULATIVE] and emits only the text past what was already emitted.
 * - A chunk that "revises" S (at least as long as S, shares a non-empty prefix with it, but does
 *   not extend it) after at least one held extension also switches to CUMULATIVE: the held
 *   extension's new text is emitted, and the revision becomes the new snapshot without
 *   being emitted, because emitted text cannot be taken back.
 * - Any other chunk switches to [Mode.DELTA] for good: the held chunks are emitted whole, then N.
 *   [finish] emits held chunks the same way when the stream ends undecided.
 * - In CUMULATIVE mode, an extension emits its new suffix. A repeat or a stale (shorter) snapshot
 *   emits nothing, and a revision becomes the new snapshot and emits nothing. Anything else is new
 *   text: the mode switches to DELTA for good and the chunk is emitted whole.
 * - Text is never emitted twice under the reading that is chosen.
 *
 * Ambiguity that the text cannot resolve: a delta stream whose chunks each start with the whole
 * reply so far ("a", "ab", "abc") reads as cumulative; a cumulative stream that ends after one
 * extension ("Hel", "Hello") reads as deltas.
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
                ""
            }
            extends(snapshot, chunk) -> {
                extensions++
                if (extensions >= 2) {
                    becomeCumulative()
                    snapshot = chunk
                    chunk.substring(text.length)
                } else {
                    held += chunk
                    snapshot = chunk
                    ""
                }
            }
            extensions >= 1 && revises(snapshot, chunk) -> {
                becomeCumulative()
                val out = snapshot.substring(text.length)
                snapshot = chunk
                out
            }
            else -> {
                mode = Mode.DELTA
                val out = held.joinToString("") + chunk
                held.clear()
                out
            }
        }
    }

    private fun becomeCumulative() {
        mode = Mode.CUMULATIVE
        held.clear()
    }

    private fun cumulative(chunk: String): String = when {
        extends(snapshot, chunk) -> chunk.substring(snapshot.length).also { snapshot = chunk }
        snapshot.startsWith(chunk) -> ""
        revises(snapshot, chunk) -> "".also { snapshot = chunk }
        else -> {
            mode = Mode.DELTA
            chunk
        }
    }

    private fun extends(prev: String, next: String) = next.length > prev.length && next.startsWith(prev)

    private fun revises(prev: String, next: String) =
        next.length >= prev.length && next != prev && prev.commonPrefixWith(next).isNotEmpty()
}
