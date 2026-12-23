package dev.lattice.edge.engine

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class SpeculativePolicyTest {
    @Test fun defaultIsOff() {
        assertEquals(SpeculativeMode.OFF, SpeculativeMode.DEFAULT)
        assertEquals(SpeculativeMode.OFF, SpeculativeMode.fromStored(null))
        assertEquals(SpeculativeMode.OFF, SpeculativeMode.fromStored("garbage"))
        assertEquals(SpeculativeMode.ON, SpeculativeMode.fromStored("ON"))
        assertEquals(SpeculativeMode.ADAPTIVE, SpeculativeMode.fromStored("ADAPTIVE"))
        assertEquals(SpeculativeMode.OFF, SpeculativeMode.fromStored("OFF"))
    }

    @Test fun offSettingNeverEnables() {
        assertFalse(SpeculativePolicy.effective(SpeculativeMode.OFF, GemmaBackend.GPU).enabled)
    }

    @Test fun onUsesOnOnGpuAndAdaptiveOnCpuFallback() {
        val gpu = SpeculativePolicy.effective(SpeculativeMode.ON, GemmaBackend.GPU)
        assertTrue(gpu.enabled)
        assertEquals(SpeculativeMode.ON, gpu.mode)
        val cpu = SpeculativePolicy.effective(SpeculativeMode.ON, null)
        assertTrue(cpu.enabled)
        assertEquals(SpeculativeMode.ADAPTIVE, cpu.mode)
    }

    @Test fun adaptiveStaysAdaptiveOnGpuAndCpuFallback() {
        val gpu = SpeculativePolicy.effective(SpeculativeMode.ADAPTIVE, GemmaBackend.GPU)
        assertTrue(gpu.enabled)
        assertEquals(SpeculativeMode.ADAPTIVE, gpu.mode)
        val cpu = SpeculativePolicy.effective(SpeculativeMode.ADAPTIVE, null)
        assertTrue(cpu.enabled)
        assertEquals(SpeculativeMode.ADAPTIVE, cpu.mode)
    }

    @Test fun npuDisablesBothOnAndAdaptive() {
        val on = SpeculativePolicy.effective(SpeculativeMode.ON, GemmaBackend.NPU)
        assertFalse(on.enabled)
        assertEquals(SpeculativeMode.OFF, on.mode)
        val adaptive = SpeculativePolicy.effective(SpeculativeMode.ADAPTIVE, GemmaBackend.NPU)
        assertFalse(adaptive.enabled)
        assertEquals(SpeculativeMode.OFF, adaptive.mode)
    }

    @Test fun speculativeConfigSpecMapsLosslessModes() {
        assertNull(SpeculativePolicy.speculativeConfigSpec(SpeculativeMode.OFF))
        assertEquals(
            SpeculativePolicy.ConfigSpec(SpeculativeMode.ON, lenience = 0f),
            SpeculativePolicy.speculativeConfigSpec(SpeculativeMode.ON),
        )
        assertEquals(
            SpeculativePolicy.ConfigSpec(SpeculativeMode.ADAPTIVE, lenience = 0f),
            SpeculativePolicy.speculativeConfigSpec(SpeculativeMode.ADAPTIVE),
        )
    }

    @Test fun reloadOnModeChange() {
        assertTrue(SpeculativePolicy.needsReload(SpeculativeMode.OFF, SpeculativeMode.ON))
        assertTrue(SpeculativePolicy.needsReload(SpeculativeMode.ON, SpeculativeMode.ADAPTIVE))
        assertTrue(SpeculativePolicy.needsReload(null, SpeculativeMode.OFF))
        assertFalse(SpeculativePolicy.needsReload(SpeculativeMode.ON, SpeculativeMode.ON))
    }

    @Test fun retryOnlyWhenSpeculationActiveAndNotOom() {
        assertFalse(SpeculativePolicy.retryWithoutSpeculation(SpeculativeMode.OFF))
        assertTrue(SpeculativePolicy.retryWithoutSpeculation(SpeculativeMode.ON))
        assertTrue(SpeculativePolicy.retryWithoutSpeculation(SpeculativeMode.ADAPTIVE))
        assertFalse(
            SpeculativePolicy.retryWithoutSpeculation(
                SpeculativeMode.ON,
                OutOfMemoryError("KV cache allocation failed"),
                GemmaBackend.GPU,
            ),
        )
        assertFalse(
            SpeculativePolicy.retryWithoutSpeculation(
                SpeculativeMode.ON,
                RuntimeException("std::bad_alloc"),
                GemmaBackend.GPU,
            ),
        )
        assertFalse(
            SpeculativePolicy.retryWithoutSpeculation(
                SpeculativeMode.ADAPTIVE,
                IllegalStateException("cannot allocate memory"),
                null,
            ),
        )
        assertTrue(
            SpeculativePolicy.retryWithoutSpeculation(
                SpeculativeMode.ON,
                IllegalStateException("MTP drafter unsupported"),
                GemmaBackend.GPU,
            ),
        )
    }

    @Test fun oomAtFullWindowRetriesReducedWindowBeforePoisoning() {
        val memory = SpeculativeFailureMemory()
        val attempts = mutableListOf<Pair<Int, SpeculativeMode>>()
        val loaded = GemmaWindow.load { window ->
            val decision = SpeculativePolicy.effective(SpeculativeMode.ON, GemmaBackend.GPU)
            val skipped = decision.enabled && memory.blocked(SpeculativeMode.ON, "/m", GemmaBackend.GPU)
            val applied = if (decision.enabled && !skipped) decision.mode else SpeculativeMode.OFF
            attempts += window to applied
            try {
                if (window == GemmaWindow.FULL) throw OutOfMemoryError("out of memory at 8192")
                applied
            } catch (t: Throwable) {
                if (t is VirtualMachineError || !SpeculativePolicy.retryWithoutSpeculation(applied, t, GemmaBackend.GPU)) throw t
                memory.remember("/m", GemmaBackend.GPU)
                attempts += window to SpeculativeMode.OFF
                SpeculativeMode.OFF
            }
        }
        assertEquals(GemmaWindow.REDUCED, loaded.window)
        assertEquals(SpeculativeMode.ON, loaded.value)
        assertEquals(listOf(GemmaWindow.FULL to SpeculativeMode.ON, GemmaWindow.REDUCED to SpeculativeMode.ON), attempts)
        assertFalse(memory.blocked(SpeculativeMode.ON, "/m", GemmaBackend.GPU))
    }

    @Test fun nonMemoryFailurePoisonsAndRetriesOff() {
        val memory = SpeculativeFailureMemory()
        val attempts = mutableListOf<Pair<Int, SpeculativeMode>>()
        val loaded = GemmaWindow.load { window ->
            val decision = SpeculativePolicy.effective(SpeculativeMode.ON, GemmaBackend.GPU)
            val skipped = decision.enabled && memory.blocked(SpeculativeMode.ON, "/m", GemmaBackend.GPU)
            val applied = if (decision.enabled && !skipped) decision.mode else SpeculativeMode.OFF
            attempts += window to applied
            try {
                if (applied != SpeculativeMode.OFF) throw IllegalStateException("MTP drafter missing")
                applied
            } catch (t: Throwable) {
                if (t is VirtualMachineError || !SpeculativePolicy.retryWithoutSpeculation(applied, t, GemmaBackend.GPU)) throw t
                memory.remember("/m", GemmaBackend.GPU)
                attempts += window to SpeculativeMode.OFF
                SpeculativeMode.OFF
            }
        }
        assertEquals(GemmaWindow.FULL, loaded.window)
        assertEquals(SpeculativeMode.OFF, loaded.value)
        assertEquals(listOf(GemmaWindow.FULL to SpeculativeMode.ON, GemmaWindow.FULL to SpeculativeMode.OFF), attempts)
        assertTrue(memory.blocked(SpeculativeMode.ON, "/m", GemmaBackend.GPU))
    }

    @Test fun tokensPerSecond() {
        assertEquals(50.0, SpeculativePolicy.tokensPerSecond(100, 2000)!!, 1e-9)
        assertNull(SpeculativePolicy.tokensPerSecond(0, 1000))
        assertNull(SpeculativePolicy.tokensPerSecond(10, 0))
        assertNotNull(SpeculativePolicy.tokensPerSecond(1, 1))
    }

    @Test fun keyDiffersBySpeculativeMode() {
        val off = ConversationReuse.Key("c", "/m", "GPU", "s", emptyList(), "o", speculative = SpeculativeMode.OFF)
        val on = off.copy(speculative = SpeculativeMode.ON)
        val adaptive = off.copy(speculative = SpeculativeMode.ADAPTIVE)
        assertTrue(off != on)
        assertTrue(off != adaptive)
        assertTrue(on != adaptive)
    }
}
