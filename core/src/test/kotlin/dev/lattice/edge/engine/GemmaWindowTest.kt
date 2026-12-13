package dev.lattice.edge.engine

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GemmaWindowTest {

    @Test fun unloaded_window_is_the_reduced_rung() {
        assertEquals(GemmaWindow.REDUCED, GemmaWindow.UNLOADED)
    }

    @Test fun turn_budget_follows_the_loaded_window() {
        val full = GemmaWindow.turnWindow(GemmaWindow.FULL, 1024)
        val reduced = GemmaWindow.turnWindow(GemmaWindow.UNLOADED, 1024)
        assertEquals(GemmaWindow.FULL, full.totalTokens)
        assertEquals(GemmaWindow.REDUCED, reduced.totalTokens)
        assertTrue(reduced.inputBudget < full.inputBudget)
        // The engine caps the reply at half the loaded window, not half of the 8192 ladder value.
        assertEquals(4096, ContextBudget.outputCap(8192, full.totalTokens))
        assertEquals(2048, ContextBudget.outputCap(8192, reduced.totalTokens))
    }

    @Test fun full_window_loads_first() {
        val tried = mutableListOf<Int>()
        val r = GemmaWindow.load { tried += it; "ok" }
        assertEquals(listOf(8192), tried)
        assertEquals(8192, r.window)
    }

    @Test fun failure_at_8192_retries_once_at_4096_and_reports_it() {
        val tried = mutableListOf<Int>()
        val r = GemmaWindow.load { tried += it; if (it == 8192) error("kv cache too big") else "ok" }
        assertEquals(listOf(8192, 4096), tried)
        assertEquals(4096, r.window)
    }

    @Test fun both_windows_failing_throws_the_4096_failure() {
        val tried = mutableListOf<Int>()
        val big = IllegalStateException("8192")
        val small = IllegalStateException("4096")
        try {
            GemmaWindow.load { tried += it; throw if (it == 8192) big else small }
            fail("expected a failure")
        } catch (t: IllegalStateException) {
            assertSame(small, t)
            assertSame(big, t.suppressed.single())
        }
        assertEquals(listOf(8192, 4096), tried)
    }

    @Test fun cancellation_is_not_retried() {
        val tried = mutableListOf<Int>()
        try {
            GemmaWindow.load { tried += it; throw CancellationException("stop") }
            fail("expected cancellation")
        } catch (_: CancellationException) {
        }
        assertEquals(listOf(8192), tried)
    }

    /** The order GemmaEngine follows: both windows on NPU before GPU is tried. */
    @Test fun same_backend_retries_before_next_backend() {
        val tried = mutableListOf<String>()
        val r = try {
            GemmaWindow.load { w -> tried += "NPU@$w"; error("npu") }
        } catch (_: IllegalStateException) {
            GemmaWindow.load { w -> tried += "GPU@$w"; "gpu" }
        }
        assertEquals(listOf("NPU@8192", "NPU@4096", "GPU@8192"), tried)
        assertEquals(8192, r.window)
    }
}
