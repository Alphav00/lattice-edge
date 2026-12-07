package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnMarkerFilterTest {
    private fun run(vararg chunks: String): Pair<String, Boolean> {
        val f = TurnMarkerFilter()
        val out = StringBuilder()
        for (c in chunks) {
            out.append(f.push(c))
            if (f.reachedMarker) break
        }
        out.append(f.finish())
        return out.toString() to f.reachedMarker
    }

    @Test fun issue47_trailing_newline_and_lone_lt_are_dropped() {
        assertEquals("Apple, Banana, Orange" to false, run("Apple", ", Banana", ", Orange", "\n", "<"))
    }

    @Test fun marker_split_across_pieces_cuts_the_reply() {
        assertEquals("Hi there" to true, run("Hi there", "\n<", "end_of", "_turn>", "never shown"))
    }

    @Test fun gemma4_style_marker_cuts_the_reply() {
        assertEquals("Done." to true, run("Done.", "<turn|>"))
    }

    @Test fun ordinary_less_than_is_kept() {
        assertEquals("a < b and x<y" to false, run("a ", "<", " b and x", "<", "y"))
    }

    @Test fun html_like_text_that_is_not_a_marker_is_kept() {
        assertEquals("use <div> here" to false, run("use <", "div> here"))
    }

    @Test fun text_is_released_as_soon_as_it_cannot_be_a_marker() {
        val f = TurnMarkerFilter()
        assertEquals("Hello", f.push("Hello"))
        assertEquals("", f.push(" <"))
        assertEquals(" <b", f.push("b"))
        assertFalse(f.reachedMarker)
    }

    @Test fun nothing_after_a_marker_is_emitted() {
        val f = TurnMarkerFilter()
        assertEquals("ok", f.push("ok<|im_end|>tail"))
        assertTrue(f.reachedMarker)
        assertEquals("", f.push("more"))
        assertEquals("", f.finish())
    }
}
