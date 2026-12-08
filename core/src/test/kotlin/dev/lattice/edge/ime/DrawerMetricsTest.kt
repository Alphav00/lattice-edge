package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerMetricsTest {
    @Test fun grid_has_four_rows_for_the_twelve_macros() {
        assertEquals(12, Macro.entries.size)
        assertEquals(4, DrawerMetrics.GRID_ROWS)
        assertEquals(4 * 42 + 3 * 4, DrawerMetrics.GRID)
    }

    @Test fun macro_view_content_is_the_sum_of_its_parts() {
        // padding 8 + preview 84 + gap 8 + grid 180 + gap 8 + footer 38 + padding 8
        assertEquals(8 + 84 + 8 + 180 + 8 + 38 + 8, DrawerMetrics.MACRO_VIEW)
        assertEquals(334, DrawerMetrics.MACRO_VIEW)
    }

    @Test fun drawer_cap_is_tab_row_plus_macro_view() {
        assertEquals(42, DrawerMetrics.TAB_ROW)
        assertEquals(376, DrawerMetrics.MACRO_DRAWER)
        assertTrue(DrawerMetrics.MACRO_DRAWER > DrawerMetrics.LEGACY_MAX)
    }

    @Test fun phone_portrait_heights_get_the_full_cap() {
        assertEquals(376, DrawerMetrics.maxHeightDp(924))
        assertEquals(376, DrawerMetrics.maxHeightDp(900))
        assertEquals(376, DrawerMetrics.maxHeightDp(880))
        assertEquals(376, DrawerMetrics.maxHeightDp(2000))
    }

    @Test fun extras_do_not_change_the_cap_on_a_924_dp_screen() {
        assertEquals(376, DrawerMetrics.maxHeightDp(924, undoShown = true, messageShown = true))
    }


    @Test fun chrome_with_drawer_open_has_no_macro_pad_but_an_action_row() {
        assertEquals(244, DrawerMetrics.PAD)
        assertEquals(42, DrawerMetrics.HUD)
        assertEquals(34, DrawerMetrics.ACTION_ROW)
        assertEquals(18 + 42 + 34 + 6, DrawerMetrics.KEYBOARD_CHROME)
        assertEquals(100, DrawerMetrics.KEYBOARD_CHROME)
        assertEquals(310, DrawerMetrics.KEYBOARD_CHROME_CLOSED)
    }

    @Test fun shorter_screens_keep_the_keyboard_within_eighty_percent() {
        assertEquals(376, DrawerMetrics.maxHeightDp(800)) // 640 - 100 = 540, capped at 376
        assertEquals(376, DrawerMetrics.maxHeightDp(596)) // 476 - 100 = 376
        assertEquals(375, DrawerMetrics.maxHeightDp(594)) // 594 * 80 / 100 = 475
    }

    @Test fun floor_is_half_the_height_less_the_action_row_on_very_short_screens() {
        assertEquals(66, DrawerMetrics.maxHeightDp(200)) // 160 - 100 = 60; floor 100 - 34 = 66
        assertEquals(16, DrawerMetrics.maxHeightDp(100))
        assertEquals(0, DrawerMetrics.maxHeightDp(0))
    }

    @Test fun drawer_cap_and_keyboard_height_at_390_dp() {
        // 390 * 80 / 100 = 312; chrome 100; floor 195 - 34 = 161.
        fun total(u: Boolean, m: Boolean) =
            DrawerMetrics.KEYBOARD_CHROME + (if (u) 34 else 0) + (if (m) 52 else 0) + DrawerMetrics.maxHeightDp(390, u, m)
        assertEquals(212, DrawerMetrics.maxHeightDp(390, false, false))
        assertEquals(178, DrawerMetrics.maxHeightDp(390, true, false))
        assertEquals(161, DrawerMetrics.maxHeightDp(390, false, true)) // 160, floor 161
        assertEquals(161, DrawerMetrics.maxHeightDp(390, true, true)) // 126, floor 161
        assertEquals(312, total(false, false))
        assertEquals(312, total(true, false))
        assertEquals(313, total(false, true))
        assertEquals(347, total(true, true))
        for (u in listOf(false, true)) for (m in listOf(false, true)) assertTrue(total(u, m) <= 347)
    }

    @Test fun drawer_open_on_924_dp_keeps_the_full_cap_and_the_host_app_has_room() {
        assertEquals(376, DrawerMetrics.maxHeightDp(924, true, true))
        assertEquals(476, DrawerMetrics.KEYBOARD_CHROME + DrawerMetrics.maxHeightDp(924)) // host app gets 448
        assertEquals(562, DrawerMetrics.KEYBOARD_CHROME + 34 + 52 + DrawerMetrics.maxHeightDp(924, true, true)) // host app gets 362
        for (screen in listOf(880, 900, 924)) {
            assertEquals(376, DrawerMetrics.maxHeightDp(screen))
        }
    }
}
