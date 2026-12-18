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

    @Test fun a_second_conversation_on_a_12_gb_phone_with_room_goes_ahead() {
        // 4096 tokens x 64 KiB = 268 MB of KV; 4 GB free leaves far more than the 2.4 GB reserve.
        assertEquals(null, MemoryAdmission.secondConversation(4096, availBytes = 4 * gb, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = false))
    }

    @Test fun a_second_conversation_is_refused_when_it_would_eat_the_reserve() {
        // 2.5 GB free minus 268 MB KV is under the 2.4 GB reserve (20% of 12 GB): Nano does the job instead.
        val why = MemoryAdmission.secondConversation(4096, availBytes = 2_500_000_000L, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = false)
        assertTrue(why!!.contains("second conversation needs about 268 MB"))
    }

    @Test fun a_second_conversation_is_refused_whenever_the_system_reports_low_memory() {
        assertEquals("the phone reports low memory", MemoryAdmission.secondConversation(1024, availBytes = 8 * gb, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = true))
    }

    @Test fun a_larger_window_needs_more_room_for_the_second_conversation() {
        val small = MemoryAdmission.secondConversation(2048, availBytes = 3 * gb, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = false)
        val large = MemoryAdmission.secondConversation(16384, availBytes = 3 * gb, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = false)
        assertEquals(null, small)
        assertTrue(large != null)
    }

    @Test fun a_second_conversation_fails_closed_when_memory_figures_are_unknown() {
        assertEquals(MemoryAdmission.MEMORY_UNKNOWN, MemoryAdmission.secondConversation(4096, availBytes = 0, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold, lowMemory = false))
        assertEquals(MemoryAdmission.MEMORY_UNKNOWN, MemoryAdmission.secondConversation(4096, availBytes = 4 * gb, totalBytes = 0, lowMemoryThresholdBytes = threshold, lowMemory = false))
    }

    @Test fun capacity_refuses_only_a_model_bigger_than_the_whole_phone() {
        assertEquals(null, MemoryAdmission.capacity(3 * gb, 4096, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold))
        val tooBig = MemoryAdmission.capacity(14 * gb, 4096, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold)
        assertTrue(tooBig!!.contains("Pick a smaller model"))
        assertEquals(null, MemoryAdmission.capacity(0, 4096, totalBytes = 12 * gb, lowMemoryThresholdBytes = threshold))
    }
}
