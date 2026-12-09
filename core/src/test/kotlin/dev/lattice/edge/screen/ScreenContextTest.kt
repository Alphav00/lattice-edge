package dev.lattice.edge.screen

import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenContextTest {
    private fun snap(n: Int, width: Int = 40, label: String? = "Chrome") = ScreenSnapshot(
        ScreenSource.ACCESSIBILITY, "com.android.chrome", label, null,
        (0 until n).map { ScreenNode("line $it " + "x".repeat(width)) },
    )

    @Test fun empty_snapshot_gives_no_block() {
        val b = ScreenContext.blocks(snap(0), cloudAllowed = true)
        assertTrue(b.nano.isEmpty); assertTrue(b.local.isEmpty); assertTrue(b.cloud.isEmpty)
    }

    @Test fun caps_per_engine() {
        val b = ScreenContext.blocks(snap(200), cloudAllowed = true)
        assertEquals(ScreenContext.NANO_MAX_CHARS, b.nano.text.length)
        assertEquals(ScreenContext.LOCAL_MAX_CHARS, b.local.text.length)
        assertEquals(ScreenContext.CLOUD_MAX_CHARS, b.cloud.text.length)
        assertEquals(600, ScreenContext.NANO_MAX_CHARS); assertEquals(1600, ScreenContext.LOCAL_MAX_CHARS); assertEquals(4000, ScreenContext.CLOUD_MAX_CHARS)
        assertTrue(b.nano.text.endsWith("…"))
        assertTrue(b.nano.nodes < b.local.nodes && b.local.nodes < b.cloud.nodes)
    }

    @Test fun a_short_screen_is_not_cut() {
        val b = ScreenContext.blocks(snap(2), cloudAllowed = true)
        assertFalse(b.local.text.endsWith("…"))
        assertEquals(2, b.local.nodes)
        assertTrue(b.local.text.startsWith("On screen now (Chrome), visible text, may be partial."))
    }

    @Test fun header_without_a_label_has_no_parentheses() {
        assertFalse(ScreenContext.blocks(snap(1, label = null), true).local.text.contains("()"))
    }

    @Test fun cut_never_splits_a_surrogate_pair() {
        val head = ScreenContext.header("Chrome").length
        // Put an emoji so its high surrogate lands on the last kept character.
        val pad = ScreenContext.NANO_MAX_CHARS - head - 2 - 3
        val s = snap(0).copy(nodes = listOf(ScreenNode("a".repeat(pad) + "😀😀 tail")))
        val text = ScreenContext.blocks(s, true).nano.text
        assertEquals("…", text.takeLast(1))
        assertFalse(text.dropLast(1).last().isHighSurrogate())
    }

    @Test fun cloud_block_is_empty_when_not_allowed() {
        val b = ScreenContext.blocks(snap(5), cloudAllowed = false)
        assertTrue(b.cloud.isEmpty)
        assertFalse(b.local.isEmpty)
        assertTrue(b.forEngine(EngineId.OWUI).isEmpty)
        assertTrue(b.logWords().endsWith("cloud=denied"))
    }

    @Test fun a_denied_set_cannot_hold_a_cloud_block() {
        val full = ScreenContext.blocks(snap(5), cloudAllowed = true)
        assertThrows(IllegalArgumentException::class.java) { full.copy(cloudAllowed = false) }
    }

    @Test fun forEngine_picks_the_block_for_each_engine() {
        val b = ScreenContext.blocks(snap(200), true)
        assertEquals(b.nano, b.forEngine(EngineId.NANO))
        assertEquals(b.local, b.forEngine(EngineId.GEMMA))
        assertEquals(b.local, b.forEngine(EngineId.GGUF))
        assertEquals(b.cloud, b.forEngine(EngineId.OWUI))
    }

    @Test fun log_words_hold_no_text_or_app_name() {
        val w = ScreenContext.blocks(snap(3), true).logWords()
        assertEquals("screen source=a11y nodes=3 chars=${ScreenContext.blocks(snap(3), true).local.text.length} cloud=allowed", w)
        assertFalse(w.contains("Chrome")); assertFalse(w.contains("line"))
    }
}
