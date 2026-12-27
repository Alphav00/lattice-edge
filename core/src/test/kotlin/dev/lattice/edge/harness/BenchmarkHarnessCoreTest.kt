package dev.lattice.edge.harness

import dev.lattice.edge.gate.ZeroPlaceholderGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkHarnessCoreTest {

    @Test
    fun thermalTracker_recordsAllTransitionsAndPeak() {
        val tracker = ThermalTransitionTracker(initialLevel = ThermalLevel.NONE)

        // Duplicate status produces no transition event.
        assertNull(tracker.record(ThermalLevel.NONE, 1_000L))

        val t1 = tracker.recordAndroidStatus(1, 2_000L) // LIGHT
        val t2 = tracker.recordAndroidStatus(2, 5_000L) // MODERATE
        val t3 = tracker.recordAndroidStatus(3, 8_000L) // SEVERE
        val t4 = tracker.recordAndroidStatus(4, 12_000L) // CRITICAL
        val t5 = tracker.recordAndroidStatus(2, 20_000L) // cool down to MODERATE

        assertNotNull(t1)
        assertNotNull(t2)
        assertNotNull(t3)
        assertNotNull(t4)
        assertNotNull(t5)

        val summary = tracker.summary(initial = ThermalLevel.NONE)
        assertEquals(ThermalLevel.NONE, summary.initial)
        assertEquals(ThermalLevel.MODERATE, summary.current)
        assertEquals(ThermalLevel.CRITICAL, summary.peak)
        assertEquals(5, summary.transitionCount)
        assertEquals(ThermalLevel.CRITICAL, summary.transitions[3].to)
        assertEquals(12_000L, summary.transitions[3].timestampMs)
    }

    @Test
    fun thermalLevel_clampsOutOfRangeStatuses() {
        assertEquals(ThermalLevel.NONE, ThermalLevel.fromAndroidStatus(-5))
        assertEquals(ThermalLevel.SHUTDOWN, ThermalLevel.fromAndroidStatus(99))
    }

    @Test
    fun thermalTracker_resetUpdatesStoredInitialLevel() {
        val tracker = ThermalTransitionTracker(initialLevel = ThermalLevel.NONE)
        tracker.record(ThermalLevel.SEVERE, 1_000L)
        tracker.reset(initialLevel = ThermalLevel.MODERATE)

        val summary = tracker.summary()
        assertEquals(ThermalLevel.MODERATE, summary.initial)
        assertEquals(ThermalLevel.MODERATE, summary.current)
        assertEquals(ThermalLevel.MODERATE, summary.peak)
        assertEquals(0, summary.transitionCount)
    }

    @Test
    fun frameMetricsAggregator_computesMicrosecondsJitterAndDroppedFrames() {
        val agg = FrameMetricsAggregator(capacity = 16, budgetUs = 16_667L)

        // 8 smooth frames under 16.667 ms and 2 frames above VSync edge (one > 33.334 ms true drop).
        listOf(
            8_000_000L,
            9_000_000L,
            10_000_000L,
            11_000_000L,
            12_000_000L,
            13_000_000L,
            14_000_000L,
            15_000_000L,
            20_000_000L,
            35_000_000L,
        ).forEach { agg.recordDurationNs(it) }

        val snap = agg.snapshot()
        assertEquals(10, snap.sampleCount)
        assertEquals(10L, snap.totalFramesObserved)
        assertEquals(2, snap.droppedFrames)
        assertEquals(2, snap.vsyncOverrunFrames)
        assertEquals(1, snap.trueDroppedFrames)
        assertEquals(12_000L, snap.p50Us)
        assertEquals(35_000L, snap.p99Us)
        assertEquals(35_000L, snap.maxUs)
        assertTrue(snap.vsyncJitterUs > 0.0)
        assertFalse(snap.within60FpsBudget)
    }

    @Test
    fun frameMetricsAggregator_wrapsRingBufferWithoutGrowing() {
        val agg = FrameMetricsAggregator(capacity = 4, budgetUs = 16_667L)
        repeat(10) { idx ->
            agg.recordDurationUs(10_000L + (idx * 500L))
        }
        val snap = agg.snapshot()
        assertEquals(4, snap.sampleCount)
        assertEquals(10L, snap.totalFramesObserved)
        assertEquals(0, snap.droppedFrames)
        assertEquals(0, snap.vsyncOverrunFrames)
        assertEquals(0, snap.trueDroppedFrames)
        assertTrue(snap.within60FpsBudget)
        assertEquals(14_500L, snap.maxUs)
    }

    @Test
    fun harnessDigest_enforcesStrictHexLengths() {
        val commit = "11eb208a7f39f088dc00bdc4ef3997efa0337e88"
        val trace = HarnessDigest.sha256Hex("lattice-edge-benchmark-v1")
        assertEquals(commit, HarnessDigest.requireCommitSha40(commit))
        assertEquals(64, trace.length)
        assertEquals(trace, HarnessDigest.requireTraceSha64(trace))

        val failedShort = runCatching { HarnessDigest.requireCommitSha40("11eb208a") }.isFailure
        assertTrue(failedShort)
        val failedTrace = runCatching { HarnessDigest.requireTraceSha64("deadbeef") }.isFailure
        assertTrue(failedTrace)
    }

    @Test
    fun zeroPlaceholderGate_acceptsSampleSummary() {
        val sampleSummary = "mode=FALLBACK_SYNTHETIC_LOAD; elapsedMs=900000; iters=48210; gflops=0.056; thermalPeak=MODERATE; transitions=3; p99Us=14820; jitterUs=1420.5; dropped=4"
        assertNull(ZeroPlaceholderGate.scanText(sampleSummary, "benchmark.summary"))
    }
}
