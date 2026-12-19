package dev.lattice.edge.router

import dev.lattice.edge.model.EngineId.GEMMA
import dev.lattice.edge.model.EngineId.GGUF
import dev.lattice.edge.model.EngineId.NANO
import org.junit.Assert.assertEquals
import org.junit.Test

class SlowEnginesTest {

    @Test fun nothing_slow_keeps_the_order() {
        val s = SlowEngines()
        assertEquals(listOf(GGUF, GEMMA) to emptyList<Any>(), s.reorder("c", listOf(GGUF, GEMMA)))
    }

    @Test fun a_slow_engine_moves_behind_the_other_ones() {
        val s = SlowEngines()
        s.timedOut("c", GGUF)
        assertEquals(listOf(GEMMA, GGUF) to listOf(GGUF), s.reorder("c", listOf(GGUF, GEMMA)))
        s.timedOut("c", GGUF)
        assertEquals(listOf(NANO, GEMMA, GGUF) to listOf(GGUF), s.reorder("c", listOf(GGUF, NANO, GEMMA)))
    }

    @Test fun the_only_engine_is_not_moved() {
        val s = SlowEngines()
        s.timedOut("c", GGUF)
        assertEquals(listOf(GGUF) to emptyList<Any>(), s.reorder("c", listOf(GGUF)))
    }

    @Test fun a_demotion_lasts_the_set_number_of_turns() {
        val s = SlowEngines(turns = 2)
        s.timedOut("c", NANO)
        val order = listOf(NANO, GEMMA)
        assertEquals(listOf(GEMMA, NANO), s.reorder("c", order).first)
        assertEquals(listOf(GEMMA, NANO), s.reorder("c", order).first)
        assertEquals(order, s.reorder("c", order).first)
    }

    @Test fun answering_clears_it_and_chats_are_separate() {
        val s = SlowEngines()
        s.timedOut("a", NANO)
        val order = listOf(NANO, GEMMA)
        assertEquals(order, s.reorder("b", order).first)
        s.answered("a", NANO)
        assertEquals(order, s.reorder("a", order).first)
    }
}
