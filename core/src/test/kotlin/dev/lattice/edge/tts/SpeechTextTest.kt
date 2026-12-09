package dev.lattice.edge.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    @Test fun strips_markdown_and_skips_code() {
        val md = """
            # Plan
            Use **bold** and _italic_ with a [link](https://example.com) and `code`.

            ```kotlin
            val x = 1
            ```

            - first item
            - second item

            > quoted line

            ---
        """.trimIndent()
        assertEquals(
            listOf("Plan. Use bold and italic with a link and code. first item. second item. quoted line"),
            SpeechText.chunks(md),
        )
    }

    @Test fun blank_or_symbol_only_text_has_nothing_to_say() {
        assertEquals(emptyList<String>(), SpeechText.chunks(""))
        assertEquals(emptyList<String>(), SpeechText.chunks("   \n\n"))
        assertEquals(emptyList<String>(), SpeechText.chunks("```\nonly code\n```"))
        assertEquals(emptyList<String>(), SpeechText.chunks("---"))
    }

    @Test fun splits_sentences() {
        assertEquals(listOf("One.", "Two!", "Three?", "Four…", "five"), SpeechText.sentences("One. Two!  Three? Four… five"))
        // No split inside a number or without a following space.
        assertEquals(listOf("Pi is 3.14 today."), SpeechText.sentences("Pi is 3.14 today."))
    }

    @Test fun packs_sentences_up_to_the_limit_without_cutting_them() {
        val text = "Aaaa bbbb. Cccc dddd. Eeee ffff."
        assertEquals(listOf("Aaaa bbbb.", "Cccc dddd.", "Eeee ffff."), SpeechText.chunks(text, max = 15))
        assertEquals(listOf("Aaaa bbbb. Cccc dddd.", "Eeee ffff."), SpeechText.chunks(text, max = 21))
        assertEquals(listOf(text), SpeechText.chunks(text, max = 100))
    }

    @Test fun every_chunk_fits_the_engine_limit() {
        val sentence = "This sentence is exactly as long as it needs to be for the test. "
        val long = sentence.repeat(200) // about 13 000 chars
        val chunks = SpeechText.chunks(long)
        assertTrue(chunks.size >= 4)
        chunks.forEach { assertTrue(it.length <= SpeechText.MAX_CHUNK) }
        // Nothing is lost: the words come back in order.
        assertEquals(long.trim().split(Regex("\\s+")), chunks.joinToString(" ").split(Regex("\\s+")))
    }

    @Test fun an_over_long_sentence_is_cut_at_spaces_then_hard() {
        val words = List(50) { "word$it" }.joinToString(" ")
        val chunks = SpeechText.chunks(words, max = 40)
        chunks.forEach { assertTrue(it, it.length <= 40) }
        assertEquals(words, chunks.joinToString(" "))
        val noSpaces = "x".repeat(95)
        assertEquals(listOf("x".repeat(40), "x".repeat(40), "x".repeat(15)), SpeechText.chunks(noSpaces, max = 40))
    }

    @Test fun growing_pieces_start_with_a_short_first_sentence_then_grow() {
        val s = (0 until 10).map { "Sentence number $it is here and it carries a few more words to pad it out." }
        val text = s.joinToString(" ")
        val p = SpeechText.pieces(text, SpeechText.growingSizes(300))
        // First piece: the opening sentence, within 80 characters.
        assertEquals(s[0], p[0])
        assertTrue(p[0].length <= SpeechText.FIRST_PIECE)
        // Then 200, then up to 300, always at sentence ends.
        assertEquals(s.subList(1, 3).joinToString(" "), p[1])
        assertEquals(s.subList(3, 7).joinToString(" "), p[2])
        assertTrue(p[1].length in (SpeechText.FIRST_PIECE + 1)..SpeechText.SECOND_PIECE)
        assertTrue(p[2].length in (SpeechText.SECOND_PIECE + 1)..300)
        assertTrue(p.all { it.endsWith(".") })
        assertEquals(text, p.joinToString(" "))
    }

    @Test fun growing_first_piece_cuts_a_long_sentence_at_a_word_boundary() {
        val text = List(60) { "word" }.joinToString(" ") + " end."
        val p = SpeechText.pieces(text, SpeechText.growingSizes(300))
        assertTrue(p[0].length <= SpeechText.FIRST_PIECE)
        assertTrue("cut at a space", text.startsWith(p[0] + " "))
        assertTrue(p[1].length <= SpeechText.SECOND_PIECE)
        assertEquals(text, p.joinToString(" "))
    }

    @Test fun growing_sizes_are_capped_by_the_largest_piece() {
        assertEquals(listOf(80, 200, 300), SpeechText.growingSizes(300))
        assertEquals(listOf(25, 25, 25), SpeechText.growingSizes(25))
        assertEquals(listOf(80, 150, 150), SpeechText.growingSizes(150))
    }

    @Test fun first_piece_is_at_most_80_chars_for_any_opening() {
        val openings = listOf(
            "When the weather turns cold and the evenings draw in, we light the fire and read our books until late.",
            List(40) { "word" }.joinToString(" ") + ".",
            "x".repeat(250) + ".",
            "Short one. " + "Then a much longer second sentence that goes on and on without stopping for breath at all.",
        )
        for (text in openings) {
            val p = SpeechText.pieces(text, SpeechText.growingSizes(300))
            assertTrue(p[0], p[0].length <= 80)
            assertEquals(text.replace(" ", ""), p.joinToString("").replace(" ", ""))
        }
    }

    @Test fun a_long_sentence_is_cut_after_a_clause_mark_before_a_space() {
        val text = "When the weather turns cold and the evenings draw in, we light the fire and read our books until late at night."
        val p = SpeechText.pieces(text, SpeechText.growingSizes(300))
        assertEquals(listOf("When the weather turns cold and the evenings draw in,", "we light the fire and read our books until late at night."), p)
        // Semicolons, colons and spaced dashes count too; the last one before the limit wins.
        assertEquals(
            listOf("Alpha beta gamma; delta epsilon -", "zeta eta theta iota kappa."),
            SpeechText.pieces("Alpha beta gamma; delta epsilon - zeta eta theta iota kappa.", 40),
        )
        // A comma inside a number or a hyphenated word is not a clause mark.
        assertEquals(
            listOf("Costs rose to 3,000 for the well-known", "brand last year."),
            SpeechText.pieces("Costs rose to 3,000 for the well-known brand last year.", 40),
        )
        // A mark early in the piece is ignored, so a piece is never a stub like "Well,".
        assertEquals(
            listOf("Well, the fire was lit and the books were", "read."),
            SpeechText.pieces("Well, the fire was lit and the books were read.", 42),
        )
    }

    @Test fun a_hard_cut_never_splits_a_surrogate_pair() {
        val smile = "\uD83D\uDE00" // one emoji, two UTF-16 chars
        val text = "a".repeat(79) + smile + "b".repeat(30)
        val p = SpeechText.pieces(text, SpeechText.growingSizes(300))
        assertEquals("a".repeat(79), p[0])
        assertEquals(smile + "b".repeat(30), p[1])
        p.forEach { assertTrue(!it.last().isHighSurrogate() && !it.first().isLowSurrogate()) }
        // The engine chunks follow the same rule.
        val chunks = SpeechText.chunks("a".repeat(39) + smile + "b".repeat(5), max = 40)
        assertEquals(listOf("a".repeat(39), smile + "b".repeat(5)), chunks)
    }
}
