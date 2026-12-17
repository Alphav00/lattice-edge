package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CC.2: [ContextBudget.fit] keeps the `keepFirst` groups whole before its newest-first fill. */
class ContextBudgetKeepFirstTest {
    private val window = ContextBudget.Window(totalTokens = 1200, reserveOutput = 256)
    private val history: List<ChatMsg> = listOf(ChatMsg(Role.SYSTEM, "sys")) + (0 until 12).flatMap { i ->
        listOf(ChatMsg(Role.USER, "q$i " + "a".repeat(300)), ChatMsg(Role.ASSISTANT, "r$i " + "b".repeat(300)))
    } + ChatMsg(Role.USER, "last")

    @Test fun empty_keep_first_is_the_old_fit() {
        val fit = ContextBudget.fit(history, window)
        assertFalse(fit.history.any { it.content.startsWith("q0 ") })
        assertEquals(fit, ContextBudget.fit(history, window, keepFirst = emptyList()))
    }

    @Test fun a_listed_old_group_is_kept_whole_and_in_order() {
        val fit = ContextBudget.fit(history, window, keepFirst = listOf(1))
        val q0 = fit.history.indexOfFirst { it.content.startsWith("q0 ") }
        assertEquals(1, q0)
        assertTrue(fit.history[2].content.startsWith("r0 "))
        assertEquals("last", fit.history.last().content)
        assertFalse(fit.overBudget)
    }

    @Test fun pinned_reply_and_unknown_indices_are_ignored() {
        // 2 is a reply, 999 is out of range, 0 is SYSTEM: none of them changes the fit.
        assertEquals(ContextBudget.fit(history, window), ContextBudget.fit(history, window, keepFirst = listOf(2, 999, 0)))
    }
}
