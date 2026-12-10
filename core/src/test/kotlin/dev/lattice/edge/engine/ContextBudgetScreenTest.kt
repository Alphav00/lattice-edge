package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBudgetScreenTest {
    private val window = ContextBudget.Window(totalTokens = 1000, reserveOutput = 100)
    private val sys = ChatMsg(Role.SYSTEM, "SYSTEM HEADER " + "h".repeat(700))
    private val mem = ChatMsg(Role.SYSTEM, "MEMORY " + "m".repeat(350), memory = true)
    private fun screen(chars: Int) = ChatMsg(Role.SYSTEM, "SCREEN " + "s".repeat(chars), screen = true)
    private val user = ChatMsg(Role.USER, "what is this?")

    @Test fun screen_block_is_trimmed_before_the_system_header_and_memory() {
        val history = listOf(sys, mem, screen(3000), user)
        val fit = ContextBudget.fit(history, window)
        val out = fit.history
        assertEquals(sys.content, out.first { !it.isContextBlock }.content)
        assertEquals(mem.content, out.first { it.memory }.content)
        val s = out.first { it.screen }
        assertTrue(s.content.length < 3000)
        assertTrue(s.content.startsWith("SCREEN "))
        assertTrue(fit.estTokens <= window.inputBudget)
        assertTrue(fit.trimmed)
    }

    @Test fun screen_block_goes_entirely_when_nothing_of_it_fits() {
        val big = ChatMsg(Role.SYSTEM, "H".repeat(3200))
        val fit = ContextBudget.fit(listOf(big, screen(500), user), window)
        assertTrue(fit.history.none { it.screen })
        assertTrue(fit.droppedTurns >= 1)
        assertEquals("what is this?", fit.history.last().content)
    }

    @Test fun screen_block_is_not_mistaken_for_the_system_header() {
        // No header at all: the screen block is the first SYSTEM message and must still not take the header cut.
        val fit = ContextBudget.fit(listOf(screen(6000), user), window)
        assertEquals("what is this?", fit.history.last().content)
        assertTrue(fit.estTokens <= window.inputBudget)
    }

    @Test fun a_screen_block_that_fits_is_kept_whole() {
        val s = screen(100)
        val fit = ContextBudget.fit(listOf(sys, s, user), window)
        assertEquals(listOf(sys, s, user), fit.history)
        assertFalse(fit.trimmed)
    }
}
