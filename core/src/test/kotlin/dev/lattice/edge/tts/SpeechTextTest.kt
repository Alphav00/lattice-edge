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
}
