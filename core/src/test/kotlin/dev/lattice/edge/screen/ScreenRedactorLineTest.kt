package dev.lattice.edge.screen

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenRedactorLineTest {
    @Test fun redacts_card_numbers_collapses_spaces_and_keeps_timestamps() {
        val out = ScreenRedactor.redactLine("14:03  error   Card 4111 1111 1111 1111 used")
        assertEquals("14:03 error Card ${ScreenRedactor.MASK_CARD} used", out)
    }

    @Test fun redacts_one_time_codes_after_a_code_word() {
        assertEquals("Your verification code is ${ScreenRedactor.MASK_CODE}", ScreenRedactor.redactLine("Your verification code is 123456"))
    }

    @Test fun cuts_a_long_line_to_the_limit() {
        val out = ScreenRedactor.redactLine("x".repeat(400))
        assertEquals(ScreenRedactor.NODE_MAX_CHARS, out.length)
    }
}
