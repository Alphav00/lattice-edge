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
    }

    @Test fun offSettingNeverEnables() {
        assertFalse(SpeculativePolicy.effective(SpeculativeMode.OFF, GemmaBackend.GPU).enabled)
    }

    @Test fun onEnablesOnGpuOnly() {
        assertTrue(SpeculativePolicy.effective(SpeculativeMode.ON, GemmaBackend.GPU).enabled)
        assertFalse(SpeculativePolicy.effective(SpeculativeMode.ON, GemmaBackend.NPU).enabled)
        assertFalse(SpeculativePolicy.effective(SpeculativeMode.ON, null).enabled)
    }

    @Test fun reloadOnModeChange() {
        assertTrue(SpeculativePolicy.needsReload(SpeculativeMode.OFF, SpeculativeMode.ON))
        assertTrue(SpeculativePolicy.needsReload(null, SpeculativeMode.OFF))
        assertFalse(SpeculativePolicy.needsReload(SpeculativeMode.ON, SpeculativeMode.ON))
    }

    @Test fun retryOnlyWhenFlagWasOn() {
        assertTrue(SpeculativePolicy.retryWithoutFlag(true))
        assertFalse(SpeculativePolicy.retryWithoutFlag(false))
    }

    @Test fun tokensPerSecond() {
        assertEquals(50.0, SpeculativePolicy.tokensPerSecond(100, 2000)!!, 1e-9)
        assertNull(SpeculativePolicy.tokensPerSecond(0, 1000))
        assertNull(SpeculativePolicy.tokensPerSecond(10, 0))
        assertNotNull(SpeculativePolicy.tokensPerSecond(1, 1))
    }

    @Test fun keyDiffersByFlag() {
        val a = ConversationReuse.Key("c", "/m", "GPU", "s", emptyList(), "o", speculative = false)
        val b = a.copy(speculative = true)
        assertTrue(a != b)
    }
}
