package dev.lattice.edge.ime

/**
 * Pure offset arithmetic for reading an absolute range out of cursor-relative reads (fallback when the host
 * returns no extracted text). The reads are laid out as InputConnection returns them: [before] ends at the
 * selection start, [selected] is the selection, [after] begins at the selection end.
 */
object RangeWindow {
    /**
     * Exact text at absolute [start, end) (either order), or null when the window does not cover it or the
     * inputs are inconsistent. Selection offsets are absolute, in either order. Never guesses.
     */
    fun slice(start: Int, end: Int, selStart: Int, selEnd: Int, before: String, selected: String, after: String): String? {
        val s = minOf(start, end)
        val e = maxOf(start, end)
        val a = minOf(selStart, selEnd)
        val b = maxOf(selStart, selEnd)
        if (s < 0 || a < 0 || selected.length != b - a) return null
        val origin = a - before.length // absolute offset of the first char of the window
        if (origin < 0) return null
        val window = before + selected + after
        if (s < origin || e > origin + window.length) return null
        return window.substring(s - origin, e - origin)
    }
}
