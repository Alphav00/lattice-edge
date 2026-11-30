package dev.lattice.edge.engine

import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keyboard's instructions travel as a SYSTEM message; on-device engines must keep them (KEYBOARD_SPEC 2.2). */
class LocalPromptTest {
    private val default = "You are Lattice Edge, Chi's concise personal assistant."
    private val spec = PromptBuilder.Spec(refine = RefineAction.TIGHTEN)
    private val keyboard = ImeRouterPolicy.request(PromptBuilder.system(spec), PromptBuilder.user(spec, "um so I think we should go"), cloudAllowed = false).history

    @Test fun keyboard_instructions_replace_the_default_system_prompt() {
        assertEquals(PromptBuilder.system(spec), LocalPrompt.system(keyboard, default))
    }

    @Test fun nano_prompt_carries_the_keyboard_instructions_and_the_text() {
        val p = LocalPrompt.nano(keyboard, default, 4_000)
        assertTrue(p, p.startsWith(PromptBuilder.HEADER))
        assertTrue(p, RefineAction.TIGHTEN.fragment in p)
        assertTrue(p, p.endsWith("User: um so I think we should go\nAssistant:"))
    }

    @Test fun chat_history_without_system_keeps_the_old_prompt_byte_for_byte() {
        val chat = listOf(ChatMsg(Role.USER, "hi"), ChatMsg(Role.ASSISTANT, "hello"), ChatMsg(Role.USER, "time?"))
        assertEquals(default, LocalPrompt.system(chat, default))
        assertEquals("$default\n\nUser: hi\nAssistant: hello\nUser: time?\nAssistant:", LocalPrompt.nano(chat, default, 4_000))
    }

    @Test fun turn_budget_still_drops_oldest_turns_but_never_the_system_text() {
        val h = listOf(ChatMsg(Role.SYSTEM, "SYS")) + (1..5).map { ChatMsg(Role.USER, "x".repeat(10) + it) }
        val p = LocalPrompt.nano(h, default, 40) // each turn is 17 chars: two fit
        assertTrue(p, p.startsWith("SYS\n\n"))
        assertTrue(p, "xxxxxxxxxx5" in p && "xxxxxxxxxx4" in p && "xxxxxxxxxx3" !in p)
    }
}
