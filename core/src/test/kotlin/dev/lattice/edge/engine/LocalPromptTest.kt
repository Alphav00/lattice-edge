package dev.lattice.edge.engine

import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The keyboard's instructions travel as a SYSTEM message; on-device engines must keep them (KEYBOARD_SPEC 2.2). */
class LocalPromptTest {
    private val default = LocalPrompt.DEFAULT_IDENTITY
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
        val p = LocalPrompt.nano(h, default, 40) // 37 left after "SYS"; each turn is 17 chars + newline: two fit
        assertTrue(p, p.startsWith("SYS\n\n"))
        assertTrue(p, "xxxxxxxxxx5" in p && "xxxxxxxxxx4" in p && "xxxxxxxxxx3" !in p)
    }

    @Test fun blank_system_messages_add_no_stray_separators() {
        val h = listOf(ChatMsg(Role.SYSTEM, "A"), ChatMsg(Role.SYSTEM, "  "), ChatMsg(Role.SYSTEM, "B"), ChatMsg(Role.USER, "u"))
        assertEquals("A\n\nB", LocalPrompt.system(h, default))
    }

    @Test fun long_system_text_counts_against_the_budget_and_long_text_keeps_its_end() {
        val sys = "S".repeat(1_800)
        val text = "start " + "m".repeat(3_000) + " THE END"
        val p = LocalPrompt.nano(listOf(ChatMsg(Role.SYSTEM, sys), ChatMsg(Role.USER, text)), default, 4_000)
        assertTrue(p.startsWith(sys))
        assertTrue(p, p.endsWith(" THE END\nAssistant:"))
        assertTrue(p, "start " !in p)
        // system + turn stay within the budget; only the fixed separators and "Assistant:" sit outside it
        assertEquals(4_000 + "\n\n".length + "\nAssistant:".length, p.length)
    }

    /** The bug lived in the app engines' wiring, so pin that both build their prompt through LocalPrompt. */
    @Test fun nano_and_gemma_build_their_prompt_with_local_prompt() {
        var d = File("").absoluteFile
        while (!File(d, "app").isDirectory && d.parentFile != null) d = d.parentFile
        val dir = File(d, "app/src/main/kotlin/dev/lattice/edge/engine")
        assertTrue("engine source dir missing: $dir", dir.isDirectory)
        val nano = File(dir, "NanoEngine.kt").readText()
        val gemma = File(dir, "GemmaEngine.kt").readText()
        assertTrue("NanoEngine must call LocalPrompt.nano", "LocalPrompt.nano(" in nano)
        assertTrue("GemmaEngine must call LocalPrompt.system", "LocalPrompt.system(" in gemma)
        assertTrue("GemmaEngine's system instruction must go through LocalPrompt", "val sysText = systemText(" in gemma)
        assertTrue("GemmaEngine must send the system text it built", "systemInstruction = Contents.of(sysText)" in gemma)
        assertTrue("GemmaEngine must leave out an empty system instruction", "if (sysText.isEmpty())" in gemma)
        val systemText = gemma.substringAfter("fun systemText(").substringBefore("\n    }")
        assertTrue("GemmaEngine.systemText must call LocalPrompt.system", "LocalPrompt.system(" in systemText)
        assertTrue("GemmaEngine.systemText must join the tool rule through LocalPrompt", "LocalPrompt.withToolRule(" in systemText)
    }

    @Test fun gemma_tool_rule_joins_the_system_text_in_three_ways() {
        val rule = "TOOL RULE"
        assertEquals("Be brief.", LocalPrompt.withToolRule("Be brief.", rule, toolsOffered = false))
        assertEquals("", LocalPrompt.withToolRule("", rule, toolsOffered = false))
        assertEquals(rule, LocalPrompt.withToolRule("", rule, toolsOffered = true))
        assertEquals("Be brief.\n\n$rule", LocalPrompt.withToolRule("Be brief.", rule, toolsOffered = true))
    }

    @Test fun gemma_system_text_with_a_blank_identity_line() {
        val chat = listOf(ChatMsg(Role.USER, "hi"))
        val rule = "TOOL RULE"
        // Blank identity, no SYSTEM text: no system instruction, or the tool rule alone with no leading blank lines.
        assertEquals("", LocalPrompt.withToolRule(LocalPrompt.system(chat, "  "), rule, toolsOffered = false))
        assertEquals(rule, LocalPrompt.withToolRule(LocalPrompt.system(chat, "  "), rule, toolsOffered = true))
        // A SYSTEM message still replaces the identity line, and the rule goes after it.
        val withSystem = listOf(ChatMsg(Role.SYSTEM, "Chi's prompt"), ChatMsg(Role.USER, "hi"))
        assertEquals("Chi's prompt\n\n$rule", LocalPrompt.withToolRule(LocalPrompt.system(withSystem, default), rule, toolsOffered = true))
    }

    @Test fun memory_block_never_replaces_the_identity_line() {
        val mem = ChatMsg(Role.SYSTEM, "MEMORY BLOCK", memory = true)
        val chat = listOf(mem, ChatMsg(Role.USER, "what's my name?"))
        assertEquals("$default\n\nMEMORY BLOCK", LocalPrompt.system(chat, default))
        assertTrue(LocalPrompt.nano(chat, default, 4_000).startsWith("$default\n\nMEMORY BLOCK\n\nUser: what's my name?"))
        // With Chi's own system prompt, the block goes after it (and the prompt still replaces the default).
        val withPrompt = listOf(ChatMsg(Role.SYSTEM, "Chi's prompt"), mem, ChatMsg(Role.USER, "hi"))
        assertEquals("Chi's prompt\n\nMEMORY BLOCK", LocalPrompt.system(withPrompt, default))
    }

    @Test fun merge_system_keeps_history_without_memory_and_orders_it_with_memory() {
        val plain = listOf(ChatMsg(Role.SYSTEM, "P"), ChatMsg(Role.USER, "u"))
        assertTrue(LocalPrompt.mergeSystem(plain, default) === plain)
        val noPrompt = listOf(ChatMsg(Role.SYSTEM, "M", memory = true), ChatMsg(Role.USER, "u"), ChatMsg(Role.ASSISTANT, "a"))
        assertEquals(
            listOf(ChatMsg(Role.SYSTEM, "$default\n\nM"), ChatMsg(Role.USER, "u"), ChatMsg(Role.ASSISTANT, "a")),
            LocalPrompt.mergeSystem(noPrompt, default),
        )
        val withPrompt = listOf(ChatMsg(Role.SYSTEM, "P"), ChatMsg(Role.SYSTEM, "M", memory = true), ChatMsg(Role.USER, "u"))
        assertEquals(listOf(ChatMsg(Role.SYSTEM, "P\n\nM"), ChatMsg(Role.USER, "u")), LocalPrompt.mergeSystem(withPrompt, default))
    }

    @Test fun default_identity_keeps_the_previous_text() {
        assertEquals("You are Lattice Edge, Chi's concise personal assistant.", LocalPrompt.DEFAULT_IDENTITY)
        assertEquals(LocalPrompt.DEFAULT_IDENTITY, NanoPolicy.DEFAULT_SYSTEM)
    }

    @Test fun custom_identity_line_is_used_when_there_are_no_system_messages() {
        val chat = listOf(ChatMsg(Role.USER, "hi"))
        assertEquals("You are Pip.", LocalPrompt.system(chat, "You are Pip."))
        assertEquals("You are Pip.\n\nUser: hi\nAssistant:", LocalPrompt.nano(chat, "You are Pip.", 4_000))
        // A SYSTEM message (Chi's prompt or the keyboard's instructions) still replaces it.
        val withPrompt = listOf(ChatMsg(Role.SYSTEM, "Chi's prompt"), ChatMsg(Role.USER, "hi"))
        assertEquals("Chi's prompt", LocalPrompt.system(withPrompt, "You are Pip."))
        assertEquals(PromptBuilder.system(spec), LocalPrompt.system(keyboard, "You are Pip."))
    }

    @Test fun blank_identity_line_means_no_system_text() {
        val chat = listOf(ChatMsg(Role.USER, "hi"))
        for (blank in listOf("", "   ")) {
            assertEquals("", LocalPrompt.system(chat, blank))
            assertEquals("User: hi\nAssistant:", LocalPrompt.nano(chat, blank, 4_000))
        }
        // The memory block stands alone, with no leading separator.
        val mem = listOf(ChatMsg(Role.SYSTEM, "MEMORY BLOCK", memory = true), ChatMsg(Role.USER, "hi"))
        assertEquals("MEMORY BLOCK", LocalPrompt.system(mem, ""))
        assertEquals("MEMORY BLOCK\n\nUser: hi\nAssistant:", LocalPrompt.nano(mem, "", 4_000))
        // SYSTEM messages still go first, then the memory block.
        val both = listOf(ChatMsg(Role.SYSTEM, "P"), ChatMsg(Role.SYSTEM, "MEMORY BLOCK", memory = true), ChatMsg(Role.USER, "hi"))
        assertEquals("P\n\nMEMORY BLOCK", LocalPrompt.system(both, ""))
    }

    /** Open WebUI merges with an empty default: the identity line never reaches it. */
    @Test fun merge_system_with_empty_default_sends_only_system_messages_and_memory() {
        val plain = listOf(ChatMsg(Role.USER, "u"))
        assertTrue(LocalPrompt.mergeSystem(plain, "") === plain)
        val memOnly = listOf(ChatMsg(Role.SYSTEM, "M", memory = true), ChatMsg(Role.USER, "u"))
        assertEquals(listOf(ChatMsg(Role.SYSTEM, "M"), ChatMsg(Role.USER, "u")), LocalPrompt.mergeSystem(memOnly, ""))
        val withPrompt = listOf(ChatMsg(Role.SYSTEM, "P"), ChatMsg(Role.SYSTEM, "A"), ChatMsg(Role.SYSTEM, "M", memory = true), ChatMsg(Role.USER, "u"))
        assertEquals(listOf(ChatMsg(Role.SYSTEM, "P\n\nA\n\nM"), ChatMsg(Role.USER, "u")), LocalPrompt.mergeSystem(withPrompt, ""))
        // A blank memory block leaves no empty SYSTEM message behind.
        val blankMem = listOf(ChatMsg(Role.SYSTEM, " ", memory = true), ChatMsg(Role.USER, "u"))
        assertEquals(listOf(ChatMsg(Role.USER, "u")), LocalPrompt.mergeSystem(blankMem, ""))
    }

    @Test fun huge_instructions_still_leave_room_for_the_text() {
        val p = LocalPrompt.nano(listOf(ChatMsg(Role.SYSTEM, "S".repeat(5_000)), ChatMsg(Role.USER, "keep me")), default, 4_000)
        assertTrue(p, p.endsWith("User: keep me\nAssistant:"))
    }

    /** PR 249 M2: a turn at the Router's Nano limit is never cut, even behind very long instructions. */
    @Test fun turn_at_the_whole_turn_limit_is_kept_whole() {
        val text = "y".repeat(NanoPolicy.MAX_WHOLE_TURN_CHARS)
        for (sys in listOf("", "s".repeat(10_000))) {
            val history = if (sys.isEmpty()) listOf(ChatMsg(Role.USER, text)) else listOf(ChatMsg(Role.SYSTEM, sys), ChatMsg(Role.USER, text))
            val prompt = LocalPrompt.nano(history, "", NanoPolicy.MAX_PROMPT_CHARS)
            assertTrue(prompt.contains("User: $text\nAssistant:"))
        }
    }
}
