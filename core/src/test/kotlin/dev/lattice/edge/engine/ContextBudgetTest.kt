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

    @Test fun huge_system_prompt_keeps_the_question_whole() {
        // MAJOR-1 (PR #194 review): a 20,000-character system prompt used to leave an empty USER message.
        val question = ChatMsg(Role.USER, "what is the capital of France?")
        val sys = ChatMsg(Role.SYSTEM, "AGENTS " + "x".repeat(20_000))
        val fit = ContextBudget.fit(listOf(sys, question), window)
        assertEquals(question, fit.history.last())
        assertTrue(fit.history.first().content.startsWith("AGENTS "))
        assertTrue(fit.history.first().content.length < sys.content.length)
        assertTrue(fit.trimmed)
        assertTrue(fit.estTokens <= window.inputBudget)
    }

    @Test fun long_agents_md_and_memory_keep_a_long_question_whole() {
        val sys = ChatMsg(Role.SYSTEM, "y".repeat(12_000))
        val mem = ChatMsg(Role.SYSTEM, "m".repeat(2_400), memory = true)
        val question = ChatMsg(Role.USER, "q".repeat(3_000))
        val fit = ContextBudget.fit(listOf(sys, mem) + chat(5, 200) + question, window)
        assertEquals(question, fit.history.last())
        assertTrue(fit.history.contains(mem))
        assertEquals(1, fit.trimmedTurns)
        assertTrue(fit.estTokens <= window.inputBudget)
    }

    @Test fun question_is_never_emptied_even_when_the_memory_block_fills_the_window() {
        val mem = ChatMsg(Role.SYSTEM, "m".repeat(12_000), memory = true)
        val question = ChatMsg(Role.USER, "z".repeat(3_000) + "END")
        val fit = ContextBudget.fit(listOf(ChatMsg(Role.SYSTEM, "s"), mem, question), window)
        val kept = fit.history.last().content
        assertTrue(kept.endsWith("END"))
        assertTrue(ContextBudget.estimate(kept) >= ContextBudget.MIN_USER_TOKENS)
    }

    @Test fun output_cap_never_raises_max_tokens() {
        // MAJOR-2 (PR #194 review): Max tokens 100 used to become a 256-token output cap.
        assertEquals(100, ContextBudget.outputCap(100, 4096))
        assertEquals(1, ContextBudget.outputCap(1, 4096))
        assertEquals(2048, ContextBudget.outputCap(8192, 4096))
        assertEquals(null, ContextBudget.outputCap(null, 4096))
        // The prompt reserve keeps its floor; only the cap sent to the engine follows the user.
        assertEquals(256, ContextBudget.reserveFor(100, 4096))
    }

    @Test fun emoji_and_symbols_count_at_least_a_token_each() {
        assertTrue(ContextBudget.estimate("\uD83D\uDE00".repeat(100)) >= 100)
        assertTrue(ContextBudget.estimate("\u2764".repeat(50)) >= 50)
    }

    @Test fun tool_result_cap_does_not_split_a_surrogate_pair() {
        val text = "a".repeat(1999) + "\uD83D\uDE00" + "b".repeat(100)
        val capped = ContextBudget.capToolResult(text)
        val body = capped.removeSuffix(ContextBudget.TRUNCATED_SUFFIX)
        assertEquals(1999, body.length)
        assertFalse(Character.isHighSurrogate(body.last()))
    }

    @Test fun fit_uses_real_token_counter_when_provided_and_falls_back_on_null() {
        val h = listOf(
            ChatMsg(Role.USER, "abcd"),
            ChatMsg(Role.ASSISTANT, "efgh"),
            ChatMsg(Role.USER, "ijkl"),
        )
        val window = ContextBudget.Window(totalTokens = 100, reserveOutput = 20) // inputBudget = 75
        // Custom tokenizer reports 40 tokens per message (40 + 8 = 48), so 3 messages = 144 > 75.
        val fit = ContextBudget.fit(h, window, tokenCounter = { 40 })
        assertTrue(fit.droppedTurns > 0)
        assertTrue(fit.estTokens <= window.inputBudget)

        // Null from tokenCounter falls back to ContextBudget.estimate, where all 3 fit easily.
        val fallbackFit = ContextBudget.fit(h, window, tokenCounter = { null })
        assertEquals(0, fallbackFit.droppedTurns)
    }
}
