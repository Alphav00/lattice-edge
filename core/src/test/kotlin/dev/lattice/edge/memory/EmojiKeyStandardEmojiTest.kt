package dev.lattice.edge.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Standard (RGI) emoji typed with the system emoji keyboard must be accepted as reactions. */
class EmojiKeyStandardEmojiTest {
    @Test fun rgi_emoji_with_emoji_presentation_are_reactions() {
        val emoji = listOf(
            "‼️", // double exclamation mark
            "⁉️", // exclamation question mark
            "ℹ️", // information
            "↔️", // left-right arrow
            "◻️", // white medium square
            "〰️", // wavy dash
            "〽️", // part alternation mark
        )
        val refused = emoji.filter { !EmojiKey.looksLikeEmoji(it) }
        assertTrue("refused standard emoji: ${refused.joinToString { e -> e.codePoints().toArray().joinToString("+") { "U+%04X".format(it) } }}", refused.isEmpty())
    }

    @Test fun display_round_trips_non_symbol_emoji() {
        for (raw in listOf("‼️‼️", "ℹ️", "‼️", "⁉️", "〰️", "‼️❤️")) {
            val shown = EmojiKey.display(EmojiKey.normalize(raw))
            assertTrue("display of $raw refused", EmojiKey.looksLikeEmoji(shown))
        }
        assertEquals("‼\uFE0F‼\uFE0F", EmojiKey.display("‼‼"))
        assertEquals("ℹ\uFE0F", EmojiKey.display("ℹ"))
    }

    @Test fun text_forms_are_still_refused() {
        for (raw in listOf("ℹ", "a\uFE0F", "→", "1", "‼")) {
            assertFalse("accepted $raw", EmojiKey.looksLikeEmoji(raw))
        }
    }
}
