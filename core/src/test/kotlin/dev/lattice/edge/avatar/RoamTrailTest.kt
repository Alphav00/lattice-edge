package dev.lattice.edge.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class RoamTrailTest {
    private val density = 3f
    private val bubble = 180
    private val margin = 18

    private fun phone() = Roam.bounds(
        screenW = 1080, screenH = 2400,
        left = 0, top = 72, right = 0, bottom = 132,
        bubble = bubble, margin = margin,
    )

    @Test fun trail_keeps_only_the_newest_eight_points() {
        var trail = RoamTrail.EMPTY
        repeat(10) { i -> trail = trail.plus(RoamPoint(i / 10f, i / 10f)) }
        assertEquals(8, trail.points.size)
        assertEquals(0.2f, trail.points.first().x, 0.0001f)
        assertEquals(0.9f, trail.points.last().x, 0.0001f)
    }

    @Test fun a_stored_trail_round_trips_and_clamps_to_a_new_safe_box() {
        val decoded = RoamTrail.decode("2,-1;0.25,0.5;1,1;bad;0.75,0.75")
        assertEquals(4, decoded.points.size)
        assertEquals(1f, decoded.points.first().x, 0.0001f)
        assertEquals(0.75f, decoded.points.last().x, 0.0001f)
        assertEquals("1.0,0.0;0.25,0.5;1.0,1.0;0.75,0.75", decoded.encode())
        val rotated = Roam.bounds(
            screenW = 2400, screenH = 1080,
            left = 120, top = 0, right = 80, bottom = 48,
            bubble = bubble, margin = margin,
        )
        decoded.toPixels(rotated).forEach { (x, y) ->
            assertTrue("x=$x", x in rotated.minX..rotated.maxX)
            assertTrue("y=$y", y in rotated.minY..rotated.maxY)
        }
    }

    @Test fun the_next_target_avoids_both_recent_points_within_96_dp() {
        val b = phone()
        val trail = RoamTrail(listOf(RoamPoint(0.25f, 0.55f), RoamPoint(0.65f, 0.45f)))
        val avoid = trail.toPixels(b).takeLast(2)
        repeat(50) { seed ->
            val (x, y) = Roam.nextTarget(b, fromX = 850, fromY = 2000, density = density, random = Random(seed), avoid = avoid)
            avoid.forEach { (ax, ay) ->
                assertTrue("seed=$seed target=($x,$y) near ($ax,$ay)", Roam.distancePx(x, y, ax, ay) >= (Roam.AVOID_LAST_DP * density).toInt())
            }
        }
    }

    @Test fun return_home_uses_the_saved_edge_and_avatar_y() {
        val b = phone()
        val left = Roam.home(b, DockEdge.LEFT, 0.25f)
        val right = Roam.home(b, DockEdge.RIGHT, 1f)
        assertEquals(b.minX, left.first)
        assertTrue(abs((b.minY + 0.25f * (b.maxY - b.minY)).toInt() - left.second) <= 1)
        assertEquals(b.maxX, right.first)
        assertEquals(b.maxY, right.second)
    }

    @Test fun return_has_the_same_pause_guards_without_the_switch() {
        fun ok(
            showing: Boolean = true,
            hidden: Boolean = false,
            panelOpen: Boolean = false,
            screenOn: Boolean = true,
            powerSave: Boolean = false,
            reducedMotion: Boolean = false,
            now: Long = 1_000,
            holdUntil: Long = 0,
        ) = Roam.canReturn(showing, hidden, panelOpen, screenOn, powerSave, reducedMotion, now, holdUntil)
        assertTrue(ok())
        assertFalse(ok(showing = false))
        assertFalse(ok(hidden = true))
        assertFalse(ok(panelOpen = true))
        assertFalse(ok(screenOn = false))
        assertFalse(ok(powerSave = true))
        assertFalse(ok(reducedMotion = true))
        assertFalse(ok(now = 999, holdUntil = 1_000))
    }
}
