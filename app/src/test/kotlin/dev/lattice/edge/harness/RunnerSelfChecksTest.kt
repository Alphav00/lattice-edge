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
    fun embedder_absent_reports_honest_bm25_fallback_never_pass() {
        val dir = tempFolder.newFolder("models-empty")
        val res = RunnerSelfChecks.checkEmbedderPresence(dir)
        assertEquals(SelfCheckStatus.SYNTHETIC_FALLBACK, res.status)
        assertEquals("BM25 FALLBACK", res.modeLabel)
        assertTrue(res.detail.contains("BM25", ignoreCase = true))
        assertTrue(res.detail.contains("no fake vector", ignoreCase = true))
    }

    @Test
    fun secretary_without_live_pixel_proof_is_labeled_synthetic_seam_even_if_model_loaded() {
        val off = RunnerSelfChecks.checkSecretaryPipeline("OFF", hasLiveModel = false)
        assertEquals(SelfCheckStatus.SYNTHETIC_FALLBACK, off.status)
        assertEquals("SYNTHETIC SEAM", off.modeLabel)

        val loadedNoProof = RunnerSelfChecks.checkSecretaryPipeline(
            "REQUIRE_USER_TAP",
            hasLiveModel = true,
            liveNotificationProofVerified = false,
        )
        assertEquals(SelfCheckStatus.SYNTHETIC_FALLBACK, loadedNoProof.status)
        assertEquals("SYNTHETIC SEAM", loadedNoProof.modeLabel)
    }

    @Test
    fun placeholder_strip_check_passes_real_gate() {
        val res = RunnerSelfChecks.checkPlaceholderStrip()
        assertEquals(SelfCheckStatus.PASS, res.status)
        assertEquals("REAL GATE CHECK", res.modeLabel)
    }

    @Test
    fun idle_thermal_asserts_both_allowed_and_blocked_gate_decisions() {
        val cool = ThermalPolicy.forTier(ThermalTier.NONE)
        val hot = ThermalPolicy.forTier(ThermalTier.SEVERE)

        // Allowed when cool and not in Battery Saver.
        val allowedOk = RunnerSelfChecks.checkIdleThermal(cool, powerSaveMode = false, wakeLockHeld = false, backgroundAllowed = true)
        assertEquals(SelfCheckStatus.PASS, allowedOk.status)
        assertTrue(allowedOk.detail.contains("decision=ALLOWED"))

        // Blocked when hot or in Battery Saver passes only if gate actually blocks.
        val hotBlocked = RunnerSelfChecks.checkIdleThermal(hot, powerSaveMode = false, wakeLockHeld = false, backgroundAllowed = false)
        assertEquals(SelfCheckStatus.PASS, hotBlocked.status)
        assertTrue(hotBlocked.detail.contains("decision=BLOCKED"))

        val saverBlocked = RunnerSelfChecks.checkIdleThermal(cool, powerSaveMode = true, wakeLockHeld = false, backgroundAllowed = false)
        assertEquals(SelfCheckStatus.PASS, saverBlocked.status)

        // Allowing background inference while hot or in Battery Saver MUST fail.
        val hotAllowedBug = RunnerSelfChecks.checkIdleThermal(hot, powerSaveMode = false, wakeLockHeld = false, backgroundAllowed = true)
        assertEquals(SelfCheckStatus.FAIL, hotAllowedBug.status)

        val saverAllowedBug = RunnerSelfChecks.checkIdleThermal(cool, powerSaveMode = true, wakeLockHeld = false, backgroundAllowed = true)
        assertEquals(SelfCheckStatus.FAIL, saverAllowedBug.status)

        // Held wakelock MUST fail.
        val wakelockBad = RunnerSelfChecks.checkIdleThermal(cool, powerSaveMode = false, wakeLockHeld = true, backgroundAllowed = true)
        assertEquals(SelfCheckStatus.FAIL, wakelockBad.status)
    }
}
