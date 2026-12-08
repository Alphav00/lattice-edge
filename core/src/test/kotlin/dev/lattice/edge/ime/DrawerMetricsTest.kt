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

    @Test fun tall_screen_gets_the_full_cap() {
        // 2424 px at 1080 px / 412 dp is about 924 dp.
        assertEquals(376, DrawerMetrics.maxHeightDp(924))
        assertEquals(376, DrawerMetrics.maxHeightDp(2000))
    }

    @Test fun shorter_screens_shrink_the_cap_but_never_below_the_old_one() {
        assertEquals(327, DrawerMetrics.maxHeightDp(850)) // 850 * 75 / 100 = 637, minus 310
        assertEquals(300, DrawerMetrics.maxHeightDp(800))
        assertEquals(300, DrawerMetrics.maxHeightDp(412))
        assertEquals(300, DrawerMetrics.maxHeightDp(0))
    }

    @Test fun keyboard_with_drawer_open_stays_under_the_screen_share_on_the_reference_screen() {
        val screen = 924
        val total = DrawerMetrics.KEYBOARD_CHROME + DrawerMetrics.maxHeightDp(screen)
        assertEquals(686, total)
        assertTrue(total * 100 <= screen * DrawerMetrics.MAX_SCREEN_PERCENT)
    }
}
