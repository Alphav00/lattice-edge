package dev.lattice.edge.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A hard cut (a run with no space longer than the piece limit) only avoids splitting a surrogate
 * pair; it still splits grapheme clusters made of several code points, so each half is sent to the
 * voice as a separate request and read as two unrelated symbols.
 */
class SpeechTextGraphemeTest {
    private val us = "🇺🇸" // flag: two regional indicators, 4 UTF-16 chars

    /** [body] must be whole flags only: some repeat of [us]. */
    private fun assertWholeFlags(label: String, body: String) {
        assertEquals("$label is not whole flags: $body", us.repeat(body.length / us.length), body)
    }

    /** Every piece must be whole flags, so no piece holds half a flag. */
    @Test fun hard_cut_never_splits_a_flag() {
        val text = "a" + us.repeat(40) // 161 chars, no space
        val pieces = SpeechText.pieces(text, SpeechText.growingSizes(300))
        for ((i, p) in pieces.withIndex()) {
            assertWholeFlags("piece $i", if (i == 0) p.removePrefix("a") else p)
        }
        assertEquals(text, pieces.joinToString(""))
    }

    /** A ZWJ sequence (woman technologist) must not be cut at its joiner. */
    @Test fun hard_cut_never_splits_a_zwj_sequence() {
        val tech = "👩‍💻" // 5 UTF-16 chars
        val text = "a" + tech.repeat(20) // 101 chars, no space
        val pieces = SpeechText.pieces(text, SpeechText.growingSizes(300))
        for ((i, p) in pieces.withIndex()) {
            val body = if (i == 0) p.removePrefix("a") else p
            assertEquals("piece $i is not whole ZWJ sequences (ends with joiner: ${body.endsWith("‍")})", 0, body.length % tech.length)
        }
    }

    /** Same for the system voice's chunks: every chunk must be whole flags. */
    @Test fun chunk_hard_split_never_splits_a_flag() {
        val text = "a" + us.repeat(10) // 41 chars
        val chunks = SpeechText.chunks(text, 10)
        for ((i, p) in chunks.withIndex()) {
            assertWholeFlags("chunk $i", if (i == 0) p.removePrefix("a") else p)
        }
        assertEquals(text, chunks.joinToString(""))
    }

    /** e + combining acute straddling the cut moves to the next chunk whole. */
    @Test fun chunk_hard_split_keeps_a_combining_mark_with_its_base() {
        val text = "abcdefghi" + "é" + "xyz" // 'e' at 9, U+0301 at 10: max 10 falls between them
        val chunks = SpeechText.chunks(text, 10)
        assertEquals(listOf("abcdefghi", "éxyz"), chunks)
    }

    /**
     * One cluster longer than the limit ("a" + 5000 combining marks) is still cut, so no chunk goes
     * over Android's input limit; the cut never leaves a lone surrogate (marks outside the BMP too).
     */
    @Test fun chunks_cut_one_oversize_cluster_within_the_limit() {
        val bmp = "a" + "́".repeat(5000)
        val astral = "a" + String(Character.toChars(0x1D167)).repeat(5000) // combining tremolo, 2 chars each
        for (text in listOf(bmp, astral)) {
            val chunks = SpeechText.chunks(text)
            assertTrue("expected more than one chunk", chunks.size > 1)
            for ((i, c) in chunks.withIndex()) {
                assertTrue("chunk $i is ${c.length} chars", c.length <= SpeechText.MAX_CHUNK + 1)
                assertFalse("chunk $i starts with a lone low surrogate", c.first().isLowSurrogate())
                assertFalse("chunk $i ends with a lone high surrogate", c.last().isHighSurrogate())
            }
            assertEquals(text, chunks.joinToString(""))
        }
    }
}
