package dev.lattice.edge.engine

/**
 * Turns a text stream whose chunks are either deltas ("Hel", "lo") or cumulative snapshots
 * ("Hel", "Hello") into deltas. Use one instance per stream; [next] returns the text to emit.
 *
 * The mode is not known up front, so it is read from the stream and then locked:
 * - Empty chunks never change anything.
 * - The first non-empty chunk is emitted whole.
 * - The next chunk that differs from the text so far decides. If it starts with all of the text
 *   so far and is longer, the stream is [Mode.CUMULATIVE] and only the new suffix is emitted.
 *   Anything else makes it [Mode.DELTA] and the chunk is emitted whole.
 * - Before the mode is known, a chunk equal to the text so far is held back. A DELTA decision
 *   emits the held repeats (the model really repeated itself); a CUMULATIVE decision drops them
 *   (an unchanged snapshot). If the stream ends undecided, the held repeats are dropped.
 * - In DELTA mode every chunk is emitted whole, even one that begins like earlier text or
 *   repeats the previous chunk.
 * - In CUMULATIVE mode a chunk that extends the text emits only its suffix, and an unchanged or
 *   shorter snapshot emits nothing. A chunk that does not start with the text so far shows the
 *   guess was wrong: the mode switches to DELTA for good and the chunk is emitted whole.
 *
 * Ambiguity that cannot be resolved from the text: when the second distinct chunk of a delta
 * stream starts with the whole first chunk ("ha" then "hah"), it reads as CUMULATIVE and only its
 * suffix is emitted. A cumulative stream does this on every chunk, so that reading is chosen.
 */
class StreamChunkNormalizer {
    enum class Mode { UNKNOWN, DELTA, CUMULATIVE }

    var mode: Mode = Mode.UNKNOWN
        private set

    /** Everything emitted so far. */
    var text: String = ""
        private set

    private var heldRepeats = 0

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

    private fun undecided(chunk: String): String {
        if (text.isEmpty()) return chunk
        return when {
            chunk == text -> {
                heldRepeats++
                ""
            }
            chunk.length > text.length && chunk.startsWith(text) -> {
                mode = Mode.CUMULATIVE
                heldRepeats = 0
                chunk.substring(text.length)
            }
            else -> {
                mode = Mode.DELTA
                val held = text.repeat(heldRepeats)
                heldRepeats = 0
                held + chunk
            }
        }
    }

    private fun cumulative(chunk: String): String = when {
        chunk.length > text.length && chunk.startsWith(text) -> chunk.substring(text.length)
        text.startsWith(chunk) -> ""
        else -> {
            mode = Mode.DELTA
            chunk
        }
    }
}
