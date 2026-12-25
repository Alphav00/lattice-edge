package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GemmaSystemOverheadTest {
    @Test fun rule_is_added_only_when_tools_are_offered() {
        val history = listOf(ChatMsg(Role.SYSTEM, "You are concise."), ChatMsg(Role.USER, "hi"))
        val tools = listOf(ToolSpec("t", "desc"))
        val rule = GemmaEngine.systemOverheadText(history, tools, "ID")
        assertTrue(rule.contains(GemmaEngine.TOOL_RULE))
        assertTrue(rule.contains(GemmaEngine.NO_WEB_RULE))
        assertEquals("", GemmaEngine.systemOverheadText(history, emptyList(), "ID"))
    }

    @Test fun identity_is_added_only_without_a_plain_system_message() {
        assertEquals("ID", GemmaEngine.systemOverheadText(listOf(ChatMsg(Role.USER, "hi")), emptyList(), "ID"))
        assertEquals("", GemmaEngine.systemOverheadText(
            listOf(ChatMsg(Role.SYSTEM, "You are concise."), ChatMsg(Role.USER, "hi")), emptyList(), "ID",
        ))
    }
}
