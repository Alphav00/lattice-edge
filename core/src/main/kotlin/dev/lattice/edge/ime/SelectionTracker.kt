package dev.lattice.edge.ime

/**
 * The keyboard's view of the field's selection, and the rule for when it may be trusted (#262).
 *
 * Only a selection the host app reported since the last [onStart] is returned by [selection]: one from
 * onUpdateSelection, or from onUpdateCursorAnchorInfo after the keyboard asked for an immediate cursor update
 * when it opened. EditorInfo's initial selection is only a hint for [hasSelection]: on a re-show it can be stale,
 * and the unknown-offset re-read ([RangeWindow.anchor]) must not be confirmed by a stale selection.
 */
class SelectionTracker {
    private var start = -1
    private var end = -1
    private var reported = false

    /** A field was opened or re-shown; [initialStart]/[initialEnd] are EditorInfo's hint (-1 when unknown). */
    fun onStart(initialStart: Int, initialEnd: Int) {
        set(initialStart, initialEnd)
        reported = false
    }

    /** The host reported its current selection (absolute, possibly backwards). */
    fun onReported(newStart: Int, newEnd: Int) {
        set(newStart, newEnd)
        reported = true
    }

    fun onFinish() {
        start = -1; end = -1
        reported = false
    }

    /** The absolute selection the host reported since the last [onStart], or null when none has arrived. */
    fun selection(): Pair<Int, Int>? = if (reported && start >= 0) start to end else null

    /** The best-known selection start (a hint counts; -1 when unknown), for building a range the writer re-checks. */
    val knownStart: Int get() = start

    /** The best-known selection end (a hint counts; -1 when unknown). */
    val knownEnd: Int get() = end

    /** True when the best-known selection (a hint counts) covers at least one character. */
    val hasSelection: Boolean get() = start >= 0 && end > start

    private fun set(a: Int, b: Int) {
        start = minOf(a, b); end = maxOf(a, b) // a selection can be reported backwards
    }
}
