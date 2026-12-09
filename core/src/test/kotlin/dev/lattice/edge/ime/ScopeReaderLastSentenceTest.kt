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

    @Test fun unpunctuated_sentence_cut_at_or_one_short_of_the_cap_is_still_refused() {
        // A read that fills the request, or stops one short (a host dropping a char to keep an emoji whole),
        // may have been cut mid-sentence, so it can't prove the field end.
        val before = "Hi. See "
        for (after in listOf("you at 3", "you at ")) {
            val r = ScopeReader.resolve(null, before, after, 8, before.length, before.length, ed, sentenceOnly = true)
            assertEquals("after-read \"$after\" of 8", ScopeReader.Result.Refused("Can't read the full sentence"), r)
        }
    }
}
