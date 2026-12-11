package dev.lattice.edge.ime

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** InputConnection adapter for [FieldWriter], [RefineSession] and scope reads (spec 2.1 FieldReader). */
class FieldPortImpl(
    private val ic: () -> InputConnection?,
    private val editor: () -> EditorIdentity?,
    /** The absolute selection last reported by onUpdateSelection (start to end), or null when none is known. */
    private val selection: () -> Pair<Int, Int>? = { null },
) : RefinePort {
    override fun beginBatchEdit() = ic()?.beginBatchEdit() ?: false
    override fun endBatchEdit() = ic()?.endBatchEdit() ?: false
    override fun currentEditor() = editor()
    override fun setSelection(start: Int, end: Int) = ic()?.setSelection(start, end) ?: false
    override fun commitText(text: String) = ic()?.commitText(text, 1) ?: false

    override fun readRange(start: Int, end: Int): String? {
        val conn = ic() ?: return null
        val txt = conn.getExtractedText(ExtractedTextRequest(), 0)?.text ?: return readViaSurroundingText(conn, start, end)
        val s = minOf(start, end)
        val e = maxOf(start, end)
        if (s < 0 || e > txt.length) return null
        return txt.subSequence(s, e).toString()
    }

    /**
     * Read-only fallback for hosts that return no extracted text. SurroundingText gives the selection relative
     * to its text and the text's absolute offset in the editor. When the host reports the offset as unknown (-1,
     * as Android's default getSurroundingText always does), only a window that provably starts at the field start,
     * confirmed by the selection last reported by onUpdateSelection, is read ([RangeWindow.anchor]); anything else
     * refuses. No write, no selection move.
     */
    private fun readViaSurroundingText(conn: InputConnection, start: Int, end: Int): String? {
        val st = conn.getSurroundingText(WINDOW, WINDOW, 0) ?: return null
        val tracked = selection()
        return RangeWindow.readSurrounding(
            start, end, st.offset, st.text.toString(), st.selectionStart, st.selectionEnd,
            tracked?.first ?: -1, tracked?.second ?: -1, WINDOW,
        )
    }

    override fun selected(): String? = ic()?.getSelectedText(0)?.toString()
    override fun before(n: Int): String? = ic()?.getTextBeforeCursor(n, 0)?.toString()
    override fun after(n: Int): String? = ic()?.getTextAfterCursor(n, 0)?.toString()
    override fun hostPackage(): String? = editor()?.packageName?.takeIf { it.isNotEmpty() }

    companion object {
        private const val WINDOW = 8192

        fun identity(info: EditorInfo?): EditorIdentity? = info?.let { EditorIdentity(it.packageName ?: "", it.fieldId) }
    }
}
