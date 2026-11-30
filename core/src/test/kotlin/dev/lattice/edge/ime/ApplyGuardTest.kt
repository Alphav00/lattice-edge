package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApplyGuardTest {
    private val ed = EditorIdentity("com.app", 7)

    class FakePort(var text: String, var editor: EditorIdentity?) : FieldPort {
        val log = mutableListOf<String>()
        var failSel = false; var failCommit = false
        var depth = 0
        private var sel = 0 to 0
        override fun beginBatchEdit(): Boolean { depth++; log += "begin"; return true }
        override fun endBatchEdit(): Boolean { depth--; log += "end"; return true }
        override fun readRange(start: Int, end: Int) = if (end <= text.length) text.substring(start, end) else null
        override fun setSelection(start: Int, end: Int): Boolean { check(depth > 0); sel = start to end; log += "sel"; return !failSel }
        override fun commitText(text: String): Boolean {
            check(depth > 0); log += "commit"; if (failCommit) return false
            this.text = this.text.substring(0, sel.first) + text + this.text.substring(sel.second); return true
        }
        override fun currentEditor() = editor
        val writes get() = log.count { it == "sel" || it == "commit" }
    }

    @Test fun match_applies_with_one_batch_and_undo_restores() {
        val p = FakePort("Hello wrld today", ed); val w = FieldWriter(p)
        val r = SourceRange(6, 10, "wrld", ed)
        val res = w.apply(w.approve("world", r), "world")
        assertTrue(res is WriteResult.Applied)
        assertEquals("Hello world today", p.text)
        assertEquals(listOf("begin", "sel", "commit", "end"), p.log)
        assertEquals(WriteResult.Undone, w.undo((res as WriteResult.Applied).undo))
        assertEquals("Hello wrld today", p.text)
    }

    @Test fun changed_text_or_offsets_or_editor_refused_zero_writes() {
        val r = SourceRange(6, 10, "wrld", ed)
        listOf(FakePort("Hello WRLD today", ed), FakePort("Hi wrld", ed), FakePort("Hello wrld today", EditorIdentity("com.app", 8))).forEach { p ->
            val w = FieldWriter(p)
            assertTrue(w.apply(w.approve("world", r), "world") is WriteResult.Refused)
            assertEquals(0, p.writes)
        }
    }

    @Test fun unresolvable_offsets_refused() {
        val p = FakePort("abc", ed); val w = FieldWriter(p)
        assertTrue(w.apply(w.approve("x", null), "x") is WriteResult.Refused)
        assertEquals(0, p.writes)
        val scope = ScopeReader.resolve(null, "abc", "", 100, -1, -1, ed)
        assertTrue(scope is ScopeReader.Result.Refused)
    }

    @Test fun approval_single_use_cycle_invalidates_hash_mismatch() {
        val p = FakePort("aaa bbb", ed); val w = FieldWriter(p)
        val r = SourceRange(0, 3, "aaa", ed)
        val a1 = w.approve("ccc", r)
        assertTrue(w.apply(a1, "ddd") is WriteResult.Refused) // hash mismatch (also consumes nothing written)
        val a2 = w.approve("ccc", r); w.invalidate()
        assertTrue(w.apply(a2, "ccc") is WriteResult.Refused) // cycle
        val a3 = w.approve("ccc", r)
        assertTrue(w.apply(a3, "ccc") is WriteResult.Applied)
        assertTrue(w.apply(a3, "ccc") is WriteResult.Refused) // reuse
        assertEquals(2, p.writes)
    }

    @Test fun undo_refused_when_changed_or_missing_or_reused() {
        val p = FakePort("aaa bbb", ed); val w = FieldWriter(p)
        val u = (w.apply(w.approve("ccc", SourceRange(0, 3, "aaa", ed)), "ccc") as WriteResult.Applied).undo
        p.text = "cxc bbb"
        assertTrue(w.undo(u) is WriteResult.Refused)
        assertTrue(w.undo(null) is WriteResult.Refused)
        assertTrue(w.undo(u) is WriteResult.Refused)
        val p2 = FakePort("aaa", ed); val w2 = FieldWriter(p2)
        val u2 = (w2.apply(w2.approve("b", SourceRange(0, 3, "aaa", ed)), "b") as WriteResult.Applied).undo
        p2.editor = EditorIdentity("other", 1)
        assertTrue(w2.undo(u2) is WriteResult.Refused)
        val u3w = FieldWriter(FakePort("aaa", ed))
        val u3 = (u3w.apply(u3w.approve("b", SourceRange(0, 3, "aaa", ed)), "b") as WriteResult.Applied).undo
        u3w.invalidate() // onStartInputView clears undo
        assertTrue(u3w.undo(u3) is WriteResult.Refused)
    }

    @Test fun failed_write_refused_and_no_undo_minted() {
        for (which in listOf("sel", "commit")) {
            val p = FakePort("aaa", ed).apply { if (which == "sel") failSel = true else failCommit = true }
            val w = FieldWriter(p)
            val res = w.apply(w.approve("b", SourceRange(0, 3, "aaa", ed)), "b")
            assertTrue(res is WriteResult.Refused)
            assertEquals("end", p.log.last())
        }
    }
}
