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

    /**
     * Plausibility of a host-reported [offset] (absolute offset of the window's first char; -1 = unknown) given
     * [beforeLength] chars returned before the selection and the requested before-window [window].
     * Heuristic for misreporting hosts; it errs towards refusing. offset > 0 means the window was cut at its start,
     * so a full before-window must have come back; offset == 0 means the window starts at the field start, so it
     * cannot hold more than was requested.
     */
    fun plausible(offset: Int, beforeLength: Int, window: Int): Boolean = when {
        offset < 0 -> false
        offset == 0 -> beforeLength <= window
        else -> beforeLength >= window
    }

    /**
     * Absolute offset of the selection start inside a surrounding-text read, or null to refuse. [offset] is the
     * host-reported absolute offset of the window's first char (-1 = unknown); [beforeLength] and [selectedLength]
     * are the lengths the host returned before and inside the selection; [trackedStart]/[trackedEnd] are the
     * absolute selection the IME last got from onUpdateSelection (-1 = none).
     *
     * A known, [plausible] offset wins, as before. An unknown offset is what Android's default
     * InputConnection.getSurroundingText always reports (hosts without a real Editable), so the tracked selection
     * anchors the window instead, but only when its length matches the selection the host returned and it leaves
     * room for the text before it. The caller still compares the exact text, so a stale anchor refuses rather than
     * writes.
     */
    fun anchor(offset: Int, beforeLength: Int, selectedLength: Int, trackedStart: Int, trackedEnd: Int, window: Int): Int? {
        if (offset >= 0) return if (plausible(offset, beforeLength, window)) offset + beforeLength else null
        val a = minOf(trackedStart, trackedEnd)
        val b = maxOf(trackedStart, trackedEnd)
        if (a < 0 || b - a != selectedLength || a < beforeLength) return null
        return a
    }
}
