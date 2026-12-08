package dev.lattice.edge.ime

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** InputConnection adapter for [FieldWriter], [RefineSession] and scope reads (spec 2.1 FieldReader). */
class FieldPortImpl(private val ic: () -> InputConnection?, private val editor: () -> EditorIdentity?) : RefinePort {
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
     * to its text and the text's absolute offset in the editor (-1 = unknown, then refuse). No write, no selection move.
     */
    private fun readViaSurroundingText(conn: InputConnection, start: Int, end: Int): String? {
        val st = conn.getSurroundingText(WINDOW, WINDOW, 0) ?: return null
        val offset = st.offset
        val text = st.text.toString()
        val a = minOf(st.selectionStart, st.selectionEnd)
        val b = maxOf(st.selectionStart, st.selectionEnd)
        if (a < 0 || b > text.length) return null
        if (!RangeWindow.plausible(offset, a, WINDOW)) return null
        return RangeWindow.slice(start, end, offset + a, offset + b, text.substring(0, a), text.substring(a, b), text.substring(b))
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
