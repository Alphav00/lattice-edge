package dev.lattice.edge.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalPolicyTest {

    @Test
    fun fromOsStatusMapsAllKnownTiers() {
        assertEquals(ThermalTier.NONE, ThermalTier.fromOsStatus(0))
        assertEquals(ThermalTier.LIGHT, ThermalTier.fromOsStatus(1))
        assertEquals(ThermalTier.MODERATE, ThermalTier.fromOsStatus(2))
        assertEquals(ThermalTier.SEVERE, ThermalTier.fromOsStatus(3))
        assertEquals(ThermalTier.CRITICAL, ThermalTier.fromOsStatus(4))
        assertEquals(ThermalTier.EMERGENCY, ThermalTier.fromOsStatus(5))
        assertEquals(ThermalTier.SHUTDOWN, ThermalTier.fromOsStatus(6))
    }

    @Test
    fun fromOsStatusClampsOutOfRangeValues() {
        assertEquals(ThermalTier.NONE, ThermalTier.fromOsStatus(-1))
        assertEquals(ThermalTier.NONE, ThermalTier.fromOsStatus(Int.MIN_VALUE))
        assertEquals(ThermalTier.SHUTDOWN, ThermalTier.fromOsStatus(7))
        assertEquals(ThermalTier.SHUTDOWN, ThermalTier.fromOsStatus(Int.MAX_VALUE))
    }

    @Test
    fun noneAndLightRunNormallyWithAmbientGate() {
        for (tier in listOf(ThermalTier.NONE, ThermalTier.LIGHT)) {
            val policy = ThermalPolicy.forTier(tier)
            assertEquals(tier, policy.tier)
            assertEquals(ThermalPolicy.NORMAL_AMBIENT_HZ, policy.ambientTargetHz)
            assertEquals(ThermalPolicy.NORMAL_ACTIVE_HZ, policy.activeTargetHz)
            assertFalse(policy.pauseAmbientAnimations)
            assertFalse(policy.throttleHeavyModels)
            assertFalse(policy.haltLocalInference)
            assertEquals(1.0, policy.idleUnloadWindowScale, 0.0)
            assertNull(policy.statusMessage)
            assertNull(policy.inferenceBlockReason())
        }
    }

    @Test
    fun moderateLowersCadenceAndShortensIdleUnloadWindow() {
        val policy = ThermalPolicy.forTier(ThermalTier.MODERATE)
        assertEquals(ThermalPolicy.MODERATE_AMBIENT_HZ, policy.ambientTargetHz)
        assertEquals(ThermalPolicy.MODERATE_ACTIVE_HZ, policy.activeTargetHz)
        assertFalse(policy.pauseAmbientAnimations)
        assertFalse(policy.throttleHeavyModels)
        assertFalse(policy.haltLocalInference)
        assertEquals(0.5, policy.idleUnloadWindowScale, 0.0)
        assertNotNull(policy.statusMessage)
        assertNull(policy.inferenceBlockReason())
    }

    @Test
    fun severePausesAmbientAndSignalsHeavyThrottle() {
        val policy = ThermalPolicy.forTier(ThermalTier.SEVERE)
        assertEquals(0, policy.ambientTargetHz)
        assertEquals(ThermalPolicy.MODERATE_ACTIVE_HZ - 10, policy.activeTargetHz)
        assertTrue(policy.pauseAmbientAnimations)
        assertTrue(policy.throttleHeavyModels)
        assertFalse(policy.haltLocalInference)
        assertEquals(0.1, policy.idleUnloadWindowScale, 0.0)
        assertNotNull(policy.statusMessage)
        assertNull(policy.inferenceBlockReason())
    }

    @Test
    fun criticalEmergencyShutdownHaltLocalInferenceWithMessage() {
        for (tier in listOf(ThermalTier.CRITICAL, ThermalTier.EMERGENCY, ThermalTier.SHUTDOWN)) {
            val policy = ThermalPolicy.forTier(tier)
            assertEquals(0, policy.ambientTargetHz)
            assertEquals(0, policy.activeTargetHz)
            assertTrue(policy.pauseAmbientAnimations)
            assertTrue(policy.throttleHeavyModels)
            assertTrue(policy.haltLocalInference)
            assertEquals(0.0, policy.idleUnloadWindowScale, 0.0)
            val reason = policy.inferenceBlockReason()
            assertNotNull("Expected non-null block reason for $tier", reason)
            assertTrue(reason!!.contains("paused", ignoreCase = true))
        }
    }

    @Test
    fun idleUnloadWindowScaleIsMonotonicallyNonIncreasing() {
        val scales = ThermalTier.entries.map { ThermalPolicy.forTier(it).idleUnloadWindowScale }
        for (i in 1 until scales.size) {
            assertTrue(
                "Expected scale at ${ThermalTier.entries[i]} (${scales[i]}) <= ${scales[i - 1]}",
                scales[i] <= scales[i - 1],
            )
        }
    }
}
