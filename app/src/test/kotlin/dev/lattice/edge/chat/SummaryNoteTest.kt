package dev.lattice.edge.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** CC.3: the "N older summarised" note under a reply comes from the route reason. */
class SummaryNoteTest {
    @Test fun the_note_reads_the_summarised_part() {
        assertEquals("12 older summarised", summaryNoteOf("on-device; trimmed: 30; summarised: 12"))
    }

    @Test fun no_summary_no_note() {
        assertNull(summaryNoteOf("on-device; trimmed: 30"))
        assertNull(summaryNoteOf(null))
        assertNull(summaryNoteOf("summarised: many"))
    }
}
