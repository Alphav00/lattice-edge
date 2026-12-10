package dev.lattice.edge.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeculativeFailureMemoryTest {
    private val on = SpeculativeMode.ON

    @Test fun nothingBlockedInitially() {
        assertFalse(SpeculativeFailureMemory().blocked(on, "/m", GemmaBackend.GPU))
    }

    @Test fun failureBlocksSameModelAndBackend() {
        val m = SpeculativeFailureMemory()
        m.remember("/m", GemmaBackend.GPU)
        assertTrue(m.blocked(on, "/m", GemmaBackend.GPU))
        assertTrue(m.blocked(on, "/m", GemmaBackend.GPU))
    }

    @Test fun differentModelOrBackendIsTriedAgain() {
        val m = SpeculativeFailureMemory()
        m.remember("/m", GemmaBackend.GPU)
        assertFalse(m.blocked(on, "/other", GemmaBackend.GPU))
        assertFalse(m.blocked(on, "/m", null))
    }

    @Test fun settingOffClearsMemory() {
        val m = SpeculativeFailureMemory()
        m.remember("/m", GemmaBackend.GPU)
        assertFalse(m.blocked(SpeculativeMode.OFF, "/m", GemmaBackend.GPU))
        assertFalse(m.blocked(on, "/m", GemmaBackend.GPU))
    }
}
