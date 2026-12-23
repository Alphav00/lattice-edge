package dev.lattice.edge.engine

import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The EngineConfig path for MTP: lossless ON, lossless ADAPTIVE, and no config when off. */
class GemmaSpeculativeConfigTest {

    @Test fun off_passes_no_speculative_config() {
        assertNull(GemmaEngine.speculativeConfig(SpeculativeMode.OFF))
    }

    @Test fun on_uses_lossless_speculative_decoding() {
        val config = GemmaEngine.speculativeConfig(SpeculativeMode.ON)
        assertEquals(SpeculativeDecodingMode.ON, config?.mode)
        assertEquals(0f, config?.lenience!!, 0f)
    }

    @Test fun adaptive_uses_lossless_adaptive_decoding() {
        val config = GemmaEngine.speculativeConfig(SpeculativeMode.ADAPTIVE)
        assertEquals(SpeculativeDecodingMode.ADAPTIVE, config?.mode)
        assertEquals(0f, config?.lenience!!, 0f)
    }
}
