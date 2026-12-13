package dev.lattice.edge.ime

import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingOwnerTest {

    /** Cycle's old run finishes after the new run started: it must not clear the new run's flag. */
    @Test fun an_old_run_cannot_end_the_new_run() {
        val owner = StreamingOwner()
        val first = Job()
        val second = Job()

        owner.begin(first)
        owner.begin(second)

        assertFalse(owner.end(first))
        assertTrue(owner.end(second))
        assertFalse(owner.end(second))
    }

    /** Cancel or a new run clears ownership first, so the cancelled run's late end does nothing. */
    @Test fun clear_stops_the_old_run_from_ending() {
        val owner = StreamingOwner()
        val first = Job()

        owner.begin(first)
        owner.clear()

        assertFalse(owner.end(first))
    }
}
