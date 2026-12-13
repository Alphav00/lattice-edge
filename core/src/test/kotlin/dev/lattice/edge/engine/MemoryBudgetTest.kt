package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryBudgetTest {
    private val gb = 1024L * 1024 * 1024
    private val mb = 1024L * 1024

    @Test fun a_small_model_fits_next_to_another_on_a_12_gb_phone() {
        // 12 GB phone, 6 GB free with one model loaded, a 0.5 GB LiteRT-LM next: 6 - (0.625 + 0.5) leaves about 4.9 GB, above the 2.4 GB reserve.
        assertTrue(MemoryBudget.fitsAlongside(512 * mb, 6 * gb, 12 * gb, 256 * mb))
    }

    @Test fun two_large_models_take_turns() {
        // 3.5 GB free after a 2.5 GB model, then a 2.5 GB GGUF: 3.5 - 3.6 is below the reserve.
        assertFalse(MemoryBudget.fitsAlongside(2560 * mb, 3584 * mb, 12 * gb, 256 * mb))
    }

    @Test fun the_reserve_is_the_larger_of_twice_the_threshold_and_a_fifth_of_total() {
        assertEquals(12 * gb / 100 * 20, MemoryBudget.reserveBytes(12 * gb, 256 * mb))
        assertEquals(6 * gb, MemoryBudget.reserveBytes(12 * gb, 3 * gb))
    }

    @Test fun unknown_numbers_never_fit() {
        assertFalse(MemoryBudget.fitsAlongside(0, 6 * gb, 12 * gb, 256 * mb))
        assertFalse(MemoryBudget.fitsAlongside(512 * mb, 0, 12 * gb, 256 * mb))
        assertFalse(MemoryBudget.fitsAlongside(512 * mb, 6 * gb, 0, 256 * mb))
    }

    @Test fun exactly_at_the_reserve_still_fits() {
        val total = 10 * gb
        val file = 400 * mb
        val avail = MemoryBudget.reserveBytes(total, 0) + MemoryBudget.residentBytes(file)
        assertTrue(MemoryBudget.fitsAlongside(file, avail, total, 0))
        assertFalse(MemoryBudget.fitsAlongside(file, avail - 1, total, 0))
    }

    @Test fun window_aware_resident_bytes_scales_with_context_tokens() {
        val file = 1024L * mb
        val smallWindow = MemoryBudget.residentBytes(file, 2048)
        val mediumWindow = MemoryBudget.residentBytes(file, 4096)
        val largeWindow = MemoryBudget.residentBytes(file, 8192)
        assertEquals(MemoryBudget.residentBytes(file), mediumWindow)
        assertTrue(smallWindow < mediumWindow)
        assertTrue(mediumWindow < largeWindow)

        val total = 10 * gb
        val avail = MemoryBudget.reserveBytes(total, 0) + mediumWindow
        assertTrue(MemoryBudget.fitsAlongside(file, 2048, avail, total, 0))
        assertTrue(MemoryBudget.fitsAlongside(file, 4096, avail, total, 0))
        assertFalse(MemoryBudget.fitsAlongside(file, 8192, avail, total, 0))
    }
}
