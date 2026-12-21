package dev.lattice.edge.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #262: only a selection the host reported since the keyboard opened is trusted. */
class SelectionTrackerTest {
    @Test fun the_initial_hint_is_never_returned_as_a_reported_selection() {
        val t = SelectionTracker()
        t.onStart(3, 7)
        assertNull(t.selection())
        assertTrue("the hint still shows a selection in the drawer", t.hasSelection)
    }

    @Test fun a_reported_selection_is_returned_in_order() {
        val t = SelectionTracker()
        t.onStart(-1, -1)
        t.onReported(9, 4)
        assertEquals(4 to 9, t.selection())
    }

    @Test fun a_re_show_forgets_the_earlier_report_until_the_host_reports_again() {
        val t = SelectionTracker()
        t.onStart(0, 0)
        t.onReported(5, 5)
        t.onStart(5, 5) // re-show: the hint may be stale
        assertNull(t.selection())
        t.onReported(6, 6) // the immediate cursor update after the re-show
        assertEquals(6 to 6, t.selection())
    }

    @Test fun finishing_the_field_forgets_everything() {
        val t = SelectionTracker()
        t.onStart(0, 0)
        t.onReported(2, 8)
        t.onFinish()
        assertNull(t.selection())
        assertFalse(t.hasSelection)
    }

    @Test fun an_unknown_reported_selection_is_not_returned() {
        val t = SelectionTracker()
        t.onStart(0, 0)
        t.onReported(-1, -1)
        assertNull(t.selection())
    }
}
