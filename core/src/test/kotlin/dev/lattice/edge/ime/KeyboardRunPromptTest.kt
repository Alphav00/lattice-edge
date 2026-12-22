package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S2: what a keyboard run sends now that the prompt goes through [KeyboardPrompt] and [KeyboardSettings].
 *
 * Two things are locked here: the user's text always goes fenced, and a run reads the page or the open
 * chat only when its chip asks for it.
 */
class KeyboardRunPromptTest {
    private val text = "hey so i just wanted to say that i think we should maybe move the call to friday"

    private fun tighten() = PromptBuilder.Spec(refine = RefineAction.TIGHTEN)
    private fun polish() = PromptBuilder.Spec(refine = RefineAction.POLISH)
    private fun deconstruct() = PromptBuilder.Spec(refine = RefineAction.DECONSTRUCT)
    private fun macro(m: Macro) = PromptBuilder.Spec(macros = setOf(m))
    private fun saved(body: String) = PromptBuilder.Spec(savedBody = body)

    private fun session() = RefineSession(RefineBufferPort(text), Router(mapOf(EngineId.GEMMA to NoEngine), { true }, emptyList()))

    private fun run(spec: PromptBuilder.Spec, keyboard: KeyboardSettings = KeyboardSettings(), context: String? = null) =
        RefineRun(spec, ImeAction.Refine(RefineAction.TIGHTEN), "com.test.app", keyboard, context)

    private fun systemOf(req: dev.lattice.edge.router.RouteRequest) =
        req.history.first { it.role == Role.SYSTEM }.content

    private fun userOf(req: dev.lattice.edge.router.RouteRequest) =
        req.history.last { it.role == Role.USER }.content

    // ---- which chip a run acts as ----

    @Test fun the_three_chips_are_named_and_everything_else_is_not_a_chip() {
        assertEquals("Tighten", KeyboardPrompt.chipName(tighten()))
        assertEquals("Polish", KeyboardPrompt.chipName(polish()))
        assertEquals("Deconstruct", KeyboardPrompt.chipName(deconstruct()))
        // The Deconstruct chip is an alias of the DECONSTRUCT macro (spec 3.1).
        assertEquals("Deconstruct", KeyboardPrompt.chipName(macro(Macro.DECONSTRUCT)))
        assertNull(KeyboardPrompt.chipName(macro(Macro.AUDIT)))
        assertNull(KeyboardPrompt.chipName(PromptBuilder.Spec(tone = Tone.FORMAL)))
        assertNull(KeyboardPrompt.chipName(PromptBuilder.Spec(translateTo = "Spanish")))
        assertNull(KeyboardPrompt.chipName(saved("You are a sharp editor. {{text}}")))
    }

    // ---- what a run may read ----

    @Test fun tighten_and_polish_read_neither_the_page_nor_the_chat() {
        val k = KeyboardSettings()
        assertFalse(KeyboardPrompt.readsPage(tighten(), k))
        assertFalse(KeyboardPrompt.readsChat(tighten(), k))
        assertFalse(KeyboardPrompt.readsPage(polish(), k))
        assertFalse(KeyboardPrompt.readsChat(polish(), k))
    }

    @Test fun deconstruct_reads_the_page_and_not_the_chat() {
        val k = KeyboardSettings()
        assertTrue(KeyboardPrompt.readsPage(deconstruct(), k))
        assertFalse(KeyboardPrompt.readsChat(deconstruct(), k))
        assertTrue(KeyboardPrompt.readsPage(macro(Macro.DECONSTRUCT), k))
    }

    @Test fun a_run_with_no_chip_reads_nothing() {
        val k = KeyboardSettings()
        listOf(
            macro(Macro.AUDIT),
            PromptBuilder.Spec(tone = Tone.FORMAL),
            PromptBuilder.Spec(translateTo = "Spanish"),
            saved("Explain this simply. {{text}}"),
        ).forEach { spec ->
            assertFalse(KeyboardPrompt.readsPage(spec, k))
            assertFalse(KeyboardPrompt.readsChat(spec, k))
        }
    }

