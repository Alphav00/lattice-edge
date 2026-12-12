package dev.lattice.edge.router

import dev.lattice.edge.model.EngineId.GEMMA
import dev.lattice.edge.model.EngineId.GGUF
import dev.lattice.edge.model.EngineId.NANO
import dev.lattice.edge.model.EngineId.OWUI
import org.junit.Assert.assertEquals
import org.junit.Test

class SlowEnginesTest {

    @Test fun nothing_slow_keeps_the_order() {
        val s = SlowEngines()
        assertEquals(listOf(GGUF, GEMMA, OWUI) to emptyList<Any>(), s.reorder("c", listOf(GGUF, GEMMA, OWUI)))
    }

    @Test fun a_slow_engine_moves_behind_the_other_on_device_ones_and_cloud_keeps_its_place() {
        val s = SlowEngines()
        s.timedOut("c", GGUF)
        assertEquals(listOf(GEMMA, GGUF, OWUI) to listOf(GGUF), s.reorder("c", listOf(GGUF, GEMMA, OWUI)))
        s.timedOut("c", GGUF)
        // Cloud first stays first: a demotion never changes where Open WebUI sits.
        assertEquals(listOf(OWUI, GEMMA, GGUF) to listOf(GGUF), s.reorder("c", listOf(OWUI, GGUF, GEMMA)))
    }

    @Test fun the_only_on_device_engine_is_not_moved_behind_the_cloud() {
        val s = SlowEngines()
        s.timedOut("c", GGUF)
        assertEquals(listOf(GGUF, OWUI) to emptyList<Any>(), s.reorder("c", listOf(GGUF, OWUI)))
    }

    @Test fun a_demotion_lasts_the_set_number_of_turns() {
        val s = SlowEngines(turns = 2)
        s.timedOut("c", NANO)
        val order = listOf(NANO, GEMMA, OWUI)
        assertEquals(listOf(GEMMA, NANO, OWUI), s.reorder("c", order).first)
        assertEquals(listOf(GEMMA, NANO, OWUI), s.reorder("c", order).first)
        assertEquals(order, s.reorder("c", order).first)
    }

    @Test fun answering_clears_it_and_chats_are_separate() {
        val s = SlowEngines()
        s.timedOut("a", NANO)
        val order = listOf(NANO, GEMMA, OWUI)
        assertEquals(order, s.reorder("b", order).first)
        s.answered("a", NANO)
        assertEquals(order, s.reorder("a", order).first)
    }
}
