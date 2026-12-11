package dev.lattice.edge.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ScreenRedactorGroupedCodeTest {
    private fun redactOne(text: String): String {
        val s = ScreenSnapshot(ScreenSource.ACCESSIBILITY, "com.news.app", "News", "Headlines", listOf(ScreenNode(text)), null)
        val r = ScreenRedactor.redact(s, emptySet(), "dev.lattice.edge") as ScreenRedaction.Ok
        return r.snapshot.nodes.single().text
    }

    @Test fun dash_grouped_four_four_code_in_a_sentence_is_one_mask() {
        val out = redactOne("Your verification code is 1234-5678")
        assertFalse(out, out.contains("1234"))
        assertFalse(out, out.contains("5678"))
        assertEquals("Your verification code is ${ScreenRedactor.MASK_CODE}", out)
    }

    @Test fun space_grouped_four_four_code_is_still_fully_masked() {
        val out = redactOne("Your verification code is 1234 5678")
        assertFalse(out, out.contains("1234"))
        assertFalse(out, out.contains("5678"))
    }

    @Test fun dash_grouped_digits_without_a_code_word_are_left_alone() =
        assertEquals("Call 1234-5678 tomorrow", redactOne("Call 1234-5678 tomorrow"))

    @Test fun dates_and_decimals_in_a_code_word_node_are_left_alone() {
        assertEquals("Security update on 2026-12-11", redactOne("Security update on 2026-12-11"))
        assertEquals("Security deposit 1234.56", redactOne("Security deposit 1234.56"))
    }

    // Deliberate fail-closed trade-off: in a code-word node a dash range such as a
    // year span looks like a 4-4 code, so it is masked rather than risk leaking a code.
    @Test fun dash_range_in_a_code_word_node_is_masked_on_purpose_fail_closed() =
        assertEquals("Security updates ${ScreenRedactor.MASK_CODE}", redactOne("Security updates 2024-2026"))
}
