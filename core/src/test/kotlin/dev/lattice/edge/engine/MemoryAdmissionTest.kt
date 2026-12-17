package dev.lattice.edge.engine

import dev.lattice.edge.engine.MemoryAdmission.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryAdmissionTest {
    private val gb = 1_000_000_000L
    private val threshold = 400_000_000L

    @Test fun a_gemma_load_on_a_12_gb_phone_with_room_is_ok() {
        assertEquals(Verdict.Ok, MemoryAdmission.check(3 * gb, 4096, availBytes = 7 * gb, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = false))
    }

    @Test fun a_tight_load_is_allowed_with_a_warning_when_the_system_is_not_low() {
        val v = MemoryAdmission.check(3 * gb, 4096, availBytes = 2 * gb, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = false)
        assertTrue(v is Verdict.Warn)
    }

    @Test fun a_tight_load_is_refused_when_the_system_reports_low_memory() {
        val v = MemoryAdmission.check(3 * gb, 4096, availBytes = 2 * gb, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = true)
        assertTrue(v is Verdict.Refuse)
        assertTrue((v as Verdict.Refuse).message.contains("Close other apps"))
    }

    @Test fun low_memory_alone_does_not_refuse_a_model_that_fits_in_what_is_free() {
        assertEquals(Verdict.Ok, MemoryAdmission.check(1 * gb, 2048, availBytes = 4 * gb, totalBytes = 8 * gb, lowMemoryThresholdBytes = threshold, lowMemory = true))
    }

    @Test fun a_model_bigger_than_the_phone_is_refused_even_with_memory_free() {
        val v = MemoryAdmission.check(7 * gb, 8192, availBytes = 7 * gb, totalBytes = 8 * gb, lowMemoryThresholdBytes = threshold, lowMemory = false)
        assertTrue(v is Verdict.Refuse)
        assertTrue((v as Verdict.Refuse).message.contains("smaller model"))
    }

    @Test fun unknown_sizes_never_refuse() {
        assertEquals(Verdict.Ok, MemoryAdmission.check(0, null, 0, 0, 0, lowMemory = true))
        assertEquals(Verdict.Ok, MemoryAdmission.check(3 * gb, null, availBytes = 0, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = true))
    }
}
