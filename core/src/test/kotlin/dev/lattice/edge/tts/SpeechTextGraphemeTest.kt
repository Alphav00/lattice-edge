package dev.lattice.edge.tts

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A hard cut (a run with no space longer than the piece limit) only avoids splitting a surrogate
 * pair; it still splits grapheme clusters made of several code points, so each half is sent to the
 * voice as a separate request and read as two unrelated symbols.
 */
class SpeechTextGraphemeTest {
    private val us = "🇺🇸" // flag: two regional indicators, 4 UTF-16 chars

    /** Every piece, glued back, must give the same flags, and no piece may hold half a flag. */
    @Test fun hard_cut_never_splits_a_flag() {
        val text = "a" + us.repeat(40) // 161 chars, no space
        val pieces = SpeechText.pieces(text, SpeechText.growingSizes(300))
        for ((i, p) in pieces.withIndex()) {
            val body = if (i == 0) p.removePrefix("a") else p
            assertEquals("piece $i holds half a flag: ${body.codePointCount(0, body.length)} regional indicators",
                0, body.codePointCount(0, body.length) % 2)
        }
    }

    /** A ZWJ sequence (woman technologist) must not be cut at its joiner. */
    @Test fun hard_cut_never_splits_a_zwj_sequence() {
        val tech = "👩‍💻" // 5 UTF-16 chars
        val text = "a" + tech.repeat(20) // 101 chars, no space
        val pieces = SpeechText.pieces(text, SpeechText.growingSizes(300))
        for ((i, p) in pieces.withIndex()) {
            val body = if (i == 0) p.removePrefix("a") else p
            assertEquals("piece $i is not whole ZWJ sequences (ends with joiner: ${body.endsWith("\u200D")})", 0, body.length % tech.length)
        }
    }

    /** Same for the system voice's chunks: a chunk must not end in the middle of a flag. */
    @Test fun chunk_hard_split_never_splits_a_flag() {
        val text = "a" + us.repeat(10) // 41 chars
        val chunks = SpeechText.chunks(text, 10)
        for ((i, p) in chunks.withIndex()) {
            val body = if (i == 0) p.removePrefix("a") else p
            assertEquals("chunk $i holds half a flag", 0, body.codePointCount(0, body.length) % 2)
        }
    }
}
