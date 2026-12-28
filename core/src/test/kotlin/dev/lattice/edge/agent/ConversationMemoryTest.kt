package dev.lattice.edge.agent

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationMemoryTest {
    private fun exchange(i: Int) = listOf(
        ChatMsg(Role.USER, "question $i"),
        ChatMsg(Role.ASSISTANT, "answer $i"),
    )

    @Test
    fun a_short_chat_is_kept_whole_and_summarised_as_nothing() {
        val history = (1..3).flatMap { exchange(it) }
        val window = ConversationMemory.window(history, ConversationPolicy(maxExchanges = 6))
        assertEquals(history, window.kept)
        assertEquals("", window.summary)
        assertEquals(0, window.dropped)
    }

    @Test
    fun the_newest_exchanges_stay_and_the_oldest_are_dropped() {
        val history = (1..10).flatMap { exchange(it) }
        val window = ConversationMemory.window(history, ConversationPolicy(maxExchanges = 2))
        assertEquals(listOf("question 9", "answer 9", "question 10", "answer 10"), window.kept.map { it.content })
        assertEquals(16, window.dropped)
        assertTrue(window.summary, window.summary.contains("question 1"))
        assertTrue(window.summary, window.summary.contains("answer 8"))
        assertTrue(window.summary, !window.summary.contains("question 9"))
    }

    @Test
    fun the_summary_stays_inside_its_character_cap_and_keeps_the_newest_lines() {
        val history = (1..40).flatMap { i -> listOf(ChatMsg(Role.USER, "q$i " + "x".repeat(120)), ChatMsg(Role.ASSISTANT, "a$i")) }
        val window = ConversationMemory.window(history, ConversationPolicy(maxExchanges = 1, summaryMaxChars = 400))
        assertTrue(window.summary.length.toString(), window.summary.length <= 400)
        assertTrue(window.summary, window.summary.startsWith(ConversationMemory.SUMMARY_HEADER))
        assertTrue(window.summary, window.summary.contains("q39"))
        assertTrue(window.summary, !window.summary.contains("q1 "))
    }

    @Test
    fun system_and_tool_rows_are_not_summarised() {
        val dropped = listOf(
            ChatMsg(Role.SYSTEM, "a context block"),
            ChatMsg(Role.USER, "what time is it"),
            ChatMsg(Role.TOOL, "tool row"),
            ChatMsg(Role.ASSISTANT, "noon"),
        )
        val summary = ConversationMemory.summaryOf(dropped, ConversationPolicy())
        assertTrue(summary, summary.contains("what time is it"))
        assertTrue(summary, summary.contains("noon"))
        assertTrue(summary, !summary.contains("a context block"))
        assertTrue(summary, !summary.contains("tool row"))
    }

    @Test
    fun history_puts_the_summary_first_as_a_context_block() {
        val history = (1..4).flatMap { exchange(it) }
        val window = ConversationMemory.window(history, ConversationPolicy(maxExchanges = 1))
        val withSystem = window.history("You are Horus.")
        assertEquals(Role.SYSTEM, withSystem[0].role)
        assertEquals("You are Horus.", withSystem[0].content)
        assertTrue(withSystem[1].summary)
        assertEquals(Role.USER, withSystem[2].role)
        assertEquals("question 4", withSystem[2].content)
    }

    @Test
    fun a_blank_policy_keeps_only_the_last_exchange() {
        val history = (1..2).flatMap { exchange(it) }
        val window = ConversationMemory.window(history, ConversationPolicy(maxExchanges = 0, summaryMaxChars = 0))
        assertTrue(window.kept.isEmpty())
        assertEquals("", window.summary)
        assertEquals(4, window.dropped)
    }
}
