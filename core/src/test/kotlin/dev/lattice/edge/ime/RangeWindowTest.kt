package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RangeWindowTest {
    // Field "0123456789ABCDEF"; window read: before="2345" (abs 2..6), selected="678" (6..9), after="9AB" (9..12).
    private fun s(start: Int, end: Int) = RangeWindow.slice(start, end, 6, 9, "2345", "678", "9AB")

    @Test fun fully_covered_range_before_cursor() = assertEquals("34", s(3, 5))
    @Test fun fully_covered_range_after_selection() = assertEquals("9A", s(9, 11))
    @Test fun range_spanning_the_selection() = assertEquals("456789", s(4, 10))
    @Test fun range_equal_to_selection() = assertEquals("678", s(6, 9))
    @Test fun whole_window() = assertEquals("23456789AB", s(2, 12))
    @Test fun partly_covered_start_is_null() = assertNull(s(1, 5))
    @Test fun partly_covered_end_is_null() = assertNull(s(10, 13))
    @Test fun not_covered_is_null() { assertNull(s(0, 2)); assertNull(s(12, 14)) }
    @Test fun reversed_range_and_reversed_selection() = assertEquals("45", RangeWindow.slice(6, 4, 9, 6, "2345", "678", "9AB"))
    @Test fun empty_range_inside_window_is_empty() = assertEquals("", s(7, 7))

    @Test fun empty_selection_cursor() {
        assertEquals("cd", RangeWindow.slice(2, 4, 4, 4, "abcd", "", "efg")) // before cursor
        assertEquals("ef", RangeWindow.slice(4, 6, 4, 4, "abcd", "", "efg")) // after cursor
        assertEquals("bcde", RangeWindow.slice(1, 5, 4, 4, "abcd", "", "efg")) // spanning the cursor
        assertNull(RangeWindow.slice(0, 8, 4, 4, "abcd", "", "efg"))
    }

    @Test fun before_shorter_than_offset_when_field_start_is_in_window() = assertEquals("abc", RangeWindow.slice(0, 3, 2, 2, "ab", "", "cd"))

    @Test fun inconsistent_inputs_are_null() {
        assertNull(RangeWindow.slice(0, 1, 6, 9, "2345", "67", "9AB")) // selected length != selection span
        assertNull(RangeWindow.slice(0, 1, 1, 1, "abc", "", "d")) // before longer than the cursor offset
        assertNull(RangeWindow.slice(-1, 2, 2, 2, "ab", "", "c"))
        assertNull(RangeWindow.slice(0, 1, -1, -1, "", "", ""))
    }

    @Test fun plausible_offset_rules() {
        assertEquals(true, RangeWindow.plausible(0, 3, 8192)) // field start, short before
        assertEquals(false, RangeWindow.plausible(0, 8193, 8192)) // field start but more than requested
        assertEquals(true, RangeWindow.plausible(500, 8192, 8192)) // cut at start, full window
        assertEquals(false, RangeWindow.plausible(500, 10, 8192)) // cut at start but short before
        assertEquals(false, RangeWindow.plausible(-1, 3, 8192)) // unknown offset
    }
}
