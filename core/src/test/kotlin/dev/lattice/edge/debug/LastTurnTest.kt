package dev.lattice.edge.debug

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LastTurnTest {
    private val build = LastTurn.Build(
        systemText = "You are HexCore.\nUse the remember tool when asked to remember.",
        earlier = listOf("user" to "hi", "model" to "hello"),
        tools = listOf("remember", "recall"),
        thinking = true,
        maxOutputTokens = 2048,
        sampler = "model default",
    )

    @After fun reset() = LastTurn.clear()

    @Test
    fun a_built_turn_shows_every_part_in_full() {
        val t = LastTurn.text(LastTurn.Record("Gemma", "gemma.litertlm", "GPU", false, 0, build, "Remember that I'm your creator", reply = "Understood.", thinkingText = "No tools are needed.", finished = true))
        listOf("built for this turn", "THINKING: on", "MAX OUTPUT TOKENS: 2048", "TOOLS (2): remember, recall", "You are HexCore.", "[user] hi", "[model] hello", "Remember that I'm your creator", "No tools are needed.", "Understood.", "TOOL CALLS (0)").forEach {
            assertTrue(it, t.contains(it))
        }
        assertFalse(t.contains("not finished"))
    }

    @Test
    fun a_reused_turn_says_only_the_sent_text_was_new() {
        val t = LastTurn.text(LastTurn.Record("Gemma", "m", "CPU", true, 3, build, "next"))
        assertTrue(t.contains("reused"))
        assertTrue(t.contains("took in 3 more turn(s)"))
        assertTrue(t.contains("REPLY (not finished)"))
    }

    @Test
    fun only_the_last_turn_is_kept_and_update_needs_one() {
        assertNull(LastTurn.last)
        LastTurn.update { it.copy(reply = "x") }
        assertNull(LastTurn.last)
        LastTurn.put(LastTurn.Record("Gemma", "m", "CPU", false, 0, build, "one"))
        LastTurn.put(LastTurn.Record("Gemma", "m", "CPU", false, 0, build, "two"))
        LastTurn.update { it.copy(reply = "r") }
        assertEquals("two", LastTurn.last?.sent)
        assertEquals("r", LastTurn.last?.reply)
    }
}
