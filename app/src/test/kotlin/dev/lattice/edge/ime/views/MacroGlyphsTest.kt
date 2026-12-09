package dev.lattice.edge.ime.views

import dev.lattice.edge.ime.Macro
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every built-in macro has its own non-empty 24x24 glyph. */
class MacroGlyphsTest {
    @Test fun every_macro_has_a_distinct_glyph() {
        val glyphs = Macro.entries.map { it.glyph }
        assertEquals(Macro.entries.size, glyphs.map { it.name }.toSet().size)
        glyphs.forEach {
            assertEquals(24f, it.viewportWidth)
            assertEquals(24f, it.viewportHeight)
            assertTrue(it.name, it.root.size > 0)
        }
    }

    @Test fun glyph_is_cached() {
        Macro.entries.forEach { assertTrue(it.glyph === it.glyph) }
    }
}
