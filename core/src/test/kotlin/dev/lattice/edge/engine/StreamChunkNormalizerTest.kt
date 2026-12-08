package dev.lattice.edge.engine

import dev.lattice.edge.engine.StreamChunkNormalizer.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamChunkNormalizerTest {
    private data class Run(val steps: List<String>, val tail: String, val mode: Mode) {
        val full get() = steps.joinToString("") + tail
    }

    /** Feeds [chunks] through one normalizer, then calls finish(), as NanoEngine does. */
    private fun run(vararg chunks: String): Run {
        val n = StreamChunkNormalizer()
        val steps = chunks.map { n.next(it) }
        val tail = n.finish()
        val r = Run(steps, tail, n.mode)
        assertEquals(r.full, n.text)
        return r
    }

    @Test fun delta_stream_passes_through_unchanged() {
        val r = run("Hel", "lo", ", wor", "ld")
        assertEquals(listOf("Hel", "lo", ", wor", "ld"), r.steps)
        assertEquals(Mode.DELTA, r.mode)
    }

    @Test fun cumulative_stream_is_confirmed_by_two_extensions_and_emits_each_new_suffix() {
        val r = run("Hel", "Hello", "Hello, wor", "Hello, world")
        assertEquals(listOf("Hel", "", "lo, wor", "ld"), r.steps)
        assertEquals("Hello, world", r.full)
        assertEquals(Mode.CUMULATIVE, r.mode)
    }

    @Test fun empty_chunks_emit_nothing_and_do_not_decide_the_mode() {
        val r = run("", "Hel", "", "Hello", "", "Hello!")
        assertEquals(listOf("", "Hel", "", "", "", "lo!"), r.steps)
        assertEquals(Mode.CUMULATIVE, r.mode)
        assertEquals(Run(listOf("", ""), "", Mode.UNKNOWN), run("", ""))
    }

    /** Review counter-example (a): deltas that start like the text so far must all be kept. */
    @Test fun delta_chunks_that_extend_earlier_text_are_not_mistaken_for_snapshots() {
        val r = run("ha", "haha", "ha", " that's funny")
        assertEquals("hahahaha that's funny", r.full)
        assertEquals(Mode.DELTA, r.mode)
    }

    /** Review reproduction: one chance extension of a leading newline must not hide later deltas. */
    @Test fun deltas_sharing_a_leading_newline_are_all_kept() {
        val r = run("\n", "\nSure! Here is a list:", "\n- Milk and eggs from the shop", "\n- Tea")
        assertEquals("\n\nSure! Here is a list:\n- Milk and eggs from the shop\n- Tea", r.full)
        assertEquals(Mode.DELTA, r.mode)
    }

    /** Review reproduction: the same with a leading space. */
    @Test fun deltas_sharing_a_leading_space_are_all_kept() {
        val r = run(" ", " Sure", " here is what I found", " and more.")
        assertEquals("  Sure here is what I found and more.", r.full)
        assertEquals(Mode.DELTA, r.mode)
    }

    /** A rewrite before cumulative is confirmed reads as deltas: a visible repeat, never a loss. */
    @Test fun snapshot_that_rewrites_earlier_text_is_shown_rather_than_dropped() {
        val r = run("Hello wor", "Hello world", "Hello, world!", "Hello, world! Bye")
        assertEquals(listOf("Hello wor", "", "Hello worldHello, world!", "Hello, world! Bye"), r.steps)
        assertEquals(Mode.DELTA, r.mode)
    }

    @Test fun rewrite_after_cumulative_is_confirmed_switches_to_delta_and_keeps_the_chunk() {
        val r = run("Hel", "Hello", "Hello wor", "Hello, world!", "Hello, world! Bye")
        assertEquals(listOf("Hel", "", "lo wor", "Hello, world!", "Hello, world! Bye"), r.steps)
        assertEquals(Mode.DELTA, r.mode)
    }

    @Test fun repeated_chunk_in_a_delta_stream_is_real_text() {
        assertEquals("Ha! hahaha", run("Ha", "! ", "ha", "ha", "ha").full)
    }

    @Test fun repeated_snapshot_in_a_cumulative_stream_switches_to_delta_and_is_kept() {
        val r = run("Hi", "Hi there", "Hi there!", "Hi there!", "Hi there! Bye")
        assertEquals(listOf("Hi", "", " there!", "Hi there!", "Hi there! Bye"), r.steps)
        assertEquals(Mode.DELTA, r.mode)
    }

    @Test fun repeat_between_extensions_restarts_the_count() {
        val delta = run("ha", "haha", "haha", "hahaha!", " ok")
        assertEquals("hahahahahahahaha! ok", delta.full)
        assertEquals(Mode.DELTA, delta.mode)
        val cumulative = run("Hi", "Hi there", "Hi there", "Hi there!", "Hi there! Bye")
        assertEquals("Hi there! Bye", cumulative.full)
        assertEquals(Mode.CUMULATIVE, cumulative.mode)
    }

    @Test fun held_repeat_is_emitted_when_the_stream_turns_out_to_be_delta() {
        val r = run("ha", "ha", "!")
        assertEquals(listOf("ha", "", "ha!"), r.steps)
        assertEquals(Mode.DELTA, r.mode)
    }

    @Test fun held_repeat_is_dropped_when_the_stream_turns_out_to_be_cumulative() {
        val r = run("Hel", "Hel", "Hello", "Hello w")
        assertEquals("Hello w", r.full)
        assertEquals(Mode.CUMULATIVE, r.mode)
    }

    @Test fun stream_that_ends_undecided_is_read_as_deltas() {
        val repeat = run("Done.", "Done.")
        assertEquals(listOf("Done.", ""), repeat.steps)
        assertEquals("Done.", repeat.tail)
        assertEquals(Mode.DELTA, repeat.mode)
        // Documented limit: one extension is not enough evidence for a cumulative stream.
        assertEquals("HelHello", run("Hel", "Hello").full)
    }

    @Test fun delta_that_begins_like_earlier_text_is_kept_whole_once_delta_is_known() {
        assertEquals("The cat. The cat. The end", run("The ", "cat. ", "The cat. ", "The end").full)
    }

    @Test fun shorter_chunk_decides_delta() {
        val r = run("Hello", "He", "llo")
        assertEquals("HelloHello", r.full)
        assertEquals(Mode.DELTA, r.mode)
    }

    @Test fun deltas_that_each_extend_the_whole_reply_read_as_cumulative() {
        // Documented limit: "a", "ab", "abc" cannot be told apart from a cumulative stream.
        val r = run("a", "ab", "abc")
        assertEquals("abc", r.full)
        assertEquals(Mode.CUMULATIVE, r.mode)
    }

    @Test fun wrong_cumulative_guess_switches_to_delta_and_keeps_later_text() {
        val r = run("a", "ab", "abc", " cat")
        assertEquals("abc cat", r.full)
        assertEquals(Mode.DELTA, r.mode)
    }

    @Test fun shorter_chunk_in_a_cumulative_stream_switches_to_delta_and_is_kept() {
        val r = run("Hel", "Hello", "Hello!", "Hel", "Hello!!")
        assertEquals("Hello!HelHello!!", r.full)
        assertEquals(Mode.DELTA, r.mode)
    }

    @Test fun single_chunk_stream_is_emitted_whole() {
        val r = run("Hello there")
        assertEquals(listOf("Hello there"), r.steps)
        assertEquals("", r.tail)
    }
}
