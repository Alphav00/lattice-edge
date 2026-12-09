package dev.lattice.edge.avatar

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AtlasLayoutTest {
    /** Gradle runs :core tests from the module folder, so the docs are one level up. */
    private fun doc(name: String) = File("../docs/atlas/$name").readText()

    private fun ok(text: String) = (AtlasLayout.parse(text) as? AtlasLayout.Parsed.Ok)?.layout
        ?: error("expected a valid layout, got ${AtlasLayout.parse(text)}")

    private fun reason(text: String) = (AtlasLayout.parse(text) as AtlasLayout.Parsed.Invalid).reason

    private val strip = """
        {"schema":"lattice-edge/avatar-atlas@1","name":"Strip","image":{"width":4096,"height":1024},
         "cell":{"width":676,"height":1024},"origin":{"x":2},"gutter":{"x":7},
         "portrait":{"x":106,"y":150,"size":460},
         "poses":{"idle":{"frames":[[0,0],[3,0],[5,0]],"fps":2},"error":{"frames":[[4,0]]}}}
    """.trimIndent()

    private fun withField(json: String) =
        """{"schema":"lattice-edge/avatar-atlas@1","name":"T","image":{"width":100,"height":100},
            "cell":{"width":50,"height":50},"portrait":{"x":0,"y":0,"size":50},$json}"""

    @Test fun candy_matches_the_fixed_grid_for_every_pose_and_frame() {
        val c = AtlasLayout.CANDY
        assertTrue(c.accepts(AtlasGrid.WIDTH, AtlasGrid.HEIGHT))
        for (pose in AvatarPose.entries) {
            assertEquals(pose.name, pose.frames, c.frameCount(pose))
            assertEquals(pose.fps, c.fps(pose))
            for (f in 0 until pose.frames) assertArrayEquals("$pose $f", AtlasGrid.portrait(pose, f), c.portrait(pose, f))
            for (t in listOf(0L, 130L, 999L, 4_321L)) assertEquals(pose.frameAt(t), c.frameAt(pose, t))
        }
    }

    @Test fun the_candy_layout_file_in_docs_is_the_built_in_layout() {
        assertEquals(AtlasLayout.CANDY, ok(doc("candy-cockpit.layout.json")))
    }

    @Test fun the_strip_example_in_docs_is_valid_and_stays_inside_the_sheet() {
        val s = ok(doc("strip-6.layout.json"))
        assertTrue(s.accepts(4096, 1024))
        assertEquals(4093, s.cellLeft(5) + s.cellW) // the last cell ends before the right edge
        assertEquals(s.frameCount(AvatarPose.IDLE), s.frameCount(AvatarPose.TUNING)) // tuning is left out: idle frames
    }

    @Test fun a_strip_maps_cells_with_origin_and_gutter() {
        val s = ok(strip)
        assertArrayEquals(intArrayOf(2 + 106, 150, 460), s.portrait(AvatarPose.IDLE, 0))
        assertArrayEquals(intArrayOf(2 + 3 * 683 + 106, 150, 460), s.portrait(AvatarPose.IDLE, 1))
        assertArrayEquals(intArrayOf(2 + 4 * 683 + 106, 150, 460), s.portrait(AvatarPose.ERROR, 0))
        assertEquals(2, s.fps(AvatarPose.IDLE))
        assertEquals(AvatarPose.ERROR.fps, s.fps(AvatarPose.ERROR))
    }

    @Test fun a_pose_left_out_plays_the_idle_frames() {
        val s = ok(strip)
        assertEquals(3, s.frameCount(AvatarPose.GENERATING))
        assertArrayEquals(s.portrait(AvatarPose.IDLE, 2), s.portrait(AvatarPose.GENERATING, 2))
        // The idle fps applies too, since it comes with the idle frames.
        assertEquals(2, s.fps(AvatarPose.GENERATING))
    }

    @Test fun frames_wrap_and_reduced_motion_pins_the_first() {
        val s = ok(strip)
        assertEquals(0, s.frameAt(AvatarPose.IDLE, 0))
        assertEquals(1, s.frameAt(AvatarPose.IDLE, 500))
        assertEquals(0, s.frameAt(AvatarPose.IDLE, 1_500))
        assertEquals(0, s.frameAt(AvatarPose.IDLE, 500, reducedMotion = true))
        // An out-of-range frame index is clamped, never thrown.
        assertArrayEquals(s.portrait(AvatarPose.IDLE, 2), s.portrait(AvatarPose.IDLE, 99))
    }

    @Test fun bad_layouts_are_refused_with_the_field_named() {
        assertTrue(reason("[]").contains("JSON object"))
        assertTrue(reason("not json").contains("JSON object"))
        assertTrue(reason(strip.replace("avatar-atlas@1", "avatar-atlas@3")).contains("\"schema\""))
        assertTrue(reason(withField(""""poses":{"talk":{"frames":[[0,0]]}}""")).contains("poses.idle"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[[0,0]]},"dance":{"frames":[[0,0]]}}""")).contains("dance"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[[2,0]]}}""")).contains("outside"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[]}}""")).contains("1 to 32"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[[0]]}}""")).contains("[column, row]"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[[0.5,0]]}}""")).contains("whole number"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[["0",0]]}}""")).contains("whole number"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[[0,0]],"loop":true}}""")).contains("poses.idle.loop"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[[0,0]]}},"extra":1""")).contains("\"extra\""))
        assertTrue(reason(strip.replace("\"size\":460", "\"size\":700")).contains("portrait.size"))
        assertTrue(reason(strip.replace("\"x\":106", "\"x\":300")).contains("fit inside one cell"))
        assertTrue(reason(strip.replace("\"width\":4096,\"height\":1024", "\"width\":4096,\"height\":4096")).contains("too large"))
        assertTrue(reason(" ".repeat(AtlasLayout.MAX_LAYOUT_BYTES + 1)).contains("64 KB"))
    }

    @Test fun the_size_check_is_exact() {
        val s = ok(strip)
        assertTrue(s.accepts(4096, 1024))
        assertFalse(s.accepts(4095, 1024))
        assertFalse(s.accepts(1024, 4096))
    }

    private fun v2(poseJson: String, top: String = "") =
        """{"schema":"lattice-edge/avatar-atlas@2","name":"T","image":{"width":100,"height":100},
            "cell":{"width":50,"height":50},"portrait":{"x":0,"y":0,"size":50}$top,"poses":{"idle":{"frames":[[0,0],[1,0]]$poseJson}}}"""

    @Test fun version_1_files_still_parse_as_before() {
        val l = ok(doc("strip-6.layout.json"))
        assertEquals(1, l.version)
        assertEquals(0, l.crossfadeMs)
        assertEquals(null, l.source)
        assertEquals(AvatarMotion.legacy(3, 2), l.motion(AvatarPose.IDLE))
        assertEquals(1, AtlasLayout.CANDY.version)
    }

    @Test fun the_version_2_example_in_docs_is_valid_and_stays_inside_the_sheet() {
        val l = ok(doc("strip-6.v2.layout.json"))
        assertEquals(2, l.version)
        assertEquals(120, l.crossfadeMs)
        assertEquals("hand-drawn strip", l.source?.generator)
        assertNull(l.source?.sha256)
        val idle = l.motion(AvatarPose.IDLE)
        assertEquals(listOf(900, 160, 160), idle.durationsMs)
        assertEquals(Easing.STANDARD, idle.easing)
        assertEquals(120, idle.crossfadeMs)
        assertEquals(1, l.frameAt(AvatarPose.IDLE, 900))
        assertEquals(LoopMode.ONCE, l.motion(AvatarPose.APPROVED).loop)
        assertEquals(0, l.motion(AvatarPose.APPROVED).crossfadeMs)
        assertEquals(LoopMode.PING_PONG, l.motion(AvatarPose.WAVE).loop)
        assertEquals(3, l.motion(AvatarPose.WAVE).fps)
        assertEquals(l.motion(AvatarPose.IDLE), l.motion(AvatarPose.STANDBY).copy(frames = 3, fps = null, durationsMs = listOf(900, 160, 160), easing = Easing.STANDARD))
    }

    @Test fun a_version_1_layout_becomes_version_2_by_changing_only_the_schema_value() {
        val a = ok(doc("strip-6.layout.json"))
        val b = ok(doc("strip-6.layout.json").replace("avatar-atlas@1", "avatar-atlas@2"))
        for (p in AvatarPose.entries) for (t in 0L..3_000L step 13) assertEquals(a.frameAt(p, t), b.frameAt(p, t))
    }

    @Test fun version_2_fields_are_refused_in_a_version_1_file() {
        for (f in listOf(""""crossfadeMs":10""", """"source":{}""")) {
            val r = reason(withField(""""poses":{"idle":{"frames":[[0,0]]}},$f"""))
            assertTrue(r, r.contains(f.substringBefore(':').trim('"')) && r.contains("@2"))
        }
        for (f in listOf(""""durationsMs":[100]""", """"loopMode":"loop"""", """"easing":"linear"""", """"substeps":0""", """"crossfadeMs":0""")) {
            val r = reason(withField(""""poses":{"idle":{"frames":[[0,0]],$f}}"""))
            assertTrue(r, r.contains(f.substringBefore(':').trim('"')))
        }
    }

    @Test fun version_2_fields_are_checked_with_the_field_named() {
        assertTrue(reason(v2(""","durationsMs":[100]""")).contains("durationsMs"))
        assertTrue(reason(v2(""","durationsMs":[100,15]""")).contains("durationsMs[1]"))
        assertTrue(reason(v2(""","durationsMs":[100,2001]""")).contains("durationsMs[1]"))
        assertTrue(reason(v2(""","loopMode":"bounce"""")).contains("loopMode"))
        assertTrue(reason(v2(""","easing":"cubic"""")).contains("easing"))
        assertTrue(reason(v2(""","substeps":5""")).contains("substeps"))
        assertTrue(reason(v2(""","crossfadeMs":401""")).contains("crossfadeMs"))
        assertTrue(reason(v2("", top = ""","crossfadeMs":401""")).contains("crossfadeMs"))
        ok(v2(""","durationsMs":[16,2000],"substeps":4,"crossfadeMs":400,"loopMode":"pingPong","easing":"decelerate"""", top = ""","crossfadeMs":400"""))
    }

    @Test fun version_2_allows_64_frames_and_version_1_stays_at_32() {
        fun cells(n: Int) = (0 until n).joinToString(",") { "[${it % 2},0]" }
        ok(v2("").replace("""[[0,0],[1,0]]""", "[${cells(64)}]"))
        assertTrue(reason(v2("").replace("""[[0,0],[1,0]]""", "[${cells(65)}]")).contains("1 to 64"))
        assertTrue(reason(withField(""""poses":{"idle":{"frames":[${cells(33)}]}}""")).contains("1 to 32"))
    }

    @Test fun source_is_checked() {
        val hash = "a".repeat(64)
        assertEquals(hash, ok(v2("", top = ""","source":{"sha256":"$hash"}""")).source?.sha256)
        assertTrue(reason(v2("", top = ""","source":{"sha256":"abc"}""")).contains("source.sha256"))
        assertTrue(reason(v2("", top = ""","source":{"sha256":"${"g".repeat(64)}"}""")).contains("source.sha256"))
        assertTrue(reason(v2("", top = ""","source":{"generator":"https://x.example/?token=1"}""")).contains("source.generator"))
        assertTrue(reason(v2("", top = ""","source":{"prompt":"a cat"}""")).contains("source.prompt"))
    }

    @Test fun motion_is_built_once_per_pose_and_equality_ignores_the_cache() {
        val l = ok(doc("strip-6.v2.layout.json"))
        assertTrue(l.motion(AvatarPose.IDLE) === l.motion(AvatarPose.IDLE))
        val copy = l.copy()
        assertEquals(l, copy)
        assertEquals(l.motion(AvatarPose.TALK), copy.motion(AvatarPose.TALK))
    }

    @Test fun an_unknown_schema_is_refused() {
        assertTrue(reason(v2("").replace("@2", "@3")).contains("schema"))
    }
}
