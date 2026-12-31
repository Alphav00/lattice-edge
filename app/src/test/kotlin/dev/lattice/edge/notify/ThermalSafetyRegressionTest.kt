package dev.lattice.edge.notify

import dev.lattice.edge.context.SecretaryDeliveryMode
import dev.lattice.edge.engine.EngineCoordinator
import dev.lattice.edge.power.ThermalPolicy
import dev.lattice.edge.power.ThermalTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test pack (Item 4 - Idle thermal safety, JVM only).
 */
class ThermalSafetyRegressionTest {
    @Test
    fun background_inference_is_off_by_default() {
        SecretaryLoop.resetTestHooks()
        assertEquals(SecretaryDeliveryMode.OFF, SecretaryLoop.mode)
        val (allowed, reason) = SecretaryLoop.canRunBackgroundInference(ctx = null)
        assertFalse("Expected background inference disabled by default", allowed)
        assertTrue(reason.contains("OFF", ignoreCase = true))
    }

    @Test
    fun thermal_throttle_blocks_background_inference() {
        SecretaryLoop.resetTestHooks()
        try {
            SecretaryLoop.mode = SecretaryDeliveryMode.REQUIRE_USER_TAP
            SecretaryLoop.thermalBlockReasonProvider = { "Device hot: heavy local models throttled." }
            val (allowed, reason) = SecretaryLoop.canRunBackgroundInference(ctx = null)
            assertFalse("Expected thermal gate to block background inference", allowed)
            assertTrue(reason.contains("hot", ignoreCase = true))
            assertTrue(ThermalPolicy.forTier(ThermalTier.SEVERE).throttleHeavyModels)
        } finally {
            SecretaryLoop.resetTestHooks()
        }
    }

    @Test
    fun power_save_mode_blocks_background_inference() {
        SecretaryLoop.resetTestHooks()
        try {
            SecretaryLoop.mode = SecretaryDeliveryMode.REQUIRE_USER_TAP
            SecretaryLoop.powerSaveProvider = { true }
            val (allowed, reason) = SecretaryLoop.canRunBackgroundInference(ctx = null)
            assertFalse("Expected Battery Saver gate to block background inference", allowed)
            assertTrue(reason.contains("Battery Saver", ignoreCase = true))
        } finally {
            SecretaryLoop.resetTestHooks()
        }
    }

    @Test
    fun global_concurrency_cap_blocks_overlapping_drafts() {
        SecretaryLoop.resetTestHooks()
        try {
            SecretaryLoop.mode = SecretaryDeliveryMode.REQUIRE_USER_TAP
            assertTrue(SecretaryLoop.tryAcquireDraftSlotForTest())
            val (allowed, reason) = SecretaryLoop.canRunBackgroundInference(ctx = null)
            assertFalse("Expected second overlapping draft to be blocked", allowed)
            assertTrue(reason.contains("already in flight", ignoreCase = true))
            SecretaryLoop.releaseDraftSlotForTest()
            val (allowedAfter, _) = SecretaryLoop.canRunBackgroundInference(ctx = null)
            assertTrue("Expected slot release to re-enable inference when cool", allowedAfter)
        } finally {
            SecretaryLoop.resetTestHooks()
        }
    }

    @Test
    fun idle_unload_window_is_ten_minutes() {
        assertEquals(10 * 60_000L, EngineCoordinator.IDLE_UNLOAD_MS)
        assertEquals(60_000L, EngineCoordinator.IDLE_CHECK_MS)
    }
}
