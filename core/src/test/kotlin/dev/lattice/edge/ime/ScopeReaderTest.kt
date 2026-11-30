package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopeReaderTest {
    private val ed = EditorIdentity("p", 1)

    @Test fun selection_wins() {
        val r = ScopeReader.resolve("cat", "the ", " sat", 100, 4, 7, ed) as ScopeReader.Result.Ok
        assertEquals(SourceRange(4, 7, "cat", ed), r.range)
    }
    @Test fun current_sentence_mid_paragraph() {
        val before = "One two. Three fo"; val after = "ur five. Six."
        val r = ScopeReader.resolve(null, before, after, 100, before.length, before.length, ed) as ScopeReader.Result.Ok
        assertEquals("Three four five.", r.range.text)
        assertEquals(9, r.range.start)
    }
    @Test fun null_read_refused() {
        assertTrue(ScopeReader.resolve(null, null, "x", 100, 0, 0, ed) is ScopeReader.Result.Refused)
    }
    @Test fun partial_read_without_boundary_refused() {
        // Absolute cursor 500 but only 10 chars returned, no sentence boundary inside -> refuse.
        assertTrue(ScopeReader.resolve(null, "abcdefghij", " more words", 10, 500, 500, ed) is ScopeReader.Result.Refused)
    }
}