    @Test fun a_saved_chip_setting_wins_over_the_built_in_default() {
        val k = KeyboardSettings(chips = mapOf("Tighten" to ChipSettings(pageContext = true, chatContext = true)))
        assertTrue(KeyboardPrompt.readsPage(tighten(), k))
        assertTrue(KeyboardPrompt.readsChat(tighten(), k))
        // The other chips keep their own defaults.
        assertFalse(KeyboardPrompt.readsPage(polish(), k))
    }

    // ---- the text is fenced ----

    @Test fun the_text_goes_fenced_for_a_chip_run() {
        assertEquals("<text>\n$text\n</text>", KeyboardPrompt.user(tighten(), text))
    }

    @Test fun a_saved_prompt_keeps_its_own_instruction_and_text_shape() {
        val body = "You are a sharp editor. {{text}}"
        val u = KeyboardPrompt.user(saved(body), text)
        assertTrue(u.startsWith("INSTRUCTION:"))
        assertTrue(u.contains("[TEXT]"))
        assertTrue(u.contains(text))
        // The saved shape already carries the text in its own section: no second fence around it.
        assertFalse(u.startsWith(KeyboardPrompt.TEXT_OPEN))
    }

    // ---- the context goes where the chip says ----

    @Test fun a_run_that_reads_nothing_sends_the_instruction_alone() {
        val s = KeyboardPrompt.system(tighten(), KeyboardSettings(), null)
        assertEquals(PromptBuilder.system(tighten()), s)
        assertFalse(s.contains(KeyboardPrompt.CONTEXT_HEADING))
    }

    @Test fun the_context_is_headed_as_data_and_placed_before_the_instruction_by_default() {
        val s = KeyboardPrompt.system(tighten(), KeyboardSettings(), "the page says hello")
        assertTrue(s.startsWith(KeyboardPrompt.CONTEXT_HEADING))
        assertTrue(s.contains("the page says hello"))
        assertTrue(s.endsWith(PromptBuilder.system(tighten())))
    }

    @Test fun a_chip_can_put_the_context_after_the_instruction() {
        val k = KeyboardSettings(chips = mapOf("Tighten" to ChipSettings(placement = ContextPlacement.AFTER_INSTRUCTION)))
        val s = KeyboardPrompt.system(tighten(), k, "the page says hello")
        assertTrue(s.startsWith(PromptBuilder.system(tighten())))
        assertTrue(s.contains(KeyboardPrompt.CONTEXT_HEADING))
    }

    @Test fun a_blank_context_is_no_context() {
        assertEquals(PromptBuilder.system(tighten()), KeyboardPrompt.system(tighten(), KeyboardSettings(), "   "))
    }

    // ---- the request a session builds ----

    @Test fun a_run_without_context_sends_fenced_text_and_the_instruction_alone() {
        val req = session().request(run(tighten()), text)
        assertEquals(listOf(Role.SYSTEM, Role.USER), req.history.map { it.role })
        assertEquals(KeyboardPrompt.user(tighten(), text), userOf(req))
        assertEquals(PromptBuilder.system(tighten()), systemOf(req))
        // The text is no longer attached as a screen block: it is in the prompt.
        assertNull(req.screen)
        assertTrue(req.private)
    }

    @Test fun a_run_with_context_sends_it_where_the_chip_says() {
        val req = session().request(run(tighten(), context = "the page says hello"), text)
        val system = systemOf(req)
        assertTrue(system.startsWith(KeyboardPrompt.CONTEXT_HEADING))
        assertTrue(system.endsWith(PromptBuilder.system(tighten())))
    }

    @Test fun the_keyboard_settings_pick_the_engine_and_never_nano() {
        val s = session()
        assertEquals(ModelChoice.Local(EngineId.GEMMA), s.request(run(tighten(), KeyboardSettings(engine = KeyboardEngine.GEMMA)), text).choice)
        assertEquals(ModelChoice.Local(EngineId.GGUF), s.request(run(tighten(), KeyboardSettings(engine = KeyboardEngine.GGUF)), text).choice)
        // Auto is the default and stays the on-device chain.
        assertEquals(ModelChoice.Auto, s.request(run(tighten()), text).choice)
    }

    private object NoEngine : ChatEngine {
        override val id = EngineId.GEMMA
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flowOf(ChatEvent.Done)
    }
}
