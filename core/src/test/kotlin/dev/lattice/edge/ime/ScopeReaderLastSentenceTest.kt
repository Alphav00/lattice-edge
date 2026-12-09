package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Current Sentence" on a last sentence with no end mark: a short after-read proves the field end. */
class ScopeReaderLastSentenceTest {
    private val ed = EditorIdentity("p", 1)

    @Test fun cursor_inside_unpunctuated_last_sentence_takes_that_sentence() {
        val f = "Thanks for today. See you at 3"
        val c = f.indexOf("you")
        val r = ScopeReader.resolve(null, f.substring(0, c), f.substring(c), 2000, c, c, ed, sentenceOnly = true)
        assertTrue("refused a fully read field: $r", r is ScopeReader.Result.Ok)
        val ok = r as ScopeReader.Result.Ok
        assertEquals("See you at 3", ok.range.text)
        assertEquals(f.length, ok.fieldChars)
    }

    @Test fun cursor_before_trailing_space_of_unpunctuated_message_takes_it() {
        // Cursor at the end of the words, one trailing space after it (common after autocomplete).
        val f = "can you call me later "
        val c = f.length - 1
        val r = ScopeReader.resolve(null, f.substring(0, c), f.substring(c), 2000, c, c, ed, sentenceOnly = true)
        assertTrue("refused a fully read field: $r", r is ScopeReader.Result.Ok)
        assertEquals("can you call me later", (r as ScopeReader.Result.Ok).range.text)
    }

    @Test fun last_sentence_cut_at_or_one_short_of_the_cap_is_refused() {
        // A read that fills the request, or stops one short (a host dropping a char to keep an emoji whole),
        // may have been cut mid-sentence, so it can't prove the field end, even when it ends on a '.'.
        val before = "Hi. See "
        for (after in listOf("you at 3", "you at ", "you at.")) {
            val r = ScopeReader.resolve(null, before, after, 8, before.length, before.length, ed, sentenceOnly = true)
            assertEquals("after-read \"$after\" of 8", ScopeReader.Result.Refused("Can't read the full sentence"), r)
        }
    }

    @Test fun one_short_read_ended_by_a_boundary_inside_it_does_not_claim_the_field_length() {
        // The sentence end is proven inside the read, but a read one short of the cap may still have been cut.
        val f = "Hi there. See you now"
        val c = 2
        val after = f.substring(c)
        val r = ScopeReader.resolve(null, f.substring(0, c), after, after.length + 1, c, c, ed, sentenceOnly = true)
        assertTrue("refused a proven sentence: $r", r is ScopeReader.Result.Ok)
        val ok = r as ScopeReader.Result.Ok
        assertEquals("Hi there.", ok.range.text)
        assertEquals(null, ok.fieldChars)
        assertEquals(false, ok.wholeField)
    }
}
