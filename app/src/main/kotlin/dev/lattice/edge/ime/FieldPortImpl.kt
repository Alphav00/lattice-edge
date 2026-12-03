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

    /** Reads [start,end) via extracted text; null if the editor can't provide it (U11). */
    override fun readRange(start: Int, end: Int): String? {
        val et = ic()?.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = end + 1 }, 0) ?: return null
        val txt = et.text ?: return null
        val s = start - et.startOffset; val e = end - et.startOffset
        if (s < 0 || e > txt.length || s > e) return null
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
