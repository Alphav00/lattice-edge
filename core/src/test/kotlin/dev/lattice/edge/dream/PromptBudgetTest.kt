package dev.lattice.edge.dream

import dev.lattice.edge.engine.ContextBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBudgetTest {
    @Test fun everything_fits_in_order() {
        val p = PromptBudget.pack("Header", listOf(PromptItem("a", "one"), PromptItem("b", "two")))
        assertEquals("Header\none\ntwo", p.text)
        assertEquals(listOf("a", "b"), p.includedIds)
        assertTrue(p.droppedIds.isEmpty())
        assertFalse(p.headerOverBudget)
    }

    @Test fun the_cap_is_2000_tokens() {
        assertEquals(2_000, PromptBudget.INPUT_TOKEN_CAP)
        val items = (1..200).map { PromptItem("n$it", "x".repeat(300)) }
        val p = PromptBudget.pack("Header", items)
        assertTrue(p.estTokens <= PromptBudget.INPUT_TOKEN_CAP)
        assertEquals(ContextBudget.estimate(p.text), p.estTokens)
        assertTrue(p.includedIds.isNotEmpty())
        assertEquals(items.size, p.includedIds.size + p.droppedIds.size)
        // Priority order: what was kept is the head of the list.
        assertEquals(items.take(p.includedIds.size).map { it.id }, p.includedIds)
    }

    @Test fun an_item_that_does_not_fit_is_skipped_and_a_smaller_one_after_it_still_fits() {
        val p = PromptBudget.pack("H", listOf(PromptItem("big", "y".repeat(400)), PromptItem("small", "ok")), capTokens = 30)
        assertEquals(listOf("small"), p.includedIds)
        assertEquals(listOf("big"), p.droppedIds)
    }

    @Test fun items_are_flattened_and_cut() {
        val p = PromptBudget.pack("H", listOf(PromptItem("a", "line one\nline two\r\n" + "z".repeat(1000))))
        val line = p.text.removePrefix("H\n")
        assertFalse(line.contains('\n'))
        assertEquals(PromptBudget.ITEM_MAX_CHARS, line.length)
    }

    @Test fun an_oversized_header_packs_nothing() {
        val p = PromptBudget.pack("h".repeat(5_000), listOf(PromptItem("a", "x")), capTokens = 100)
        assertTrue(p.headerOverBudget)
        assertEquals("", p.text)
        assertEquals(listOf("a"), p.droppedIds)
    }

    @Test fun cut_does_not_split_a_surrogate_pair() {
        val s = "a".repeat(399) + "👍" + "tail"
        val cut = PromptBudget.oneLine(s)
        assertEquals(399, cut.length)
    }

    @Test fun one_line_flattens_every_line_separator_and_drops_bidi_controls() {
        assertEquals("a b c d e", PromptBudget.oneLine("a\u2028b\u2029c\u0085d\ne"))
        assertEquals("abc", PromptBudget.oneLine("a\u202Eb\u2066c"))
    }
}
