package dev.lattice.edge.engine

import dev.lattice.edge.engine.StreamChunkNormalizer.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamChunkNormalizerTest {
    /** Feeds [chunks] through one normalizer; returns what each step emitted and the final mode. */
    private fun run(vararg chunks: String): Pair<List<String>, Mode> {
        val n = StreamChunkNormalizer()
        val out = chunks.map { n.next(it) }
        assertEquals(out.joinToString(""), n.text)
        return out to n.mode
    }

    @Test fun delta_stream_passes_through_unchanged() {
        val (out, mode) = run("Hel", "lo", ", wor", "ld")
        assertEquals(listOf("Hel", "lo", ", wor", "ld"), out)
        assertEquals(Mode.DELTA, mode)
    }

    @Test fun cumulative_stream_emits_only_each_new_suffix() {
        val (out, mode) = run("Hel", "Hello", "Hello, wor", "Hello, world")
        assertEquals(listOf("Hel", "lo", ", wor", "ld"), out)
        assertEquals(Mode.CUMULATIVE, mode)
    }

    @Test fun empty_chunks_emit_nothing_and_do_not_decide_the_mode() {
        val (out, mode) = run("", "Hel", "", "Hello", "")
        assertEquals(listOf("", "Hel", "", "lo", ""), out)
        assertEquals(Mode.CUMULATIVE, mode)
        assertEquals(Mode.UNKNOWN, run("", "").second)
    }

    @Test fun repeated_chunk_in_a_delta_stream_is_real_text() {
        val (out, _) = run("Ha", "! ", "ha", "ha", "ha")
        assertEquals("Ha! hahaha", out.joinToString(""))
    }

    @Test fun repeated_snapshot_in_a_cumulative_stream_adds_nothing() {
        val (out, _) = run("Hi", "Hi there", "Hi there", "Hi there!")
        assertEquals(listOf("Hi", " there", "", "!"), out)
    }

    @Test fun held_repeat_is_flushed_when_the_stream_turns_out_to_be_delta() {
        val (out, mode) = run("ha", "ha", "!")
        assertEquals(listOf("ha", "", "ha!"), out)
        assertEquals(Mode.DELTA, mode)
    }

    @Test fun held_repeat_is_dropped_when_the_stream_turns_out_to_be_cumulative() {
        val (out, mode) = run("Hel", "Hel", "Hello")
        assertEquals("Hello", out.joinToString(""))
        assertEquals(Mode.CUMULATIVE, mode)
    }

    @Test fun repeat_with_no_deciding_chunk_is_read_as_an_unchanged_snapshot() {
        val (out, mode) = run("Done.", "Done.")
        assertEquals("Done.", out.joinToString(""))
        assertEquals(Mode.UNKNOWN, mode)
    }

    @Test fun delta_that_begins_like_earlier_text_is_kept_whole_once_delta_is_known() {
        // "The " starts every later delta that repeats the opening; locked DELTA keeps it whole.
        val (out, _) = run("The ", "cat. ", "The cat. ", "The end")
        assertEquals("The cat. The cat. The end", out.joinToString(""))
    }

    @Test fun shorter_delta_after_the_first_chunk_decides_delta() {
        val (out, mode) = run("Hello", "He", "llo")
        assertEquals("HelloHello", out.joinToString(""))
        assertEquals(Mode.DELTA, mode)
    }

    @Test fun ambiguous_second_chunk_that_extends_the_first_reads_as_cumulative() {
        // Documented limit: a delta stream "ha", "hah" cannot be told apart from a cumulative one.
        val (out, mode) = run("ha", "hah")
        assertEquals(listOf("ha", "h"), out)
        assertEquals(Mode.CUMULATIVE, mode)
    }

    @Test fun wrong_cumulative_guess_switches_to_delta_and_keeps_later_text() {
        val (out, mode) = run("a", "an", " apple")
        assertEquals(listOf("a", "n", " apple"), out)
        assertEquals(Mode.DELTA, mode)
    }

    @Test fun stale_shorter_snapshot_in_a_cumulative_stream_adds_nothing() {
        val (out, mode) = run("Hel", "Hello", "Hel", "Hello!")
        assertEquals("Hello!", out.joinToString(""))
        assertEquals(Mode.CUMULATIVE, mode)
    }

    @Test fun single_chunk_stream_is_emitted_whole() {
        assertEquals(listOf("Hello there"), run("Hello there").first)
    }
}
