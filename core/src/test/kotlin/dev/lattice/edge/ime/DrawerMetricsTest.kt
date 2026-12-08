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
        assertEquals(330, DrawerMetrics.maxHeightDp(800)) // 800 * 80 / 100 = 640, minus 310
        assertEquals(329, DrawerMetrics.maxHeightDp(799))
    }

    @Test fun floor_is_half_the_height_up_to_the_old_cap() {
        assertEquals(195, DrawerMetrics.maxHeightDp(390))
        assertEquals(300, DrawerMetrics.maxHeightDp(600))
        assertEquals(0, DrawerMetrics.maxHeightDp(0))
    }

    @Test fun keyboard_with_drawer_open_fits_eighty_percent_from_880_dp() {
        for (screen in listOf(880, 900, 924)) {
            val total = DrawerMetrics.KEYBOARD_CHROME + DrawerMetrics.maxHeightDp(screen)
            assertEquals(686, total)
            assertTrue(total * 100 <= screen * DrawerMetrics.MAX_SCREEN_PERCENT)
        }
    }
}
