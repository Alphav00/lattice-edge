package dev.lattice.edge.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RoamTest {
    private val density = 3f
    private val bubble = 180
    private val margin = 18

    private fun phone() = Roam.bounds(
        screenW = 1080, screenH = 2400,
        left = 0, top = 72, right = 0, bottom = 132,
        bubble = bubble, margin = margin,
    )

    @Test fun bounds_keep_the_bubble_inside_the_bars_and_cutout() {
        val b = phone()
        assertEquals(margin, b.minX)
        assertEquals(1080 - bubble - margin, b.maxX)
        assertEquals(72 + margin, b.minY)
        assertEquals(2400 - 132 - bubble - margin, b.maxY)
        assertTrue(b.minX >= 0 && b.maxX <= 1080 - bubble)
        assertTrue(b.minY >= 72 && b.maxY <= 2400 - 132 - bubble)
    }

    @Test fun bounds_include_a_side_cutout_in_landscape() {
        val b = Roam.bounds(
            screenW = 2400, screenH = 1080,
            left = 120, top = 0, right = 80, bottom = 48,
            bubble = bubble, margin = margin,
        )
        assertEquals(120 + margin, b.minX)
        assertEquals(2400 - 80 - bubble - margin, b.maxX)
        // A point under either cutout is clamped back into the safe box.
        assertEquals(b.minX, b.clampX(0))
        assertEquals(b.maxX, b.clampX(2400))
    }

    @Test fun bounds_never_go_negative_on_a_tiny_window() {
        val b = Roam.bounds(200, 200, left = 50, top = 50, right = 50, bottom = 50, bubble = 180, margin = 18)
        assertTrue(b.minX >= 0 && b.minY >= 0)
        assertEquals(b.minX, b.clampX(-500))
        assertEquals(b.minX, b.clampX(5_000))
    }

    @Test fun every_target_is_inside_the_safe_box_and_far_enough() {
        val b = phone()
        val random = Random(7)
        var fromX = 900
        var fromY = 900
        repeat(200) {
            val (x, y) = Roam.nextTarget(b, fromX, fromY, density, random)
            assertTrue("x=$x outside ${b.minX}..${b.maxX}", x in b.minX..b.maxX)
            assertTrue("y=$y outside ${b.minY}..${b.maxY}", y in b.minY..b.maxY)
            val min = maxOf((Roam.MIN_MOVE_FRACTION * (b.maxX - b.minX)).toInt(), (Roam.MIN_MOVE_DP * density).toInt())
            assertTrue("move too short from ($fromX,$fromY) to ($x,$y)", Roam.distancePx(fromX, fromY, x, y) >= min - 1)
            fromX = x
            fromY = y
        }
    }

    @Test fun a_target_from_outside_the_box_is_still_inside_it() {
        val b = phone()
        val (x, y) = Roam.nextTarget(b, fromX = -900, fromY = 50_000, density, Random(11))
        assertTrue(x in b.minX..b.maxX)
        assertTrue(y in b.minY..b.maxY)
    }

    @Test fun a_narrow_box_uses_the_farthest_corner_instead_of_failing() {
        val b = Roam.bounds(200, 300, 0, 0, 0, 0, bubble = 180, margin = 18)
        val (x, y) = Roam.nextTarget(b, fromX = b.minX, fromY = b.minY, density, Random(3))
        assertTrue(x in b.minX..b.maxX)
        assertTrue(y in b.minY..b.maxY)
        assertEquals(b.maxX, x)
        assertEquals(b.maxY, y)
    }

    @Test fun duration_has_a_floor_and_a_ceiling() {
        val random = Random(5)
        assertEquals(Roam.MOVE_MIN_MS, Roam.durationMs(0, density, random))
        assertEquals(Roam.MOVE_MAX_MS, Roam.durationMs(100_000, density, random))
        repeat(50) {
            val d = Roam.durationMs(1_000, density, random)
            assertTrue(d in Roam.MOVE_MIN_MS..Roam.MOVE_MAX_MS)
        }
    }

    @Test fun ease_hits_both_ends_and_the_middle() {
        assertEquals(0f, Roam.ease(0f), 0.0001f)
        assertEquals(1f, Roam.ease(1f), 0.0001f)
        assertEquals(0.5f, Roam.ease(0.5f), 0.0001f)
        assertEquals(0f, Roam.ease(-1f), 0.0001f)
        assertEquals(1f, Roam.ease(2f), 0.0001f)
    }

    @Test fun the_path_starts_and_ends_exactly_on_the_points() {
        val from = 100 to 400
        val to = 800 to 1_500
        assertEquals(from, Roam.point(from.first, from.second, to.first, to.second, 0f))
        assertEquals(to, Roam.point(from.first, from.second, to.first, to.second, 1f))
        var last = from
        for (i in 1..60) {
            val p = Roam.point(from.first, from.second, to.first, to.second, i / 60f)
            val step = Roam.distancePx(last.first, last.second, p.first, p.second)
            assertTrue("step $i jumped $step px", step < 80)
            last = p
        }
        assertEquals(to, last)
    }

    @Test fun rest_stays_between_two_and_six_seconds() {
        val random = Random(9)
        repeat(200) {
            assertTrue(Roam.restMs(random) in Roam.REST_MIN_MS..Roam.REST_MAX_MS)
        }
    }

    @Test fun motion_needs_the_switch_and_a_shown_bubble() {
        val ok = { on: Boolean, showing: Boolean -> Roam.canMove(on, showing, false, false, true, false, false, 1_000, 0) }
        assertTrue(ok(true, true))
        assertFalse(ok(false, true))
        assertFalse(ok(true, false))
    }

    @Test fun every_guard_stops_motion() {
        fun move(
            hidden: Boolean = false,
            panelOpen: Boolean = false,
            screenOn: Boolean = true,
            powerSave: Boolean = false,
            reducedMotion: Boolean = false,
        ) = Roam.canMove(true, true, hidden, panelOpen, screenOn, powerSave, reducedMotion, 1_000, 0)
        assertTrue(move())
        assertFalse("hidden", move(hidden = true))
        assertFalse("panel open", move(panelOpen = true))
        assertFalse("screen off", move(screenOn = false))
        assertFalse("battery saver", move(powerSave = true))
        assertFalse("remove animations", move(reducedMotion = true))
    }

    @Test fun a_touch_holds_roam_until_the_cooldown_ends() {
        val touchedAt = 10_000L
        val until = touchedAt + Roam.TOUCH_HOLD_MS
        assertFalse(Roam.canMove(true, true, false, false, true, false, false, touchedAt, until))
        assertFalse(Roam.canMove(true, true, false, false, true, false, false, until - 1, until))
        assertTrue(Roam.canMove(true, true, false, false, true, false, false, until, until))
    }
}
