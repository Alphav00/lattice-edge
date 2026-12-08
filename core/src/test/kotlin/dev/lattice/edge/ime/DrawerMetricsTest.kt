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

    @Test fun shorter_screens_keep_the_keyboard_within_eighty_percent() {
        assertEquals(376, DrawerMetrics.maxHeightDp(800)) // 800 * 80 / 100 = 640, minus 66 = 574, capped at 376
        assertEquals(376, DrawerMetrics.maxHeightDp(553)) // 442 - 66 = 376
        assertEquals(375, DrawerMetrics.maxHeightDp(552)) // 441 - 66 = 375
        assertEquals(246, DrawerMetrics.maxHeightDp(390)) // 312 - 66
    }

    @Test fun floor_is_half_the_height_on_very_short_screens() {
        assertEquals(100, DrawerMetrics.maxHeightDp(200)) // 160 - 66 = 94, floor min(300, 100)
        assertEquals(50, DrawerMetrics.maxHeightDp(100))
        assertEquals(0, DrawerMetrics.maxHeightDp(0))
    }

    @Test fun chrome_with_drawer_open_has_no_macro_pad() {
        assertEquals(244, DrawerMetrics.PAD)
        assertEquals(42, DrawerMetrics.HUD)
        assertEquals(18 + 42 + 6, DrawerMetrics.KEYBOARD_CHROME)
        assertEquals(66, DrawerMetrics.KEYBOARD_CHROME)
        assertEquals(310, DrawerMetrics.KEYBOARD_CHROME_CLOSED)
        assertEquals(DrawerMetrics.KEYBOARD_CHROME + DrawerMetrics.PAD, DrawerMetrics.KEYBOARD_CHROME_CLOSED)
    }

    @Test fun keyboard_with_drawer_open_fits_eighty_percent_from_880_dp() {
        for (screen in listOf(880, 900, 924)) {
            val total = DrawerMetrics.KEYBOARD_CHROME + DrawerMetrics.maxHeightDp(screen)
            assertEquals(442, total)
            assertTrue(total * 100 <= screen * DrawerMetrics.MAX_SCREEN_PERCENT)
        }
    }

    @Test fun host_app_keeps_at_least_300_dp_on_a_924_dp_screen_with_the_full_drawer() {
        val total = DrawerMetrics.KEYBOARD_CHROME + DrawerMetrics.maxHeightDp(924)
        assertEquals(376, DrawerMetrics.maxHeightDp(924))
        assertEquals(482, 924 - total)
        assertTrue(924 - total >= 300)
    }

    @Test fun issue_96_keyboard_height_at_390_dp() {
        // Drawer open: 66 + 246 = 312 (80 percent). Before: 310 + 195 = 505, taller than the screen.
        assertEquals(312, DrawerMetrics.KEYBOARD_CHROME + DrawerMetrics.maxHeightDp(390))
        // Drawer closed: 310 (the pad is back), the drawer adds nothing.
        assertEquals(310, DrawerMetrics.KEYBOARD_CHROME_CLOSED)
    }
}
