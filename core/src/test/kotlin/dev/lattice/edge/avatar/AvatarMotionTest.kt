package dev.lattice.edge.avatar

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AvatarMotionTest {
    private fun frames(m: PoseMotion, stepMs: Long, count: Int) = (0 until count).map { m.sample(it * stepMs).frame }

    @Test fun a_version_1_motion_matches_the_old_frame_formula_for_every_pose() {
        for (pose in AvatarPose.entries) {
            val m = AvatarMotion.legacy(pose.frames, pose.fps)
            for (t in 0L..5_000L) assertEquals("${pose.name} $t", pose.frameAt(t), m.sample(t).frame)
            assertEquals(MotionSample.STILL, m.sample(1_234, reduced = true))
            assertEquals(0, m.crossfadeMs)
            assertEquals(0, m.substeps)
        }
    }

    @Test fun the_candy_layout_motion_equals_its_old_frame_clock() {
        for (pose in AvatarPose.entries) for (t in 0L..5_000L step 7) {
            assertEquals(pose.frameAt(t), AtlasLayout.CANDY.motion(pose).sample(t).frame)
            assertEquals(pose.frameAt(t), AtlasLayout.CANDY.frameAt(pose, t))
        }
    }

    @Test fun loop_ping_pong_and_once_sequences() {
        fun m(loop: LoopMode) = PoseMotion(3, durationsMs = listOf(100, 100, 100), loop = loop)
        assertEquals(listOf(0, 1, 2, 0, 1, 2), frames(m(LoopMode.LOOP), 100, 6))
        assertEquals(listOf(0, 1, 2, 1, 0, 1, 2), frames(m(LoopMode.PING_PONG), 100, 7))
        assertEquals(listOf(0, 1, 2, 2, 2), frames(m(LoopMode.ONCE), 100, 5))
        assertEquals(listOf(0, 1, 2, 1, 0, 1), frames(PoseMotion(3, fps = 10, loop = LoopMode.PING_PONG), 100, 6))
        assertEquals(listOf(0, 1, 1), frames(PoseMotion(2, fps = 10, loop = LoopMode.ONCE), 100, 3))
        assertEquals(listOf(0, 0, 0), frames(PoseMotion(1, fps = 10, loop = LoopMode.PING_PONG), 100, 3))
    }

    @Test fun uneven_durations_change_frames_at_their_boundaries() {
        val m = PoseMotion(3, durationsMs = listOf(50, 200, 100))
        assertEquals(0, m.sample(49).frame)
        assertEquals(1, m.sample(50).frame)
        assertEquals(1, m.sample(249).frame)
        assertEquals(2, m.sample(250).frame)
        assertEquals(0, m.sample(350).frame)
        assertEquals(150L, m.msToNextFrame(100))
        assertEquals(1L, m.msToNextFrame(349))
    }

    @Test fun uniform_frame_boundaries_are_exact() {
        val m = PoseMotion(3, fps = 7)
        assertEquals(143L, m.msToNextFrame(0))
        assertEquals(1L, m.msToNextFrame(142))
        assertEquals(m.sample(143).frame, 1)
    }

    @Test fun easing_of_nan_is_zero() {
        for (easing in Easing.entries) assertEquals(0f, easing.apply(Float.NaN), 0f)
    }

    @Test fun u_stays_below_one_and_rises_within_a_cycle() {
        for (easing in Easing.entries) {
            val m = PoseMotion(4, durationsMs = listOf(100, 100, 100, 100), easing = easing)
            var last = -1f
            for (t in 0L until 400L) {
                val u = m.sample(t).u
                assertTrue("$easing $t $u", u >= 0f && u < 1f)
                assertTrue("$easing $t", u >= last)
                last = u
            }
            assertEquals(m.sample(0).u, m.sample(400).u, 0f)
        }
        val once = PoseMotion(2, fps = 10, loop = LoopMode.ONCE)
        assertTrue(once.sample(10_000).u < 1f)
    }

    @Test fun easing_endpoints_monotonic_and_known_midpoint() {
        for (e in Easing.entries) {
            assertEquals(0f, e.apply(0f), 0f)
            assertEquals(1f, e.apply(1f), 0f)
            var last = 0f
            for (i in 0..200) {
                val v = e.apply(i / 200f)
                assertTrue("$e $i", v >= last - 1e-6f)
                last = v
            }
        }
        assertEquals(0.5f, Easing.LINEAR.apply(0.5f), 0f)
        assertEquals(0.87783f, Easing.STANDARD.apply(0.5f), 1e-3f)
        assertEquals(0.88988f, Easing.DECELERATE.apply(0.5f), 1e-3f)
        assertTrue(Easing.DECELERATE.apply(0.25f) > 0.25f)
    }

    @Test fun bezier_control_points_equal_the_design_tokens() {
        val root = Json.parseToJsonElement(File("../docs/design-tokens.json").readText()).jsonObject
        val beziers = root.getValue("primitives").jsonObject.getValue("cubicBezier").jsonObject
        fun points(name: String) = ((beziers.getValue(name) as JsonObject).getValue("\$value") as JsonArray).map { (it as JsonPrimitive).float }
        assertEquals(points("standard"), Easing.STANDARD.let { listOf(it.x1, it.y1, it.x2, it.y2) })
        assertEquals(points("decelerate"), Easing.DECELERATE.let { listOf(it.x1, it.y1, it.x2, it.y2) })
    }

    @Test fun substeps_quantise_the_blend() {
        val m = PoseMotion(2, durationsMs = listOf(100, 100), substeps = 3)
        assertEquals(0f, m.sample(0).blend, 0f)
        assertEquals(0.25f, m.sample(25).blend, 0f)
        assertEquals(0.5f, m.sample(50).blend, 0f)
        assertEquals(0.75f, m.sample(99).blend, 0f)
        assertEquals(1, m.sample(0).nextFrame)
        assertEquals(0, m.sample(100).nextFrame)
        assertEquals(0f, PoseMotion(2, durationsMs = listOf(100, 100)).sample(60).blend, 0f)
    }

    @Test fun reduced_motion_is_all_zero_and_has_no_crossfade() {
        val m = PoseMotion(4, fps = 8, substeps = 2)
        assertEquals(MotionSample(0, 0, 0f, 0f), m.sample(900, reduced = true))
        assertEquals(0f, AvatarMotion.crossfade(10, 180, reduced = true), 0f)
    }

    @Test fun crossfade_fades_the_outgoing_pose_out() {
        assertEquals(1f, AvatarMotion.crossfade(0, 180), 0f)
        assertEquals(1f, AvatarMotion.crossfade(-5, 180), 0f)
        assertEquals(0f, AvatarMotion.crossfade(180, 180), 0f)
        assertEquals(0f, AvatarMotion.crossfade(50, 0), 0f)
        var last = 1f
        for (t in 0L..180L) {
            val a = AvatarMotion.crossfade(t, 180)
            assertTrue(a <= last + 1e-6f)
            last = a
        }
    }

    @Test fun orb_defaults_keep_todays_cycles_and_follow_the_brief() {
        for (p in AvatarPose.entries) {
            val m = AvatarMotion.orb(p)
            assertEquals(p.frames, m.frames)
            assertEquals(p.fps, m.fps)
        }
        assertEquals(180, AvatarMotion.orb(AvatarPose.IDLE).crossfadeMs)
        assertEquals(0, AvatarMotion.orb(AvatarPose.ERROR).crossfadeMs)
        assertEquals(250, AvatarMotion.orb(AvatarPose.STANDBY).crossfadeMs)
        assertEquals(LoopMode.ONCE, AvatarMotion.orb(AvatarPose.APPROVED).loop)
        assertEquals(LoopMode.PING_PONG, AvatarMotion.orb(AvatarPose.TALK).loop)
        assertEquals(setOf(AvatarPose.TALK, AvatarPose.WAVE, AvatarPose.GENERATING), AvatarPose.entries.filter { AvatarMotion.orb(it).continuous }.toSet())
        assertTrue(AvatarMotion.orb(AvatarPose.GENERATING).crossfadeMs in 0..400)
    }

    @Test fun the_pose_count_stays_eight_so_candy_sheets_keep_working() {
        assertEquals(8, AvatarPose.entries.size)
        assertEquals(1152, AtlasGrid.WIDTH)
        assertEquals(2304, AtlasGrid.HEIGHT)
    }

    @Test fun frame_clock_caps_continuous_motion_at_thirty_hertz_and_follows_frame_boundaries() {
        val orb = AvatarMotion.orb(AvatarPose.GENERATING)
        assertEquals(null, FrameClock.intervalMs(orb, 0, screenOn = false, powerSave = false, reducedMotion = false))
        assertEquals(FrameClock.SLOW_MS, FrameClock.intervalMs(orb, 0, true, powerSave = true, reducedMotion = false))
        assertEquals(FrameClock.SLOW_MS, FrameClock.intervalMs(orb, 0, true, powerSave = false, reducedMotion = true))
        for (t in listOf(0L, 17L, 99L, 100L, 555L)) {
            val ms = FrameClock.intervalMs(orb, t, true, false, false)!!
            assertTrue("$t $ms", ms >= 33L)
        }
        val sprite = PoseMotion(3, durationsMs = listOf(80, 80, 200))
        assertEquals(80L, FrameClock.intervalMs(sprite, 0, true, false, false))
        assertEquals(30L, FrameClock.intervalMs(sprite, 50, true, false, false))
        // A crossfade ticks at 33 ms, not slower than the frame boundary would allow and never faster.
        assertEquals(33L, FrameClock.intervalMs(sprite, 0, true, false, false, crossfading = true))
        assertEquals(33L, FrameClock.intervalMs(PoseMotion(2, fps = 4, substeps = 2), 0, true, false, false))
        val standby = AvatarMotion.orb(AvatarPose.STANDBY)
        assertEquals(334L, FrameClock.intervalMs(standby, 0, true, false, false))
    }
}
