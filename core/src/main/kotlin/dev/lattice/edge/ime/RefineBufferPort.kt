package dev.lattice.edge.ime

/**
 * A refine port over one string the host already holds.
 *
 * This is the shape of a selection action: the platform hands the processor the text that was
 * selected, and the processed text goes back the same way. There is no field around it, so
 * [before] and [after] are null and only the selection is in scope.
 */
class RefineBufferPort(
    private val buffer: String,
    private val editor: EditorIdentity = EditorIdentity("", 0),
) : RefinePort {
    /** What a write would put into the field. The host sends this back to the platform. */
    var committed: String? = null
        private set

    override fun beginBatchEdit() = true
    override fun endBatchEdit() = true
    override fun currentEditor(): EditorIdentity? = editor
    override fun selected(): String? = buffer
    override fun before(n: Int): String? = null
    override fun after(n: Int): String? = null
    override fun hostPackage(): String? = null

    override fun readRange(start: Int, end: Int): String? =
        if (start < 0 || end < start || end > buffer.length) null else buffer.substring(start, end)

    override fun setSelection(start: Int, end: Int) = start == 0 && end == buffer.length

    override fun commitText(text: String): Boolean {
        committed = text
        return true
    }
}
