package dev.lattice.edge.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WellAlphaTest {
    @Test fun core_is_ninety_percent() {
        assertEquals(0.90f, wellAlpha(0f), 1e-4f)
        assertEquals(0.90f, wellAlpha(0.16f), 1e-4f)
    }

    @Test fun inner_circle_keeps_at_least_seventy_percent() {
        var f = 0.16f
        while (f <= 0.60f) {
            assertTrue("alpha at $f was ${wellAlpha(f)}", wellAlpha(f) >= 0.70f - 1e-4f)
            f += 0.01f
        }
    }

    @Test fun outer_shell_ends_at_forty_percent() {
        assertEquals(0.40f, wellAlpha(1f), 1e-4f)
        assertTrue(wellAlpha(0.8f) in 0.40f..0.70f)
    }

    @Test fun falls_smoothly_and_never_rises() {
        var prev = wellAlpha(0f)
        var f = 0.01f
        while (f <= 1f) {
            val a = wellAlpha(f)
            assertTrue("rose at $f", a <= prev + 1e-4f)
            assertTrue("jump at $f", prev - a < 0.06f)
            prev = a
            f += 0.01f
        }
    }
}
