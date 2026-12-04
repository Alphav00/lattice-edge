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
    @Test fun read_cut_at_requested_on_a_period_refused() {
        // F2: the after-read hit the 15-char cap right after "3." of "3.5", so the sentence end is not proven.
        val field = "We ship version 3.5 today."
        val r = ScopeReader.resolve(null, field.substring(0, 3), field.substring(3, 18), 15, 3, 3, ed)
        assertTrue("capped read taken as a full sentence: $r", r is ScopeReader.Result.Refused)
        val full = ScopeReader.resolve(null, field.substring(0, 3), field.substring(3), 100, 3, 3, ed) as ScopeReader.Result.Ok
        assertEquals(field, full.range.text)
    }
    @Test fun last_sentence_ending_in_period_short_read_ok() {
        val r = ScopeReader.resolve(null, "Hi. By", "e.", 2000, 6, 6, ed) as ScopeReader.Result.Ok
        assertEquals(SourceRange(4, 8, "Bye.", ed), r.range)
    }
    @Test fun sentence_ending_exactly_at_the_cap_refused() {
        // A full-length read may have been cut, so it can't prove the end even when the last char is '.'.
        assertTrue(ScopeReader.resolve(null, "Hi. By", "e.", 2, 6, 6, ed) is ScopeReader.Result.Refused)
    }
    @Test fun partial_read_without_boundary_refused() {
        // Absolute cursor 500 but only 10 chars returned, no sentence boundary inside -> refuse.
        assertTrue(ScopeReader.resolve(null, "abcdefghij", " more words", 10, 500, 500, ed) is ScopeReader.Result.Refused)
    }

    // Tone/Translate "Current Sentence" with a selection (spec 3.5). InputConnection reads text before the
    // selection start and after the selection end, so the selected words are not in either read.
    private val field = "Hi there. I am here now. Bye."
    private fun sentenceAround(selText: String): ScopeReader.Result {
        val s = field.indexOf(selText); val e = s + selText.length
        return ScopeReader.resolve(selText, field.substring(0, s), field.substring(e), 2000, s, e, ed, sentenceOnly = true)
    }

    @Test fun sentence_scope_with_selection_keeps_the_selected_words() {
        val r = (sentenceAround("am here") as ScopeReader.Result.Ok).range
        assertEquals("I am here now.", r.text)
        assertEquals(r.text, field.substring(r.start, r.end)) // Apply's re-read would match
    }
    @Test fun sentence_scope_with_selection_at_sentence_start_is_that_sentence() {
        val r = (sentenceAround("I am") as ScopeReader.Result.Ok).range
        assertEquals("I am here now.", r.text)
        assertEquals(10, r.start)
    }
    @Test fun sentence_scope_with_selection_across_sentences_covers_both() {
        val r = (sentenceAround("now. Bye") as ScopeReader.Result.Ok).range
        assertEquals("I am here now. Bye.", r.text)
        assertEquals(r.text, field.substring(r.start, r.end))
    }
    @Test fun sentence_scope_with_unreadable_selection_refused() {
        val s = field.indexOf("am"); val e = s + 2
        assertTrue(ScopeReader.resolve(null, field.substring(0, s), field.substring(e), 2000, s, e, ed, sentenceOnly = true) is ScopeReader.Result.Refused)
    }
    @Test fun sentence_scope_with_selection_starting_with_a_space_stays_in_its_sentence() {
        val r = (sentenceAround(" I am") as ScopeReader.Result.Ok).range
        assertEquals("I am here now.", r.text)
        assertEquals(10, r.start)
    }
    @Test fun sentence_scope_with_selection_ending_in_a_space_stays_in_its_sentence() {
        val r = (sentenceAround("here now. ") as ScopeReader.Result.Ok).range
        assertEquals("I am here now.", r.text)
        assertEquals(r.text, field.substring(r.start, r.end))
    }
    @Test fun sentence_scope_with_selection_at_field_start_and_end() {
        val head = (sentenceAround("Hi") as ScopeReader.Result.Ok).range
        assertEquals("Hi there.", head.text); assertEquals(0, head.start)
        val tail = (sentenceAround("Bye.") as ScopeReader.Result.Ok).range
        assertEquals("Bye.", tail.text); assertEquals(25, tail.start)
    }
    @Test fun backwards_selection_resolves_like_a_forward_one() {
        val s = field.indexOf("am here"); val e = s + "am here".length
        val r = (ScopeReader.resolve("am here", field.substring(0, s), field.substring(e), 2000, e, s, ed, sentenceOnly = true) as ScopeReader.Result.Ok).range
        assertEquals("I am here now.", r.text)
        assertEquals(10, r.start)
        val plain = (ScopeReader.resolve("am here", null, null, 2000, e, s, ed) as ScopeReader.Result.Ok).range
        assertEquals(s, plain.start); assertEquals(e, plain.end)
    }
    @Test fun sentence_scope_with_whitespace_or_punctuation_only_selection() {
        assertEquals("Hi there.", (sentenceAround(" ") as ScopeReader.Result.Ok).range.text)
        val dot = field.indexOf("now.") + 3
        val r = ScopeReader.resolve(".", field.substring(0, dot), field.substring(dot + 1), 2000, dot, dot + 1, ed, sentenceOnly = true)
        assertEquals("I am here now.", (r as ScopeReader.Result.Ok).range.text)
    }
    @Test fun stale_cursor_offset_refuses_not_throws() {
        // selStart lags the real cursor (pill tapped before onUpdateSelection): the before-read holds more
        // chars than can sit before offset 2, so the offsets can't be trusted.
        val r = ScopeReader.resolve(null, "Hello world. Foo bar", " baz.", 100, 2, 2, ed)
        assertEquals(ScopeReader.Result.Refused("Can't locate text in this field"), r)
    }
    @Test fun stale_cursor_offset_with_non_negative_start_refuses_not_shifts() {
        // selStart lags the real cursor by 5, but the sentence start still maps to a non-negative offset (4):
        // without the check this was Ok with the range shifted 5 chars left of the real sentence.
        val r = ScopeReader.resolve(null, "One two. Three fo", "ur five. Six.", 100, 12, 12, ed)
        assertEquals(ScopeReader.Result.Refused("Can't locate text in this field"), r)
    }
    @Test fun stale_selection_offset_in_sentence_scope_refuses_not_throws() {
        val r = ScopeReader.resolve("am", "Hi there. I ", " here now.", 100, 0, 2, ed, sentenceOnly = true)
        assertEquals(ScopeReader.Result.Refused("Can't locate text in this field"), r)
    }
    @Test fun unknown_offset_in_either_order_refused() {
        assertTrue(ScopeReader.resolve("x", "a", "b", 10, 5, -1, ed) is ScopeReader.Result.Refused)
        assertTrue(ScopeReader.resolve("x", "a", "b", 10, -1, 5, ed) is ScopeReader.Result.Refused)
    }
}
