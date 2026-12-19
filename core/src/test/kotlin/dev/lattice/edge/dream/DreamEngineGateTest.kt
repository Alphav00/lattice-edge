package dev.lattice.edge.dream

import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Test

class DreamEngineGateTest {
    private fun facts(
        s: DreamSettings = DreamSettings(),
        active: EngineId? = null,
        gemma: Boolean = true,
    ) = DreamEngineFacts(s, active, gemma)

    @Test fun on_device_runs_gemma() {
        assertEquals(DreamEngineDecision.Run(EngineId.GEMMA), DreamEngineGate.decide(facts(active = EngineId.GEMMA)))
        assertEquals(DreamEngineDecision.Run(EngineId.GEMMA), DreamEngineGate.decide(facts(active = null)))
    }

    @Test fun on_device_refuses_when_gguf_is_active() {
        assertEquals(DreamEngineDecision.Refuse(DreamRefusal.ENGINE_NOT_GEMMA), DreamEngineGate.decide(facts(active = EngineId.GGUF)))
    }

    @Test fun on_device_refuses_without_a_gemma_model() {
        assertEquals(DreamEngineDecision.Refuse(DreamRefusal.GEMMA_NOT_INSTALLED), DreamEngineGate.decide(facts(gemma = false)))
    }

    @Test fun an_old_settings_file_with_the_retired_open_webui_keys_still_loads_on_device() {
        val old = """{"engine":"OPEN_WEBUI","allowOpenWebUi":true}"""
        val loaded = DreamSettings.decode(old)
        assertEquals(DreamEngineDecision.Run(EngineId.GEMMA), DreamEngineGate.decide(facts(loaded)))
    }
}
