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

    /**
     * A host with no extracted text and Android's default getSurroundingText (offset -1). The IME's tracked selection
     * ([tracked]) can be stale; the host's [cursor] is the truth. Reads go through [RangeWindow.readSurrounding].
     */
    class UnknownOffsetPort(
        var text: String, var cursor: Int, var tracked: Int, val editor: EditorIdentity?,
        val window: Int = 8192, val selLen: Int = 0, val cap: Int = Int.MAX_VALUE,
        var trackedLen: Int = selLen, val updateOnCommit: Boolean = true,
    ) : FieldPort {
        var writes = 0
        private var sel = 0 to 0
        override fun beginBatchEdit() = true
        override fun endBatchEdit() = true
        override fun readRange(start: Int, end: Int): String? {
            // The host returns at most min(window, cap) chars before the selection (cap = a host that silently caps).
            val from = maxOf(0, cursor - minOf(window, cap))
            val selEnd = cursor + selLen
            val st = text.substring(from, minOf(text.length, selEnd + window))
            return RangeWindow.readSurrounding(start, end, -1, st, cursor - from, selEnd - from, tracked, tracked + trackedLen, window)
        }
        override fun setSelection(start: Int, end: Int): Boolean { sel = start to end; writes++; return true }
        override fun commitText(text: String): Boolean {
            writes++
            val s = sel.first.coerceIn(0, this.text.length); val e = sel.second.coerceIn(s, this.text.length)
            this.text = this.text.substring(0, s) + text + this.text.substring(e); cursor = s + text.length
            if (updateOnCommit) { tracked = cursor; trackedLen = 0 }
            return true
        }
        override fun currentEditor() = editor
    }

    @Test fun unknown_offset_apply_and_undo_succeed_when_tracked_selection_is_current() {
        val p = UnknownOffsetPort("One. Two thre.", 14, 14, ed); val w = FieldWriter(p)
        val res = w.apply(w.approve("Two three.", SourceRange(5, 14, "Two thre.", ed)), "Two three.")
        assertTrue(res is WriteResult.Applied)
        assertEquals("One. Two three.", p.text)
        assertEquals(WriteResult.Undone, w.undo((res as WriteResult.Applied).undo))
        assertEquals("One. Two thre.", p.text)
    }

    @Test fun unknown_offset_stale_tracked_selection_refuses_and_writes_nothing() {
        // The reviewer's case: true cursor 15, tracked cursor stale at 26, range built from the stale cursor.
        // The scope reader reads "Two three." before the host's cursor and places it at the stale cursor: 16..26.
        val p = UnknownOffsetPort("One. Two three. Four five.", 15, 26, ed); val w = FieldWriter(p)
        assertEquals(
            WriteResult.Refused("Text changed, rerun"),
            w.apply(w.approve("Two three!", SourceRange(16, 26, "Two three.", ed)), "Two three!"),
        )
        assertEquals(0, p.writes)
        assertEquals("One. Two three. Four five.", p.text)
    }

    @Test fun unknown_offset_long_field_refuses_instead_of_guessing() {
        val p = UnknownOffsetPort("ab".repeat(20) + " tail", 45, 45, ed, window = 16); val w = FieldWriter(p)
        assertEquals(WriteResult.Refused("Text changed, rerun"), w.apply(w.approve("TAIL", SourceRange(41, 45, "tail", ed)), "TAIL"))
        assertEquals(0, p.writes)
    }

    @Test fun unknown_offset_selection_applies_when_tracked_matches() {
        val p = UnknownOffsetPort("One. Two thre. End", 5, 5, ed, selLen = 9); val w = FieldWriter(p)
        assertTrue(w.apply(w.approve("Two three.", SourceRange(5, 14, "Two thre.", ed)), "Two three.") is WriteResult.Applied)
        assertEquals("One. Two three. End", p.text)
    }

    @Test fun unknown_offset_capped_host_refuses() {
        // The host returns only 10 chars before a cursor at 30: the window does not start at the field start.
        val p = UnknownOffsetPort("0123456789abcdefghij0123 tail.", 30, 30, ed, cap = 10); val w = FieldWriter(p)
        assertEquals(WriteResult.Refused("Text changed, rerun"), w.apply(w.approve("TAIL.", SourceRange(25, 30, "tail.", ed)), "TAIL."))
        assertEquals(0, p.writes)
    }

    @Test fun unknown_offset_stale_cursor_while_host_has_a_selection_refuses() {
        // Host selection 9..14 ("three"), tracked still a cursor at 9: lengths disagree.
        val p = UnknownOffsetPort("One. Two three. Four five.", 9, 9, ed, selLen = 5, trackedLen = 0); val w = FieldWriter(p)
        assertEquals(WriteResult.Refused("Text changed, rerun"), w.apply(w.approve("Two.", SourceRange(5, 9, "Two ", ed)), "Two."))
        assertEquals(0, p.writes)
    }

    @Test fun unknown_offset_undo_before_the_selection_update_refuses() {
        val p = UnknownOffsetPort("One. Two thre.", 14, 14, ed, updateOnCommit = false); val w = FieldWriter(p)
        val res = w.apply(w.approve("Two three.", SourceRange(5, 14, "Two thre.", ed)), "Two three.") as WriteResult.Applied
        val before = p.writes
        assertEquals(WriteResult.Refused("Text changed, can't undo"), w.undo(res.undo))
        assertEquals(before, p.writes)
        assertEquals("One. Two three.", p.text)
    }
}
