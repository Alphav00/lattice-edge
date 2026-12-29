package dev.lattice.edge.harness

import dev.lattice.edge.power.ThermalPolicy
import dev.lattice.edge.power.ThermalTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RunnerSelfChecksTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun embedder_absent_returns_honest_refusal_never_pass() {
        val dir = tempFolder.newFolder("models-empty")
        val res = RunnerSelfChecks.checkEmbedderPresence(dir)
        assertEquals(SelfCheckStatus.REFUSED, res.status)
        assertTrue(res.detail.contains("refusal", ignoreCase = true))
    }

    @Test
    fun secretary_without_live_model_is_labeled_synthetic_seam() {
        val res = RunnerSelfChecks.checkSecretaryPipeline("OFF", hasLiveModel = false)
        assertEquals(SelfCheckStatus.SYNTHETIC_FALLBACK, res.status)
        assertEquals("SYNTHETIC SEAM", res.modeLabel)
        assertTrue(res.detail.contains("not live proof", ignoreCase = true))
    }

    @Test
    fun placeholder_strip_check_passes_real_gate() {
        val res = RunnerSelfChecks.checkPlaceholderStrip()
        assertEquals(SelfCheckStatus.PASS, res.status)
        assertEquals("REAL GATE CHECK", res.modeLabel)
    }

    @Test
    fun idle_thermal_fails_if_wakelock_held_and_passes_when_clear() {
        val policy = ThermalPolicy.forTier(ThermalTier.NONE)
        val ok = RunnerSelfChecks.checkIdleThermal(policy, powerSaveMode = false, wakeLockHeld = false)
        assertEquals(SelfCheckStatus.PASS, ok.status)
        val bad = RunnerSelfChecks.checkIdleThermal(policy, powerSaveMode = false, wakeLockHeld = true)
        assertEquals(SelfCheckStatus.FAIL, bad.status)
    }
}
