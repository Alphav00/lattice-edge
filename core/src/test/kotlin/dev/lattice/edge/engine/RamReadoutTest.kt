package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RamReadoutTest {
    private val gb = 1024L * 1024 * 1024
    private val mb = 1024L * 1024

    @Test fun headroom_is_free_memory_minus_the_reserve() {
        // 12 GB phone, 20 percent reserve = 2.4 GB; 6 GB free leaves 3.6 GB.
        val head = RamReadout.headroomBytes(6 * gb, 12 * gb, 200 * mb)
        assertEquals(6 * gb - 12 * gb / 100 * 20, head)
        assertEquals(0, RamReadout.headroomBytes(1 * gb, 12 * gb, 200 * mb))
    }

    @Test fun largest_model_agrees_with_the_engine_budget_rule() {
        val total = 12 * gb
        val avail = 6 * gb
        val low = 200 * mb
        val head = RamReadout.headroomBytes(avail, total, low)
        for (w in RamReadout.WINDOWS) {
            val fit = RamReadout.largestModelBytes(head, w)
            assertTrue("window $w", fit > 0)
            assertTrue("window $w fits", MemoryBudget.fitsAlongside(fit, w, avail, total, low))
            assertFalse("window $w plus 16 MB", MemoryBudget.fitsAlongside(fit + 16 * mb, w, avail, total, low))
        }
        assertEquals(0, RamReadout.largestModelBytes(100 * mb, 8_192))
    }

    @Test fun rows_are_plain_and_empty_for_unknown_input() {
        assertTrue(RamReadout.rows(0, 0, 0).isEmpty())
        val rows = RamReadout.rows(12 * gb, 6 * gb, 200 * mb, appBytes = 700 * mb)
        assertEquals("12.0 GB", rows.first { it.label == "Phone RAM" }.value)
        assertEquals("6.0 GB", rows.first { it.label == "Free now" }.value)
        assertEquals("700 MB", rows.first { it.label == "This app uses" }.value)
        assertEquals(5 + RamReadout.WINDOWS.size, rows.size)
        assertEquals("none fits", RamReadout.rows(12 * gb, 2 * gb, 200 * mb).last().value)
    }
}
