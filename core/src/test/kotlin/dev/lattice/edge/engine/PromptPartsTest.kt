package dev.lattice.edge.engine

import dev.lattice.edge.model.Attachment
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptPartsTest {
    private val history = listOf(
        ChatMsg(Role.SYSTEM, "Be brief.\n\nAGENTS.md:\nUse metric units."),
        ChatMsg(Role.SYSTEM, "Memory: likes tea", memory = true),
        ChatMsg(Role.SYSTEM, "Screen: a list of trains", screen = true),
        ChatMsg(Role.USER, "earlier question"),
        ChatMsg(Role.ASSISTANT, "earlier answer"),
        ChatMsg(Role.TOOL, "tool output 42"),
        ChatMsg(Role.USER, "look at this", attachments = listOf(Attachment("a"), Attachment("b"))),
    )

    @Test fun each_part_is_classified() {
        val parts = PromptParts.of(history)
        assertEquals(PromptPart.entries.toSet(), parts.keys)
        assertEquals("Memory: likes tea".length, parts.getValue(PromptPart.MEMORY).chars)
        assertEquals("Screen: a list of trains".length, parts.getValue(PromptPart.SCREEN).chars)
        assertEquals("earlier question".length + "earlier answer".length, parts.getValue(PromptPart.HISTORY).chars)
        assertEquals("look at this".length, parts.getValue(PromptPart.USER).chars)
        assertEquals("tool output 42".length, parts.getValue(PromptPart.TOOLS).chars)
        assertEquals("Be brief.\n\n".length, parts.getValue(PromptPart.SYSTEM).chars)
        assertEquals("AGENTS.md:\nUse metric units.".length, parts.getValue(PromptPart.AGENTS).chars)
    }

    @Test fun images_are_counted() {
        assertEquals(PartSize(2 * ContextBudget.IMAGE_TOKENS, 0), PromptParts.of(history).getValue(PromptPart.IMAGES))
    }

    @Test fun sum_equals_the_budget_estimate() {
        assertEquals(ContextBudget.estimate(history), PromptParts.of(history).values.sumOf { it.tokens })
        val plain = listOf(ChatMsg(Role.SYSTEM, "sys"), ChatMsg(Role.USER, "hi"))
        assertEquals(ContextBudget.estimate(plain), PromptParts.of(plain).values.sumOf { it.tokens })
    }

    @Test fun empty_parts_are_left_out() {
        val parts = PromptParts.of(listOf(ChatMsg(Role.USER, "hi")))
        assertEquals(setOf(PromptPart.USER), parts.keys)
        assertNull(parts[PromptPart.MEMORY])
        assertTrue(PromptParts.of(emptyList()).isEmpty())
    }

    @Test fun system_without_agents_is_all_system() {
        val parts = PromptParts.of(listOf(ChatMsg(Role.SYSTEM, "Be brief."), ChatMsg(Role.USER, "hi")))
        assertFalse(PromptPart.AGENTS in parts)
        assertEquals("Be brief.".length, parts.getValue(PromptPart.SYSTEM).chars)
    }
}
