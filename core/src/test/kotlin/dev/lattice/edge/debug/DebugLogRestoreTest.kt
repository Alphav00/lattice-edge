package dev.lattice.edge.debug

import org.junit.Assert.assertEquals
import org.junit.Test

class DebugLogRestoreTest {
    @Test
    fun restore_merges_saved_events_behind_this_runs_events_without_the_sink() {
        val persisted = mutableListOf<List<DebugEvent>>()
        val sunk = mutableListOf<DebugEvent>()
        val log = DebugLog(capacity = 4, persist = { persisted += it }, sink = { sunk += it })
        log.add("startup", atMillis = 5_000)
        log.restore(listOf(DebugEvent(1_000, "done"), DebugEvent(3_000, "route"), DebugEvent(2_000, "fallback"), DebugEvent(500, "old")))
        assertEquals(listOf(5_000L, 3_000L, 2_000L, 1_000L), log.events.value.map { it.atMillis })
        assertEquals(listOf("startup"), sunk.map { it.kind })
        assertEquals(log.events.value, persisted.last())
    }

    @Test
    fun restore_of_the_same_events_twice_keeps_one_copy_and_empty_does_nothing() {
        var saves = 0
        val log = DebugLog(persist = { saves++ })
        val older = listOf(DebugEvent(2_000, "done"), DebugEvent(1_000, "route"))
        log.restore(older); log.restore(older); log.restore(emptyList())
        assertEquals(2, log.events.value.size)
        assertEquals(2, saves)
    }

    @Test
    fun an_event_with_an_older_time_still_lands_in_order() {
        val log = DebugLog(capacity = 3)
        log.add("a", atMillis = 1_000); log.add("c", atMillis = 3_000)
        log.add("b", atMillis = 2_000)
        log.add("d", atMillis = 4_000)
        assertEquals(listOf("d", "c", "b"), log.events.value.map { it.kind })
    }
}
