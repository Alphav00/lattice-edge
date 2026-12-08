package dev.lattice.edge.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A hard cut (no space before the limit) must not land between the two halves of a surrogate
 * pair (any emoji, many CJK extension characters). A lone surrogate becomes "?" when UTF-8
 * encoded for the Chatterbox request, so the character would be lost.
 */
class SpeechTextSurrogateTest {
    private fun loneSurrogates(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) { i += 2; continue }
            if (Character.isSurrogate(c)) n++
            i++
        }
        return n
    }

    @Test fun pieces_keep_emoji_whole_when_cutting_hard() {
        val text = "a" + "😀".repeat(200) // "a" then 200 grinning-face emoji, no spaces
        val pieces = SpeechText.pieces(text, ChatterboxSynthesizer.MAX_PIECE)
        assertEquals("lone surrogates in pieces", 0, pieces.sumOf { loneSurrogates(it) })
        pieces.forEach { assertTrue(it.length <= ChatterboxSynthesizer.MAX_PIECE) }
        assertEquals(text, pieces.joinToString(""))
    }

    @Test fun chunks_keep_emoji_whole_when_cutting_hard() {
        val text = "a" + "😀".repeat(2_000)
        val chunks = SpeechText.chunks(text)
        assertEquals("lone surrogates in chunks", 0, chunks.sumOf { loneSurrogates(it) })
        chunks.forEach { assertTrue(it.length <= SpeechText.MAX_CHUNK) }
        assertEquals(text, chunks.joinToString(""))
    }

    @Test fun space_before_limit_wins_over_emoji_straddling_limit() {
        // "abcd efgh" is 9 units, so the emoji sits at units 9-10 and straddles max = 10.
        val text = "abcd efgh😀ij"
        val pieces = SpeechText.pieces(text, 10)
        assertEquals(listOf("abcd", "efgh😀ij"), pieces)
        assertEquals("lone surrogates in pieces", 0, pieces.sumOf { loneSurrogates(it) })
    }
}
