package dev.lattice.edge.dream

import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Test

class DreamEngineGateTest {
    private fun facts(
        s: DreamSettings = DreamSettings(),
        active: EngineId? = null,
        gemma: Boolean = true,
        unmetered: Boolean = true,
        healthy: Boolean = true,
    ) = DreamEngineFacts(s, active, gemma, unmetered, healthy)

    private val owui = DreamSettings(engine = DreamEngineChoice.OPEN_WEBUI, allowOpenWebUi = true)

    @Test fun on_device_runs_gemma_without_cloud() {
        assertEquals(DreamEngineDecision.Run(EngineId.GEMMA, cloud = false), DreamEngineGate.decide(facts(active = EngineId.GEMMA)))
        assertEquals(DreamEngineDecision.Run(EngineId.GEMMA, cloud = false), DreamEngineGate.decide(facts(active = null)))
    }

    @Test fun on_device_refuses_when_gguf_is_active() {
        assertEquals(DreamEngineDecision.Refuse(DreamRefusal.ENGINE_NOT_GEMMA), DreamEngineGate.decide(facts(active = EngineId.GGUF)))
    }

    @Test fun on_device_refuses_without_a_gemma_model() {
        assertEquals(DreamEngineDecision.Refuse(DreamRefusal.GEMMA_NOT_INSTALLED), DreamEngineGate.decide(facts(gemma = false)))
    }

    @Test fun open_webui_needs_its_own_switch() {
        val off = owui.copy(allowOpenWebUi = false)
        assertEquals(DreamEngineDecision.Refuse(DreamRefusal.OPEN_WEBUI_NOT_ALLOWED), DreamEngineGate.decide(facts(off)))
    }

    @Test fun open_webui_needs_unmetered_network_and_a_healthy_server() {
        assertEquals(DreamEngineDecision.Refuse(DreamRefusal.METERED_NETWORK), DreamEngineGate.decide(facts(owui, unmetered = false)))
        assertEquals(DreamEngineDecision.Refuse(DreamRefusal.OPEN_WEBUI_UNHEALTHY), DreamEngineGate.decide(facts(owui, healthy = false)))
    }

    @Test fun open_webui_runs_with_the_cloud_gather_and_ignores_the_local_engine() {
        assertEquals(DreamEngineDecision.Run(EngineId.OWUI, cloud = true), DreamEngineGate.decide(facts(owui, active = EngineId.GGUF, gemma = false)))
    }

    @Test fun open_webui_is_off_by_default() {
        assertEquals(false, DreamSettings().allowOpenWebUi)
        assertEquals(DreamEngineChoice.ON_DEVICE, DreamSettings().engine)
    }
}
