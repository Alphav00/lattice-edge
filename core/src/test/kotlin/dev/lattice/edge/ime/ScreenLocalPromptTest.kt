package dev.lattice.edge.ime

import dev.lattice.edge.engine.LocalPrompt
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenLocalPromptTest {
    @Test fun screen_block_goes_after_the_system_text_and_never_replaces_the_default() {
        val h = listOf(ChatMsg(Role.SYSTEM, "SCREEN TEXT", screen = true), ChatMsg(Role.USER, "q"))
        assertEquals("DEFAULT\n\nSCREEN TEXT", LocalPrompt.system(h, "DEFAULT"))
    }

    @Test fun memory_then_screen_follow_the_system_messages_in_order() {
        val h = listOf(
            ChatMsg(Role.SYSTEM, "SYS"), ChatMsg(Role.SYSTEM, "MEM", memory = true),
            ChatMsg(Role.SYSTEM, "SCR", screen = true), ChatMsg(Role.USER, "q"),
        )
        assertEquals("SYS\n\nMEM\n\nSCR", LocalPrompt.system(h, "DEFAULT"))
        assertEquals(listOf(ChatMsg(Role.SYSTEM, "SYS\n\nMEM\n\nSCR"), ChatMsg(Role.USER, "q")), LocalPrompt.mergeSystem(h, "DEFAULT"))
    }
}
