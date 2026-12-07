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
        val txt = conn.getExtractedText(ExtractedTextRequest(), 0)?.text ?: return null
        val s = minOf(start, end)
        val e = maxOf(start, end)
        if (s < 0 || e > txt.length) return null
        return txt.subSequence(s, e).toString()
    }

    override fun selected(): String? = ic()?.getSelectedText(0)?.toString()
    override fun before(n: Int): String? = ic()?.getTextBeforeCursor(n, 0)?.toString()
    override fun after(n: Int): String? = ic()?.getTextAfterCursor(n, 0)?.toString()
    override fun hostPackage(): String? = editor()?.packageName?.takeIf { it.isNotEmpty() }

    companion object {
        fun identity(info: EditorInfo?): EditorIdentity? = info?.let { EditorIdentity(it.packageName ?: "", it.fieldId) }
    }
}
