package dev.lattice.edge.avatar.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * What [TesseractAttractor] does, asserted here: the bodies start on the static corners,
 * a two-second trace stays bounded and moves, and a zero, negative or broken time step
 * changes nothing.
 *
 * The lab page in docs/lab/hexcore-tesseract-testbed.html is checked separately, by
 * tools/tesseract_lab_check.py, against its own source
 * fixtures/tesseract/TesseractConstants.kt. That page keeps its own constants and its own
 * push term on purpose, so no trace comparison is expected between the two.
 */
class TesseractAttractorTest {
    private fun positionsOf(attractor: TesseractAttractor): DoubleArray {
        val out = DoubleArray(TesseractAttractor.BODY_COUNT * 3)
        attractor.copyPositions(out)
        return out
    }

    @Test
    fun bodiesStartOnTheStaticCorners() {
        val attractor = TesseractAttractor()
        val corners = TesseractAttractor.staticCorners()
        assertEquals(TesseractAttractor.BODY_COUNT * 3, corners.size)
        val positions = positionsOf(attractor)
        for (i in corners.indices) {
            assertEquals(corners[i], positions[i], 1e-12)
        }
    }

    @Test
    fun twoSecondsOfMotionStayBoundedAndFinite() {
        val attractor = TesseractAttractor()
        repeat(120) { attractor.advance(1.0 / 60.0) }
        val positions = positionsOf(attractor)
        var maxRadius = 0.0
        for (i in 0 until TesseractAttractor.BODY_COUNT) {
            val x = positions[i * 3]
            val y = positions[i * 3 + 1]
            val z = positions[i * 3 + 2]
            assertTrue("body " + i + " is not finite", x.isFinite() && y.isFinite() && z.isFinite())
            maxRadius = maxOf(maxRadius, sqrt(x * x + y * y + z * z))
        }
        assertTrue("a body escaped the wall: r=" + maxRadius, maxRadius < 3.0)
    }

    @Test
    fun theDriveMovesTheBodiesOffTheStaticCorners() {
        val attractor = TesseractAttractor()
        repeat(120) { attractor.advance(1.0 / 60.0) }
        val corners = TesseractAttractor.staticCorners()
        val positions = positionsOf(attractor)
        var moved = 0.0
        for (i in corners.indices) moved = maxOf(moved, abs(positions[i] - corners[i]))
        assertTrue("the bodies did not move", moved > 1e-3)
    }

    @Test
    fun aZeroNegativeOrBrokenTimeStepChangesNothing() {
        val attractor = TesseractAttractor()
        repeat(10) { attractor.advance(1.0 / 60.0) }
        val before = positionsOf(attractor)
        attractor.advance(0.0)
        attractor.advance(-1.0)
        attractor.advance(Double.NaN)
        attractor.advance(Double.POSITIVE_INFINITY)
        val after = positionsOf(attractor)
        for (i in before.indices) {
            assertEquals("value " + i + " moved on a bad time step", before[i], after[i], 0.0)
        }
    }

    @Test
    fun theEdgeListHoldsOneEdgePerSingleBitDifference() {
        val edges = TesseractAttractor.EDGES
        assertEquals(TesseractAttractor.EDGE_COUNT * 2, edges.size)
        for (e in 0 until TesseractAttractor.EDGE_COUNT) {
            val a = edges[e * 2]
            val b = edges[e * 2 + 1]
            assertTrue("edge " + e + " joins a vertex with itself", a != b)
            val difference = a xor b
            assertTrue(
                "edge " + e + " joins vertices differing in more than one bit",
                difference != 0 && (difference and (difference - 1)) == 0,
            )
        }
    }

    @Test
    fun framePacerGates120HzTicksDownToIdle24HzWithoutDroppingTime() {
        val pacer = FramePacer()
        val tickDt = 1.0 / 120.0
        var steps = 0
        var totalDt = 0.0
        repeat(120) {
            val dt = pacer.shouldStep(tickDt, TesseractAttractor.IDLE_TARGET_HZ)
            if (dt > 0.0) {
                steps++
                totalDt += dt
            }
        }
        assertEquals(24, steps)
        assertEquals(1.0, totalDt, 1e-6)
    }

    @Test
    fun framePacerGates120HzTicksDownToModerate20Hz() {
        val pacer = FramePacer()
        val tickDt = 1.0 / 120.0
        var steps = 0
        repeat(120) {
            if (pacer.shouldStep(tickDt, 20) > 0.0) steps++
        }
        assertEquals(20, steps)
    }

    @Test
    fun framePacerPassesActive120HzBurstThroughEveryFrame() {
        val pacer = FramePacer()
        val tickDt = 1.0 / 120.0
        var steps = 0
        repeat(60) {
            if (pacer.shouldStep(tickDt, 120) > 0.0) steps++
        }
        assertEquals(60, steps)
    }

    @Test
    fun framePacerSkipsPausedInvalidAndResetAccumulation() {
        val pacer = FramePacer()
        assertEquals(0.0, pacer.shouldStep(0.016, 0), 0.0)
        assertEquals(0.0, pacer.shouldStep(0.016, -30), 0.0)
        assertEquals(0.0, pacer.shouldStep(0.0, 24), 0.0)
        assertEquals(0.0, pacer.shouldStep(-0.01, 24), 0.0)
        assertEquals(0.0, pacer.shouldStep(Double.NaN, 24), 0.0)
        assertEquals(0.0, pacer.shouldStep(0.02, 24), 0.0)
        pacer.reset()
        assertEquals(0.0, pacer.shouldStep(0.025, 24), 0.0)
    }

    @Test
    fun targetHzForRespectsActiveBurstAndThermalCaps() {
        assertEquals(24, TesseractAttractor.targetHzFor(isActiveBurst = false, ambientThermalHz = 24, activeThermalHz = 120))
        assertEquals(20, TesseractAttractor.targetHzFor(isActiveBurst = false, ambientThermalHz = 20, activeThermalHz = 30))
        assertEquals(0, TesseractAttractor.targetHzFor(isActiveBurst = false, ambientThermalHz = 0, activeThermalHz = 20))
        assertEquals(120, TesseractAttractor.targetHzFor(isActiveBurst = true, ambientThermalHz = 24, activeThermalHz = 120))
        assertEquals(30, TesseractAttractor.targetHzFor(isActiveBurst = true, ambientThermalHz = 20, activeThermalHz = 30))
        assertEquals(0, TesseractAttractor.targetHzFor(isActiveBurst = true, ambientThermalHz = 0, activeThermalHz = 0))
    }
}
