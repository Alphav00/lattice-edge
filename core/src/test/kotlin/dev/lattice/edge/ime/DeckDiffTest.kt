package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckDiffTest {
    private var calls = 0
    private val deckDiff = DeckDiff { old, new ->
        calls++
        DiffEngine.diff(old, new)
    }

    /** The issue's case: 20 stream frames must not run a diff; the final frame runs exactly one. */
    @Test fun twenty_stream_frames_run_no_diff_and_the_final_one_runs_once() {
        val old = "The quick brown fox"
        val frames = (1..20).map { i -> (1..i).joinToString(" ") { "w$it" } }
        for (frame in frames) assertEquals(emptyList<DiffSpan>(), deckDiff.spans(old, frame, streaming = true))
        assertEquals(0, calls)

        val finalText = "The quick brown cat"
        val spans = deckDiff.spans(old, finalText, streaming = false)
        assertEquals(1, calls)
        assertEquals(DiffEngine.diff(old, finalText), spans)
    }

    @Test fun final_diff_still_marks_inserts_and_deletes() {
        val old = "keep remove keep"
        val new = "keep added keep"
        val spans = deckDiff.spans(old, new, streaming = false)
        assertEquals(
            listOf(DiffSpan.Equal("keep "), DiffSpan.Delete("remove"), DiffSpan.Insert("added"), DiffSpan.Equal(" keep")),
            spans,
        )
        assertEquals(new, DiffEngine.applyNew(spans))
        assertEquals(old, DiffEngine.applyOld(spans))
    }

    @Test fun the_same_text_reuses_the_cached_diff() {
        deckDiff.spans("one two", "one three", streaming = false)
        deckDiff.spans("one two", "one three", streaming = false)
        assertEquals(1, calls)
    }

    /** An 8,000-character stream also runs no diff until the end, then one. */
    @Test fun eight_thousand_character_stream_runs_one_diff() {
        val finalText = buildString { repeat(1_100) { append("word$it ") } }
        assertTrue(finalText.length >= 8_000)
        val old = "source"
        val frames = (1..20).map { finalText.substring(0, finalText.length * it / 20) }
        for (frame in frames) assertEquals(emptyList<DiffSpan>(), deckDiff.spans(old, frame, streaming = true))
        assertEquals(0, calls)

        deckDiff.spans(old, finalText, streaming = false)
        assertEquals(1, calls)
    }
}
