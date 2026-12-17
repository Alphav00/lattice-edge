package dev.lattice.edge.avatar.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The HellScape foreground flight path: bounded inside the screen, crosses every quadrant,
 * moves smoothly, and ignores bad time steps.
 */
class TesseractFlightTest {
    @Test
    fun pathStaysInsideTheScreenAndCoversEveryQuadrant() {
        val flight = TesseractFlight()
        var minX = 1.0
        var maxX = 0.0
        var minY = 1.0
        var maxY = 0.0
        var q = BooleanArray(4)
        for (i in 0..4000) {
            val t = i * 0.1
            val x = flight.xAt(t)
            val y = flight.yAt(t)
            assertTrue("x is out of range at t=$t", x in 0.0..1.0)
            assertTrue("y is out of range at t=$t", y in 0.0..1.0)
            minX = minOf(minX, x); maxX = maxOf(maxX, x)
            minY = minOf(minY, y); maxY = maxOf(maxY, y)
            if (x < 0.35) q[0] = true
            if (x > 0.65) q[1] = true
            if (y < 0.35) q[2] = true
            if (y > 0.65) q[3] = true
        }
        assertTrue("the path does not cross the full width", minX < 0.2 && maxX > 0.8)
        assertTrue("the path does not cross the full height", minY < 0.2 && maxY > 0.8)
        assertTrue("the path misses a horizontal side", q[0] && q[1])
        assertTrue("the path misses a vertical side", q[2] && q[3])
    }

    @Test
    fun advanceRejectsBadTimeStepsAndMovesTheClock() {
        val flight = TesseractFlight()
        val before = flight.timeSeconds
        flight.advance(0.0)
        flight.advance(-1.0)
        flight.advance(Double.NaN)
        flight.advance(Double.POSITIVE_INFINITY)
        assertEquals(before, flight.timeSeconds, 0.0)
        flight.advance(1.5)
        assertEquals(1.5, flight.timeSeconds, 1e-12)
        flight.restart()
        assertEquals(0.0, flight.timeSeconds, 0.0)
    }

    @Test
    fun nonFiniteQueryTimeFallsBackToTheStart() {
        val flight = TesseractFlight()
        assertEquals(flight.xAt(0.0), flight.xAt(Double.NaN), 0.0)
        assertEquals(flight.yAt(0.0), flight.yAt(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(flight.scaleAt(0.0), flight.scaleAt(Double.NaN), 0f)
    }

    @Test
    fun scaleStaysWithinItsBreathingRange() {
        val flight = TesseractFlight()
        for (i in 0..2000) {
            val s = flight.scaleAt(i * 0.1)
            assertTrue("scale out of range: $s", s in 0.88f..1.12f)
        }
    }

    @Test
    fun movementIsSmoothAtSixtyFramesPerSecond() {
        val flight = TesseractFlight()
        var prevX = flight.xAt(0.0)
        var prevY = flight.yAt(0.0)
        for (i in 1..600) {
            val t = i / 60.0
            val x = flight.xAt(t)
            val y = flight.yAt(t)
            assertTrue("x jumped", abs(x - prevX) < 0.02)
            assertTrue("y jumped", abs(y - prevY) < 0.02)
            prevX = x; prevY = y
        }
    }

    @Test fun hex_rests_in_the_core_then_eases_onto_the_path() {
        assertEquals(0f, HexLaunch.away(0.0))
        assertEquals(0f, HexLaunch.away(HexLaunch.HOLD_SECONDS))
        assertEquals(0f, HexLaunch.away(-3.0))
        assertEquals(0f, HexLaunch.away(Double.NaN))
        val mid = HexLaunch.away(HexLaunch.HOLD_SECONDS + HexLaunch.LEAVE_SECONDS / 2)
        assertEquals(0.5f, mid, 1e-4f)
        assertEquals(1f, HexLaunch.away(HexLaunch.HOLD_SECONDS + HexLaunch.LEAVE_SECONDS))
        assertEquals(1f, HexLaunch.away(60.0))
        var last = 0f
        var t = 0.0
        while (t < 6.0) { val a = HexLaunch.away(t); assertTrue(a >= last); last = a; t += 0.05 }
    }
}
