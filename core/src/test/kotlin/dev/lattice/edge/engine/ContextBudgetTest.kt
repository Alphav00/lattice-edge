package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBudgetTest {
    private val window = ContextBudget.Window(totalTokens = 4096, reserveOutput = 1024)

    private fun chat(pairs: Int, size: Int): List<ChatMsg> = (0 until pairs).flatMap { i ->
        listOf(ChatMsg(Role.USER, "u$i " + "a".repeat(size)), ChatMsg(Role.ASSISTANT, "r$i " + "b".repeat(size)))
    }

    @Test fun under_budget_history_is_unchanged() {
        val h = listOf(ChatMsg(Role.SYSTEM, "sys")) + chat(3, 20) + ChatMsg(Role.USER, "now")
        val fit = ContextBudget.fit(h, window)
        assertEquals(h, fit.history)
        assertFalse(fit.trimmed)
    }

    @Test fun oldest_pairs_go_first_and_system_memory_and_last_user_stay() {
        val sys = ChatMsg(Role.SYSTEM, "system header")
        val mem = ChatMsg(Role.SYSTEM, "memory block", memory = true)
        val last = ChatMsg(Role.USER, "the question")
        val h = listOf(sys, mem) + chat(40, 400) + last
        val fit = ContextBudget.fit(h, window)
        assertTrue(fit.trimmed)
        assertTrue(fit.droppedTurns > 0)
        assertEquals(sys, fit.history[0])
        assertEquals(mem, fit.history[1])
        assertEquals(last, fit.history.last())
        // Newest pair kept, oldest gone.
        assertTrue(fit.history.any { it.content.startsWith("r39 ") })
        assertFalse(fit.history.any { it.content.startsWith("u0 ") })
        assertTrue(fit.estTokens <= window.inputBudget)
    }

    @Test fun no_reply_is_left_at_the_front_without_its_user_message() {
        val h = listOf(ChatMsg(Role.SYSTEM, "s")) + chat(40, 400) + ChatMsg(Role.USER, "q")
        val turns = ContextBudget.fit(h, window).history.filter { it.role != Role.SYSTEM }
        assertEquals(Role.USER, turns.first().role)
    }

    @Test fun huge_last_user_keeps_its_tail() {
        val text = "HEAD" + "x".repeat(20_000) + "TAIL"
        val h = listOf(ChatMsg(Role.SYSTEM, "s"), ChatMsg(Role.USER, text))
        val fit = ContextBudget.fit(h, window)
        val kept = fit.history.last().content
        assertTrue(kept.endsWith("TAIL"))
        assertFalse(kept.startsWith("HEAD"))
        assertTrue(fit.trimmedChars > 0)
        assertTrue(fit.estTokens <= window.inputBudget)
    }

    @Test fun cjk_estimates_larger_than_latin_of_same_length() {
        val latin = "a".repeat(700)
        val cjk = "中".repeat(700)
        assertTrue(ContextBudget.estimate(cjk) > ContextBudget.estimate(latin))
        assertEquals(700, ContextBudget.estimate(cjk))
        assertEquals(200, ContextBudget.estimate(latin))
    }

    @Test fun mixed_text_counts_each_class() {
        assertEquals(10 + 2, ContextBudget.estimate("あ".repeat(10) + "abcdefg"))
    }

    @Test fun reserve_defaults_and_is_capped_at_half_the_window() {
        assertEquals(1024, ContextBudget.reserveFor(null, 4096))
        assertEquals(2048, ContextBudget.reserveFor(8192, 4096))
        assertEquals(256, ContextBudget.reserveFor(10, 4096))
        assertEquals(500, ContextBudget.reserveFor(500, 4096))
    }

    @Test fun tool_result_cap_adds_suffix() {
        val long = "z".repeat(2500)
        val capped = ContextBudget.capToolResult(long)
        assertEquals(2000 + ContextBudget.TRUNCATED_SUFFIX.length, capped.length)
        assertTrue(capped.endsWith(ContextBudget.TRUNCATED_SUFFIX))
        assertEquals("short", ContextBudget.capToolResult("short"))
    }
}
