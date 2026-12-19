package dev.lattice.edge.screen

import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenContextTest {
    private fun snap(n: Int, width: Int = 40, label: String? = "Chrome") = ScreenSnapshot(
        ScreenSource.ACCESSIBILITY, "com.android.chrome", label, null,
        (0 until n).map { ScreenNode("line $it " + "x".repeat(width)) },
    )

    @Test fun empty_snapshot_gives_no_block() {
        val b = ScreenContext.blocks(snap(0))
        assertTrue(b.nano.isEmpty); assertTrue(b.local.isEmpty)
    }

    @Test fun caps_per_engine() {
        val b = ScreenContext.blocks(snap(200))
        assertEquals(ScreenContext.NANO_MAX_CHARS, b.nano.text.length)
        assertEquals(ScreenContext.LOCAL_MAX_CHARS, b.local.text.length)
        assertEquals(600, ScreenContext.NANO_MAX_CHARS); assertEquals(8000, ScreenContext.LOCAL_MAX_CHARS)
        assertTrue(b.nano.text.contains("[middle cut]"))
        assertTrue(b.nano.nodes < b.local.nodes)
    }

    @Test fun a_short_screen_is_not_cut() {
        val b = ScreenContext.blocks(snap(2))
        assertFalse(b.local.text.endsWith("…"))
        assertEquals(2, b.local.nodes)
        assertTrue(b.local.text.startsWith("On screen now (Chrome), visible text, may be partial."))
    }

    @Test fun header_without_a_label_has_no_parentheses() {
        assertFalse(ScreenContext.blocks(snap(1, label = null)).local.text.contains("()"))
    }

    @Test fun cut_never_splits_a_surrogate_pair() {
        // Both paddings, so each edge of the cut lands inside an emoji at least once.
        for (pad in 0..1) for (end in 0..1) {
            val s = snap(0).copy(nodes = listOf(ScreenNode("a".repeat(pad) + "😀".repeat(600) + "b".repeat(end))))
            val text = ScreenContext.blocks(s).nano.text
            assertTrue(text.length <= ScreenContext.NANO_MAX_CHARS)
            assertEquals(text, String(text.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
        }
    }

    @Test fun forEngine_picks_the_block_for_each_engine() {
        val b = ScreenContext.blocks(snap(200))
        assertEquals(b.nano, b.forEngine(EngineId.NANO))
        assertEquals(b.local, b.forEngine(EngineId.GEMMA))
        assertEquals(b.local, b.forEngine(EngineId.GGUF))
    }

    @Test fun log_words_hold_no_text_or_app_name() {
        val w = ScreenContext.blocks(snap(3)).logWords()
        assertEquals("screen source=a11y nodes=3 chars=${ScreenContext.blocks(snap(3)).local.text.length}", w)
        assertFalse(w.contains("Chrome")); assertFalse(w.contains("line"))
    }
}
