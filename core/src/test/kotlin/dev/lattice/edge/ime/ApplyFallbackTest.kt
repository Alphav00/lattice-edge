package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FieldWriter against a port whose primary read (getExtractedText) returns null and only the window fallback answers. */
class ApplyFallbackTest {
    private val ed = EditorIdentity("com.app", 7)

    class NullPrimaryPort(var text: String, var cursor: Int, val editor: EditorIdentity?, var selLen: Int = 0, val reversed: Boolean = false) : FieldPort {
        val log = mutableListOf<String>()
        private var sel = 0 to 0
        override fun beginBatchEdit(): Boolean { log += "begin"; return true }
        override fun endBatchEdit(): Boolean { log += "end"; return true }
        // Primary read is null; fallback reads a +-5 window around the cursor like getTextBeforeCursor/AfterCursor.
        override fun readRange(start: Int, end: Int): String? {
            val selEnd = cursor + selLen
            val before = text.substring(maxOf(0, cursor - 5), cursor)
            val selected = text.substring(cursor, selEnd)
            val after = text.substring(selEnd, minOf(text.length, selEnd + 5))
            return if (reversed) RangeWindow.slice(start, end, selEnd, cursor, before, selected, after)
            else RangeWindow.slice(start, end, cursor, selEnd, before, selected, after)
        }
        override fun setSelection(start: Int, end: Int): Boolean { sel = start to end; log += "sel"; return true }
        override fun commitText(text: String): Boolean {
            log += "commit"; this.text = this.text.substring(0, sel.first) + text + this.text.substring(sel.second); cursor = sel.first + text.length; return true
        }
        override fun currentEditor() = editor
        val writes get() = log.count { it == "sel" || it == "commit" }
    }

    @Test fun apply_and_undo_succeed_when_primary_read_is_null_but_fallback_matches() {
        val p = NullPrimaryPort("Hello wrld today", 10, ed); val w = FieldWriter(p)
        val res = w.apply(w.approve("world", SourceRange(6, 10, "wrld", ed)), "world")
        assertTrue(res is WriteResult.Applied)
        assertEquals("Hello world today", p.text)
        assertEquals(WriteResult.Undone, w.undo((res as WriteResult.Applied).undo))
        assertEquals("Hello wrld today", p.text)
    }

    @Test fun genuine_drift_still_refuses_with_same_messages_and_no_writes() {
        val p = NullPrimaryPort("Hello WRLD today", 10, ed); val w = FieldWriter(p)
        assertEquals(WriteResult.Refused("Text changed, rerun"), w.apply(w.approve("world", SourceRange(6, 10, "wrld", ed)), "world"))
        assertEquals(0, p.writes)
    }

    @Test fun range_outside_fallback_window_refuses_instead_of_guessing() {
        val p = NullPrimaryPort("Hello wrld today and much more text", 30, ed); val w = FieldWriter(p)
        assertEquals(WriteResult.Refused("Text changed, rerun"), w.apply(w.approve("world", SourceRange(6, 10, "wrld", ed)), "world"))
        assertEquals(0, p.writes)
    }

    @Test fun undo_refuses_on_genuine_drift() {
        val p = NullPrimaryPort("Hello wrld today", 10, ed); val w = FieldWriter(p)
        val res = w.apply(w.approve("world", SourceRange(6, 10, "wrld", ed)), "world") as WriteResult.Applied
        p.text = "Hello WORLD today"
        val before = p.writes
        assertEquals(WriteResult.Refused("Text changed, can't undo"), w.undo(res.undo))
        assertEquals(before, p.writes)
    }

    @Test fun apply_succeeds_with_non_empty_and_reversed_selection() {
        listOf(false, true).forEach { rev ->
            val p = NullPrimaryPort("Hello wrld today", 6, ed, selLen = 4, reversed = rev); val w = FieldWriter(p)
            assertTrue(w.apply(w.approve("world", SourceRange(6, 10, "wrld", ed)), "world") is WriteResult.Applied)
            assertEquals("Hello world today", p.text)
        }
    }

    @Test fun drift_refuses_with_non_empty_selection() {
        val p = NullPrimaryPort("Hello WRLD today", 6, ed, selLen = 4); val w = FieldWriter(p)
        assertEquals(WriteResult.Refused("Text changed, rerun"), w.apply(w.approve("world", SourceRange(6, 10, "wrld", ed)), "world"))
        assertEquals(0, p.writes)
    }
}
