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

    // Issue 94: a long message, no selection, cursor at the end. The scope is the sentence around the cursor,
    // and BreakIterator starts a new sentence after ". " only before an upper-case letter.
    private val longMsg = "hey so I wanted to let you know that I am going to be running late tomorrow because the car is in the shop and I have to wait for my dad to give me a ride over there in the morning. then I have to pick up the boys from school at three and get them a snack and start on homework before anything else can happen so the afternoon is pretty much gone. I think the best plan is that we meet after dinner instead if that works for you and if not we can just move it to the weekend when things are a lot calmer for everyone. also I still need to send you the pictures from last week and the list of things we talked about for the pool opening in the spring so remind me if I forget because I probably will. one more thing is that the phone app I have been building is finally starting to work the way I want it to so I might be a little distracted testing it but I promise I will answer when you text. let me know what time is good and whether you want me to bring anything and I will plan the rest of my day around that so nobody is waiting on me again like last time. "
    private fun capitaliseStarts(t: String) = Regex("(\\. )([a-z])").replace(t) { it.groupValues[1] + it.groupValues[2].uppercase() }
    private fun atEnd(t: String, requested: Int = 2000): ScopeReader.Result =
        ScopeReader.resolve(null, t.takeLast(requested), "", requested, t.length, t.length, ed)

    @Test fun issue94_message_is_1063_chars_with_trailing_space() {
        assertEquals(1063, longMsg.length)
        assertTrue(longMsg.endsWith(". "))
    }
    @Test fun issue94_pronoun_capitalised_only_gives_the_714_char_tail() {
        // "I think the best plan" is the only sentence start BreakIterator sees: it begins at offset 348.
        val r = atEnd(longMsg) as ScopeReader.Result.Ok
        assertEquals(348, r.range.start)
        assertEquals(714, r.range.text.length) // 1063 - 348 - 1 trailing space
        assertTrue(r.range.text.startsWith("I think the best plan"))
        assertEquals(1063, r.fieldChars)
        assertEquals(false, r.wholeField)
    }
    @Test fun issue94_all_lower_case_gives_the_whole_field() {
        val r = atEnd(longMsg.replace(" I ", " i ")) as ScopeReader.Result.Ok
        assertEquals(0, r.range.start)
        assertEquals(1062, r.range.text.length)
        assertEquals(true, r.wholeField)
    }
    @Test fun issue94_capitalised_sentence_starts_give_the_last_sentence_only() {
        val r = atEnd(capitaliseStarts(longMsg)) as ScopeReader.Result.Ok
        assertTrue(r.range.text.startsWith("Let me know what time"))
        assertEquals(167, r.range.text.length)
        assertEquals(1063, r.fieldChars)
    }
    @Test fun whole_field_when_short() {
        val r = atEnd("Just one thought here.") as ScopeReader.Result.Ok
        assertEquals(true, r.wholeField)
        assertEquals(22, r.fieldChars)
    }
    @Test fun field_longer_than_the_window_is_refused_not_cut() {
        val long = "word ".repeat(600) // 3000 chars, no sentence boundary
        assertTrue(atEnd(long, 2000) is ScopeReader.Result.Refused)
    }
    @Test fun cursor_in_the_middle_takes_that_sentence_and_knows_the_field_length() {
        val f = "One two. Three four five. Six."
        val c = f.indexOf("four")
        val r = ScopeReader.resolve(null, f.substring(0, c), f.substring(c), 2000, c, c, ed) as ScopeReader.Result.Ok
        assertEquals("Three four five.", r.range.text)
        assertEquals(f.length, r.fieldChars)
        assertEquals(false, r.wholeField)
    }
    @Test fun explicit_selection_wins_and_never_claims_the_whole_field() {
        val r = ScopeReader.resolve(longMsg.substring(0, 20), "", longMsg.substring(20), 2000, 0, 20, ed) as ScopeReader.Result.Ok
        assertEquals(SourceRange(0, 20, longMsg.substring(0, 20), ed), r.range)
        assertEquals(false, r.wholeField)
        assertEquals(null, r.fieldChars)
    }
    @Test fun scope_note_lines() {
        assertEquals("Rewriting the whole message", ScopeNote.line(1062, 1063, true, false, true))
        assertEquals("Rewriting 714 of 1063 characters", ScopeNote.line(714, 1063, false, false, true))
        assertEquals("Rewriting 714 characters", ScopeNote.line(714, null, false, false, true))
        assertEquals("Rewriting your selection (20 characters)", ScopeNote.line(20, null, false, true, true))
    }
    @Test fun scope_note_lines_for_actions_that_do_not_rewrite() {
        assertEquals("Using the whole message", ScopeNote.line(1062, 1063, true, false, false))
        assertEquals("Using 714 of 1063 characters", ScopeNote.line(714, 1063, false, false, false))
        assertEquals("Using 714 characters", ScopeNote.line(714, null, false, false, false))
        assertEquals("Using your selection (20 characters)", ScopeNote.line(20, null, false, true, false))
    }
    @Test fun scope_note_verb_follows_the_prompt_builder() {
        assertEquals(true, PromptBuilder.isRewrite(PromptBuilder.Spec(refine = RefineAction.POLISH)))
        assertEquals(false, PromptBuilder.isRewrite(PromptBuilder.Spec(macros = setOf(Macro.BUFFER_ONLY))))
        assertEquals(false, PromptBuilder.isRewrite(PromptBuilder.Spec(translateTo = "French")))
        assertEquals(false, PromptBuilder.isRewrite(PromptBuilder.Spec(savedBody = "Audit {{text}}")))
    }

    // The read window is 2000 chars, the field 3000: the start of the field is not proven, so its length is unknown.
    @Test fun field_longer_than_the_window_with_a_boundary_inside_it_has_no_field_length() {
        val tail = "Final sentence ends here."
        val f = "x".repeat(3000 - tail.length - 2) + ". " + tail
        assertEquals(3000, f.length)
        val r = atEnd(f, 2000) as ScopeReader.Result.Ok
        assertEquals(tail, r.range.text)
        assertEquals(null, r.fieldChars)
        assertEquals(false, r.wholeField)
        val note = ScopeNote.line(r.range.text.length, r.fieldChars, r.wholeField, false, true)
        assertEquals("Rewriting ${tail.length} characters", note)
        assertTrue(" of " !in note)
    }
    @Test fun after_read_of_exactly_the_requested_length_has_no_field_length() {
        val before = "One two. Three fo"; val after = "ur five. Six."
        val r = ScopeReader.resolve(null, before, after, after.length, before.length, before.length, ed) as ScopeReader.Result.Ok
        assertEquals("Three four five.", r.range.text)
        assertEquals(null, r.fieldChars)
        assertEquals(false, r.wholeField)
    }
    @Test fun before_read_shorter_than_the_cursor_offset_has_no_field_length() {
        val before = "One two. Three fo"; val after = "ur five. Six."
        val r = ScopeReader.resolve(null, before, after, 2000, 100, 100, ed) as ScopeReader.Result.Ok
        assertEquals("Three four five.", r.range.text)
        assertEquals(null, r.fieldChars)
        assertEquals(false, r.wholeField)
    }

    // Chi's decision on #94: with nothing selected, Tighten and Polish take the whole message.
    private fun wholeAt(t: String, c: Int, requested: Int = ScopeReader.WHOLE_MAX + 2) =
        ScopeReader.whole(t.substring(0, c).takeLast(requested), t.substring(c).take(requested), requested, c, c, ed)

    @Test fun whole_takes_all_1062_chars_of_the_issue94_message_whatever_the_capitals() {
        for (t in listOf(longMsg, longMsg.replace(" I ", " i "), capitaliseStarts(longMsg))) {
            val r = wholeAt(t, t.length) as ScopeReader.Result.Ok
            assertEquals(0, r.range.start)
            assertEquals(1062, r.range.text.length)
            assertEquals(t.trimEnd(), r.range.text)
            assertEquals(1063, r.fieldChars)
            assertEquals(true, r.wholeField)
            assertEquals("Rewriting the whole message", ScopeNote.line(r.range.text.length, r.fieldChars, r.wholeField, false, true))
        }
    }
    @Test fun whole_is_the_same_wherever_the_cursor_sits() {
        val f = "  One two. Three four five. Six.\n"
        for (c in 0..f.length) {
            val r = wholeAt(f, c) as ScopeReader.Result.Ok
            assertEquals(SourceRange(2, 2 + "One two. Three four five. Six.".length, "One two. Three four five. Six.", ed), r.range)
        }
    }
    @Test fun whole_refuses_a_field_longer_than_the_read() {
        val long = "word ".repeat(2000) // 10000 chars: each side alone can fit, the total can't
        assertEquals(ScopeReader.Result.Refused(ScopeReader.TOO_LONG), wholeAt(long, long.length))
        assertEquals(ScopeReader.Result.Refused(ScopeReader.TOO_LONG), wholeAt(long, 0))
        assertEquals(ScopeReader.Result.Refused(ScopeReader.TOO_LONG), wholeAt(long, 5000))
        val atCap = "a".repeat(ScopeReader.WHOLE_MAX)
        assertTrue(wholeAt(atCap, atCap.length) is ScopeReader.Result.Ok)
        assertTrue(wholeAt(atCap + "b", 0) is ScopeReader.Result.Refused)
    }
    @Test fun whole_refuses_unreadable_or_blank_fields() {
        assertTrue(ScopeReader.whole(null, "x", 100, 0, 0, ed) is ScopeReader.Result.Refused)
        assertTrue(ScopeReader.whole("x", null, 100, 1, 1, ed) is ScopeReader.Result.Refused)
        assertTrue(ScopeReader.whole("", "", 100, -1, -1, ed) is ScopeReader.Result.Refused)
        assertTrue(ScopeReader.whole("abc", "", 100, 2, 2, ed) is ScopeReader.Result.Refused) // stale offset
        // Stale offset ahead of the cursor on a short field: a locate error, not "too long".
        assertEquals(ScopeReader.Result.Refused("Can't locate text in this field"), ScopeReader.whole("abc", "", 100, 9, 9, ed))
        // An after-read one short of the request might be a host trimming a surrogate pair: not proof of the end.
        assertEquals(ScopeReader.Result.Refused(ScopeReader.TOO_LONG), ScopeReader.whole("", "x".repeat(99), 100, 0, 0, ed))
        assertEquals(ScopeReader.Result.Refused("Nothing to refine"), ScopeReader.whole("  ", "\n", 100, 2, 2, ed))
    }

    @Test fun a_selection_is_capped_like_a_whole_message() {
        val ok = "a".repeat(ScopeReader.WHOLE_MAX)
        assertTrue(ScopeReader.resolve(ok, "", "", 100, 0, ok.length, ed) is ScopeReader.Result.Ok)
        val long = ok + "b"
        assertEquals(ScopeReader.Result.Refused(ScopeReader.SELECTION_TOO_LONG), ScopeReader.resolve(long, "", "", 100, 0, long.length, ed))
        assertEquals(ScopeReader.Result.Refused(ScopeReader.SELECTION_TOO_LONG), ScopeReader.resolve(long, null, null, 100, long.length, 0, ed))
    }
}
