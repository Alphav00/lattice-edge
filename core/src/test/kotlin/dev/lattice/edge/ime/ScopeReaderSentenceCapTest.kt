package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sentence-scope selection must get the same WHOLE_MAX cap as a plain selection. */
class ScopeReaderSentenceCapTest {
    private val ed = EditorIdentity("p", 1)

    // Bug 2: "Current Sentence" with a selection skips the WHOLE_MAX cap that a plain selection gets, so a long
    // selection is sent whole and a reply cut short by the engine window would replace all of it.
    @Test fun sentence_scope_selection_over_the_cap_is_refused() {
        val sel = "This is one sentence. ".repeat(400).trimEnd() // 8799 chars, over the 8000 cap
        assertTrue(sel.length > ScopeReader.WHOLE_MAX)
        val plain = ScopeReader.resolve(sel, "", "", 2000, 0, sel.length, ed)
        assertEquals(ScopeReader.Result.Refused(ScopeReader.SELECTION_TOO_LONG), plain)
        val sentence = ScopeReader.resolve(sel, "", "", 2000, 0, sel.length, ed, sentenceOnly = true)
        assertEquals("sentence scope took ${(sentence as? ScopeReader.Result.Ok)?.range?.text?.length} chars past the ${ScopeReader.WHOLE_MAX} cap",
            ScopeReader.Result.Refused(ScopeReader.SELECTION_TOO_LONG), sentence)
    }

    @Test fun sentence_scope_keeps_short_and_at_cap_sentences() {
        val short = ScopeReader.resolve("am", "Hi there. I ", " here now.", 100, 12, 14, ed, sentenceOnly = true)
        assertEquals("I am here now.", (short as ScopeReader.Result.Ok).range.text)
        val atCap = "a".repeat(ScopeReader.WHOLE_MAX)
        val r = ScopeReader.resolve(atCap, "", "", 2000, 0, atCap.length, ed, sentenceOnly = true)
        assertEquals(ScopeReader.WHOLE_MAX, (r as ScopeReader.Result.Ok).range.text.length)
        val over = atCap + "b"
        assertEquals(ScopeReader.Result.Refused(ScopeReader.SELECTION_TOO_LONG),
            ScopeReader.resolve(over, "", "", 2000, 0, over.length, ed, sentenceOnly = true))
    }

    @Test fun sentence_grown_past_the_cap_around_a_short_selection_is_refused() {
        val before = "x".repeat(3000)
        val sel = "y".repeat(6000)
        val r = ScopeReader.resolve(sel, before, "", 2000, before.length, before.length + sel.length, ed, sentenceOnly = true)
        assertEquals(ScopeReader.Result.Refused(ScopeReader.SENTENCE_TOO_LONG), r)
    }

    // A 6000-char selection inside a 9000-char sentence: "Select up to 8000 characters" misleads, since the user
    // already did and sentence scope expands anyway. The refusal must name the sentence and the Selection pill.
    @Test fun sentence_too_long_refusal_points_to_the_selection_pill() {
        val before = "w".repeat(3000)
        val sel = "z".repeat(6000)
        val r = ScopeReader.resolve(sel, before, "", 2000, before.length, before.length + sel.length, ed, sentenceOnly = true)
        assertEquals(ScopeReader.Result.Refused("Sentence over 8000 characters. Use the Selection pill to rewrite part of it"), r)
        assertEquals(ScopeReader.Result.Ok(SourceRange(before.length, before.length + sel.length, sel, ed)),
            ScopeReader.resolve(sel, before, "", 2000, before.length, before.length + sel.length, ed))
    }
}
