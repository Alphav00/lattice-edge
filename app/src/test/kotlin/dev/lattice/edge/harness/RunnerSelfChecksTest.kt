package dev.lattice.edge.harness

import dev.lattice.edge.agent.Chunk
import dev.lattice.edge.agent.Hit
import dev.lattice.edge.power.ThermalPolicy
import dev.lattice.edge.power.ThermalTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RunnerSelfChecksTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val sampleSnapshot = SelfCheckDeviceSnapshot(
        headSha = "671c4ac73a81f932e3036c59c2d0399f622311ae",
        timestamp = "2026-12-29T19:20:00Z",
        batteryLevelPct = 53,
        isCharging = false,
        thermalStatus = "NONE (os=0)",
        powerSaveMode = false,
    )

    @Test
    fun embedder_absent_exercises_bm25_and_labels_fallback_hit() {
        val dir = tempFolder.newFolder("models-empty")
        val res = RunnerSelfChecks.checkEmbedderPresence(dir, snapshot = sampleSnapshot)
        assertEquals(SelfCheckStatus.SYNTHETIC_FALLBACK, res.status)
        assertEquals("BM25 FALLBACK (FILE ABSENT)", res.modeLabel)
        assertTrue(res.detail.contains("BM25 fixture hit=thermal_gate.txt"))
        assertTrue(res.detail.contains("no fake vector", ignoreCase = true))
        assertTrue(res.failureCondition.isNotBlank())
    }

    @Test
    fun embedder_bm25_miss_or_exception_fails() {
        val dir = tempFolder.newFolder("models-miss")
        val emptyMiss = RunnerSelfChecks.checkEmbedderPresence(
            dir,
            snapshot = sampleSnapshot,
            bm25Search = { emptyList() },
        )
        assertEquals(SelfCheckStatus.FAIL, emptyMiss.status)
        assertEquals("BM25 RETRIEVAL FAILED", emptyMiss.modeLabel)

        val wrongDocMiss = RunnerSelfChecks.checkEmbedderPresence(
            dir,
            snapshot = sampleSnapshot,
            bm25Search = {
                listOf(Hit(Chunk("fixture#1", "groceries.txt", 0, "apples"), 0.5f))
            },
        )
        assertEquals(SelfCheckStatus.FAIL, wrongDocMiss.status)

        val errorMiss = RunnerSelfChecks.checkEmbedderPresence(
            dir,
            snapshot = sampleSnapshot,
            bm25Search = { throw IllegalStateException("index corrupt") },
        )
        assertEquals(SelfCheckStatus.FAIL, errorMiss.status)
        assertTrue(errorMiss.detail.contains("index corrupt"))
    }

    @Test
    fun secretary_without_live_pixel_proof_is_untested_even_if_model_loaded() {
        val off = RunnerSelfChecks.checkSecretaryPipeline("OFF", hasLiveModel = false, snapshot = sampleSnapshot)
        assertEquals(SelfCheckStatus.UNTESTED, off.status)
        assertEquals("UNTESTED (NO LIVE PROOF)", off.modeLabel)

        val loadedNoProof = RunnerSelfChecks.checkSecretaryPipeline(
            "REQUIRE_USER_TAP",
            hasLiveModel = true,
            liveNotificationProofVerified = false,
            snapshot = sampleSnapshot,
        )
        assertEquals(SelfCheckStatus.UNTESTED, loadedNoProof.status)
        assertTrue(loadedNoProof.detail.contains("synthetic seam does not count as PASS"))

        val wrongMode = RunnerSelfChecks.checkSecretaryPipeline(
            "AUTONOMOUS_DISCLOSED",
            hasLiveModel = true,
            liveNotificationProofVerified = true,
            snapshot = sampleSnapshot,
        )
        assertEquals(SelfCheckStatus.UNTESTED, wrongMode.status)
    }

    @Test
    fun secretary_with_live_proof_and_require_user_tap_passes() {
        val res = RunnerSelfChecks.checkSecretaryPipeline(
            "REQUIRE_USER_TAP",
            hasLiveModel = true,
            liveNotificationProofVerified = true,
            snapshot = sampleSnapshot,
        )
        assertEquals(SelfCheckStatus.PASS, res.status)
        assertEquals("LIVE PIXEL PROOF", res.modeLabel)
    }

    @Test
    fun placeholder_strip_check_passes_real_gate() {
        val res = RunnerSelfChecks.checkPlaceholderStrip(snapshot = sampleSnapshot)
        assertEquals(SelfCheckStatus.PASS, res.status)
        assertEquals("REAL GATE CHECK", res.modeLabel)
    }

    @Test
    fun idle_thermal_invokes_production_gate_in_allowed_and_blocked_states() {
        val cool = ThermalPolicy.forTier(ThermalTier.NONE)
        val res = RunnerSelfChecks.checkIdleThermal(
            thermalPolicy = cool,
            powerSaveMode = false,
            wakeLockHeld = false,
            snapshot = sampleSnapshot,
        )
        assertEquals(SelfCheckStatus.PASS, res.status)
        assertEquals("PRODUCTION GATE CHECK", res.modeLabel)
        assertTrue(res.detail.contains("coolAllowed=true"))
        assertTrue(res.detail.contains("hotBlocked=true"))
        assertTrue(res.detail.contains("saverBlocked=true"))
        assertTrue(res.detail.contains("inFlightBlocked=true"))
        assertTrue(res.detail.contains("wakeLockHeld=false"))

        // A buggy gate that allows background inference while hot MUST fail.
        val buggyHotGate = RunnerSelfChecks.checkIdleThermal(
            thermalPolicy = cool,
            powerSaveMode = false,
            wakeLockHeld = false,
            snapshot = sampleSnapshot,
            gate = { _, _, _, _ -> true to "buggy_always_allow" },
        )
        assertEquals(SelfCheckStatus.FAIL, buggyHotGate.status)

        // Held wakelock (true) MUST fail.
        val wakelockBad = RunnerSelfChecks.checkIdleThermal(
            thermalPolicy = cool,
            powerSaveMode = false,
            wakeLockHeld = true,
            snapshot = sampleSnapshot,
        )
        assertEquals(SelfCheckStatus.FAIL, wakelockBad.status)
        assertTrue(wakelockBad.detail.contains("wakeLockHeld=true"))

        // Unobserved wakelock (null) MUST explicitly report UNOBSERVED and never misreport false.
        val wakelockUnobserved = RunnerSelfChecks.checkIdleThermal(
            thermalPolicy = cool,
            powerSaveMode = false,
            wakeLockHeld = null,
            snapshot = sampleSnapshot,
        )
        assertEquals(SelfCheckStatus.PASS, wakelockUnobserved.status)
        assertTrue(wakelockUnobserved.modeLabel.contains("UNOBSERVED"))
        assertTrue(wakelockUnobserved.detail.contains("wakeLockHeld=UNOBSERVED"))
        assertFalse(wakelockUnobserved.detail.contains("wakeLockHeld=false"))
    }

    @Test
    fun run_all_defaults_wakelock_to_unobserved() {
        val dir = tempFolder.newFolder("models-runall")
        val cool = ThermalPolicy.forTier(ThermalTier.NONE)
        val results = RunnerSelfChecks.runAll(
            modelsDir = dir,
            secretaryModeLabel = "OFF",
            hasLiveModel = false,
            thermalPolicy = cool,
            powerSaveMode = false,
            snapshot = sampleSnapshot,
        )
        val thermal = results.first { it.id == RunnerSelfChecks.THERMAL_SPEC.id }
        assertTrue(thermal.detail.contains("wakeLockHeld=UNOBSERVED"))
        assertFalse(thermal.detail.contains("wakeLockHeld=false"))
    }

    @Test
    fun default_snapshot_head_sha_uses_not_available_sentinel() {
        val snap = SelfCheckDeviceSnapshot()
        assertEquals("NOT_AVAILABLE", snap.headSha)
        assertFalse(snap.headSha.equals("unknown", ignoreCase = true))
    }

    @Test
    fun receipt_export_includes_all_required_metadata_fields() {
        val res = RunnerSelfChecks.checkPlaceholderStrip(snapshot = sampleSnapshot)
        val receipt = res.toReceiptText()
        assertTrue(receipt.contains("timestamp=2026-12-29T19:20:00Z"))
        assertTrue(receipt.contains("head_sha=671c4ac73a81f932e3036c59c2d0399f622311ae"))
        assertTrue(receipt.contains("battery=53%"))
        assertTrue(receipt.contains("charging=false"))
        assertTrue(receipt.contains("thermal=NONE (os=0)"))
        assertTrue(receipt.contains("battery_saver=false"))
        assertTrue(receipt.contains("failure_condition="))
    }

    @Test
    fun coverage_registry_exposes_untested_entries_and_formats_export() {
        val text = RunnerSelfChecks.formatCoverageRegistry()
        assertTrue(RunnerSelfChecks.coverageRegistry.size >= 6)
        assertTrue(RunnerSelfChecks.coverageRegistry.any { it.status.contains("UNTESTED") })
        assertTrue(text.contains("UNTESTED"))
        assertTrue(text.contains("Secretary pipeline"))
    }
}
