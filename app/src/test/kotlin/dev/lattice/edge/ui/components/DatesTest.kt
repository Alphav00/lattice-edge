package dev.lattice.edge.ui.components

import dev.lattice.edge.ui.memory.memoryDateTime
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/** UI-82: Memory and Chat show a time through the same helper, so they cannot drift apart. */
class DatesTest {
    @Test fun memory_uses_the_shared_date_time() {
        val at = 1_797_570_000_000L
        assertEquals(shownDateTime(at), memoryDateTime(Instant.ofEpochMilli(at)))
    }
}
