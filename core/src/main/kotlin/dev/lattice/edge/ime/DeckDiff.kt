package dev.lattice.edge.ime

/**
 * The diff the keyboard deck shows, cached for the text it was built from.
 *
 * A reply changes the deck text on almost every token. [DiffEngine.diff] over a long answer can
 * build a large table, so the deck must not run it per frame (#290). While [streaming] is true the
 * deck shows plain text, and this returns no spans without a diff call. When the stream ends, the
 * first call computes the diff once; later calls with the same text reuse it.
 *
 * UI-thread only. [diff] is a seam for tests that count calls.
 */
class DeckDiff(private val diff: (String, String) -> List<DiffSpan> = DiffEngine::diff) {
    private var cachedOld: String? = null
    private var cachedNew: String? = null
    private var cached: List<DiffSpan> = emptyList()

    fun spans(old: String, new: String?, streaming: Boolean): List<DiffSpan> {
        if (streaming || new == null) return emptyList()
        if (old == cachedOld && new == cachedNew) return cached
        return diff(old, new).also {
            cachedOld = old
            cachedNew = new
            cached = it
        }
    }
}
