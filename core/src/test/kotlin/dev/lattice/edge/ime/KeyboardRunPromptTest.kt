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

    // ---- PromptSettings & applyResultsRightAway ----

    @Test fun prompt_runs_match_saved_prompts_and_macros_with_prompt_config() {
        assertFalse(KeyboardPrompt.isPromptRun(tighten()))
        assertFalse(KeyboardPrompt.isPromptRun(polish()))
        assertFalse(KeyboardPrompt.isPromptRun(deconstruct()))
        assertFalse(KeyboardPrompt.isPromptRun(macro(Macro.DECONSTRUCT)))
        assertFalse(KeyboardPrompt.isPromptRun(PromptBuilder.Spec(translateTo = "Spanish")))
        assertFalse(KeyboardPrompt.isPromptRun(macro(Macro.AUDIT)))
        assertFalse(KeyboardPrompt.isPromptRun(PromptBuilder.Spec(tone = Tone.FORMAL)))
        assertFalse(KeyboardPrompt.isPromptRun(PromptBuilder.Spec(length = Length.SHORTER)))
        assertFalse(KeyboardPrompt.isPromptRun(PromptBuilder.Spec(custom = listOf(CustomMacro("c1", "Custom", "Do x.", 0)))))
        // Macro or custom-macro runs carrying a saved prompt body qualify for PromptSettings (unless a chip/override wins).
        assertTrue(KeyboardPrompt.isPromptRun(PromptBuilder.Spec(savedBody = "Summarize. {{text}}", macros = setOf(Macro.AUDIT))))
        assertTrue(KeyboardPrompt.isPromptRun(PromptBuilder.Spec(savedBody = "Summarize. {{text}}", custom = listOf(CustomMacro("c1", "Custom", "Do x.", 0)))))
        assertFalse(KeyboardPrompt.isPromptRun(PromptBuilder.Spec(savedBody = "Summarize. {{text}}", macros = setOf(Macro.DECONSTRUCT))))
        assertTrue(KeyboardPrompt.isPromptRun(saved("Summarize this. {{text}}")))
    }

    @Test fun prompt_context_toggles_apply_to_prompt_runs_only() {
        val k = KeyboardSettings(prompt = PromptSettings(pageContext = true, chatContext = true))
        assertTrue(KeyboardPrompt.readsPage(saved("Explain. {{text}}"), k))
        assertTrue(KeyboardPrompt.readsChat(saved("Explain. {{text}}"), k))
        // Non-saved runs (chips, macros, tone, translate) ignore PromptSettings context toggles.
        assertFalse(KeyboardPrompt.readsPage(macro(Macro.AUDIT), k))
        assertFalse(KeyboardPrompt.readsChat(macro(Macro.AUDIT), k))
        assertFalse(KeyboardPrompt.readsPage(tighten(), k))
        assertFalse(KeyboardPrompt.readsChat(tighten(), k))
        assertFalse(KeyboardPrompt.readsPage(PromptBuilder.Spec(translateTo = "Spanish"), k))
        assertFalse(KeyboardPrompt.readsChat(PromptBuilder.Spec(translateTo = "Spanish"), k))
    }

    @Test fun prompt_include_field_false_omits_field_lens_and_placeholder_without_empty_user() {
        val k = KeyboardSettings(prompt = PromptSettings(includeField = false))
        val savedReq = session().request(run(saved("Explain this. {{text}}"), k), text)
        assertEquals("INSTRUCTION:\nExplain this.", userOf(savedReq))
        assertFalse(userOf(savedReq).contains(text))
        assertFalse(userOf(savedReq).contains(PromptBuilder.TEXT_MARK))
        assertFalse(systemOf(savedReq).contains(PromptBuilder.LENS))
        assertFalse(systemOf(savedReq).contains(PromptBuilder.NO_NEW_FACTS))

        // Non-saved specs never produce an empty USER message even if includeField=false is passed directly.
        assertEquals("<text>\n$text\n</text>", KeyboardPrompt.user(macro(Macro.AUDIT), text, includeField = false))
        assertEquals(text, PromptBuilder.user(macro(Macro.AUDIT), text, includeField = false))
        val macroReq = session().request(run(macro(Macro.AUDIT), k), text)
        assertEquals("<text>\n$text\n</text>", userOf(macroReq))
        val chipReq = session().request(run(tighten(), k), text)
        assertEquals("<text>\n$text\n</text>", userOf(chipReq))
    }

    @Test fun prompt_system_uses_default_or_custom_prompt_system_for_prompt_runs() {
        val defaultSaved = session().request(run(saved("Explain. {{text}}")), text)
        assertTrue(systemOf(defaultSaved).startsWith(DEFAULT_PROMPT_SYSTEM))
        assertTrue(systemOf(defaultSaved).contains(PromptBuilder.LENS))
        val customSystem = "Answer in one short bullet."
        val k = KeyboardSettings(prompt = PromptSettings(systemPrompt = customSystem))
        val customSaved = session().request(run(saved("Explain. {{text}}"), k), text)
        assertTrue(systemOf(customSaved).startsWith(customSystem))
        // Chip, tone, and macro runs keep PromptBuilder.HEADER.
        assertTrue(systemOf(session().request(run(tighten(), k), text)).startsWith(PromptBuilder.HEADER))
        assertTrue(systemOf(session().request(run(macro(Macro.AUDIT), k), text)).startsWith(PromptBuilder.HEADER))
        assertTrue(systemOf(session().request(run(PromptBuilder.Spec(tone = Tone.FORMAL), k), text)).startsWith(PromptBuilder.HEADER))
    }

    @Test fun prompt_sampling_and_thinking_respect_use_keyboard_defaults() {
        val own = KeyboardSampling(temperature = 0.85, topK = 50, topP = 0.92, maxOutputMultiplier = 1.0, maxOutputFloor = 384)
        val kOwn = KeyboardSettings(
            sampling = KeyboardSampling(temperature = 0.2, topK = 40, topP = 0.9, maxOutputMultiplier = 1.5, maxOutputFloor = 128),
            thinking = false,
            prompt = PromptSettings(useKeyboardDefaults = false, sampling = own, thinking = true),
        )
        val ownReq = session().request(run(saved("Explain. {{text}}"), kOwn), text)
        val ownOpts = requireNotNull(ownReq.options)
        assertEquals(0.85, requireNotNull(ownOpts.temperature), 0.0001)
        assertEquals(50, ownOpts.topK)
        assertEquals(0.92, requireNotNull(ownOpts.topP), 0.0001)
        assertEquals(true, ownReq.thinking)
        assertEquals(own.toOptions(), KeyboardPrompt.options(saved("Explain. {{text}}"), kOwn))

        val kShared = kOwn.copy(prompt = kOwn.prompt.copy(useKeyboardDefaults = true))
        val sharedReq = session().request(run(saved("Explain. {{text}}"), kShared), text)
        val sharedOpts = requireNotNull(sharedReq.options)
        assertEquals(0.2, requireNotNull(sharedOpts.temperature), 0.0001)
        assertEquals(40, sharedOpts.topK)
        assertEquals(0.9, requireNotNull(sharedOpts.topP), 0.0001)
        assertEquals(false, sharedReq.thinking)
        assertEquals(kShared.options(null), KeyboardPrompt.options(saved("Explain. {{text}}"), kShared))
    }

    @Test fun macro_with_prompt_config_applies_prompt_settings_while_plain_macro_stays_unchanged() {
        val own = KeyboardSampling(temperature = 0.8, topK = 48, topP = 0.93, maxOutputMultiplier = 1.0, maxOutputFloor = 384)
        val customSystem = "Use terse audit bullets."
        val k = KeyboardSettings(
            sampling = KeyboardSampling(temperature = 0.2, topK = 40, topP = 0.9, maxOutputMultiplier = 1.5, maxOutputFloor = 128),
            thinking = false,
            prompt = PromptSettings(
                systemPrompt = customSystem,
                useKeyboardDefaults = false,
                sampling = own,
                thinking = true,
            ),
        )

        // (a) Macro run carrying prompt configuration applies system, sampling, and thinking settings.
        val macroWithPrompt = PromptBuilder.Spec(savedBody = "Audit this. {{text}}", macros = setOf(Macro.AUDIT))
        val macroPromptReq = session().request(run(macroWithPrompt, k), text)
        assertTrue(systemOf(macroPromptReq).startsWith(customSystem))
        val macroPromptOpts = requireNotNull(macroPromptReq.options)
        assertEquals(0.8, requireNotNull(macroPromptOpts.temperature), 0.0001)
        assertEquals(48, macroPromptOpts.topK)
        assertEquals(0.93, requireNotNull(macroPromptOpts.topP), 0.0001)
        assertEquals(true, macroPromptReq.thinking)
        assertEquals(own.toOptions(), KeyboardPrompt.options(macroWithPrompt, k))
        // PromptSettings also flow through includeField, page/chat reads, and result mode for a macro carrying a saved prompt body.
        assertTrue(KeyboardPrompt.includesField(macroWithPrompt, k))
        assertFalse(KeyboardPrompt.readsPage(macroWithPrompt, k))
        assertFalse(KeyboardPrompt.readsChat(macroWithPrompt, k))
        assertEquals(PromptResultMode.PREVIEW, KeyboardPrompt.resultMode(macroWithPrompt, k))

        // (b) Plain macro without prompt configuration stays on keyboard defaults and PromptBuilder.HEADER.
        val plainMacro = macro(Macro.AUDIT)
        val plainMacroReq = session().request(run(plainMacro, k), text)
        assertTrue(systemOf(plainMacroReq).startsWith(PromptBuilder.HEADER))
        val plainMacroOpts = requireNotNull(plainMacroReq.options)
        assertEquals(0.2, requireNotNull(plainMacroOpts.temperature), 0.0001)
        assertEquals(40, plainMacroOpts.topK)
        assertEquals(0.9, requireNotNull(plainMacroOpts.topP), 0.0001)
        assertEquals(false, plainMacroReq.thinking)
        assertEquals(k.options(null), KeyboardPrompt.options(plainMacro, k))

        // (c) Direct prompt run remains unchanged (applies system, sampling, and thinking settings).
        val directPrompt = saved("Explain. {{text}}")
        val directReq = session().request(run(directPrompt, k), text)
        assertTrue(systemOf(directReq).startsWith(customSystem))
        assertEquals(own.toOptions(), directReq.options)
        assertEquals(true, directReq.thinking)
    }

    @Test fun auto_apply_follows_prompt_result_mode_for_prompt_runs_and_global_toggle_otherwise() {
        val kPreview = KeyboardSettings(applyResultsRightAway = true, prompt = PromptSettings(result = PromptResultMode.PREVIEW))
        assertFalse(KeyboardPrompt.shouldAutoApply(saved("Explain. {{text}}"), kPreview))
        assertEquals(PromptResultMode.PREVIEW, KeyboardPrompt.resultMode(saved("Explain. {{text}}"), kPreview))
        assertTrue(KeyboardPrompt.shouldAutoApply(tighten(), kPreview))
        assertTrue(KeyboardPrompt.shouldAutoApply(macro(Macro.AUDIT), kPreview))
        assertNull(KeyboardPrompt.resultMode(tighten(), kPreview))

        val kInsert = KeyboardSettings(applyResultsRightAway = false, prompt = PromptSettings(result = PromptResultMode.INSERT))
        assertTrue(KeyboardPrompt.shouldAutoApply(saved("Explain. {{text}}"), kInsert))
        assertEquals(PromptResultMode.INSERT, KeyboardPrompt.resultMode(saved("Explain. {{text}}"), kInsert))
        assertFalse(KeyboardPrompt.shouldAutoApply(tighten(), kInsert))

        val kReplace = KeyboardSettings(applyResultsRightAway = false, prompt = PromptSettings(result = PromptResultMode.REPLACE))
        assertTrue(KeyboardPrompt.shouldAutoApply(saved("Explain. {{text}}"), kReplace))
        assertEquals(PromptResultMode.REPLACE, KeyboardPrompt.resultMode(saved("Explain. {{text}}"), kReplace))
        assertFalse(KeyboardPrompt.shouldAutoApply(macro(Macro.AUDIT), kReplace))
        assertFalse(KeyboardPrompt.shouldAutoApply(PromptBuilder.Spec(translateTo = "Spanish"), kReplace))
    }

    @Test fun prompt_include_field_false_handles_placeholder_only_and_blank_lines() {
        assertEquals("", PromptBuilder.user(saved("{{text}}"), text, includeField = false))
        assertEquals("", PromptBuilder.user(saved("   {{text}}   "), text, includeField = false))
        assertEquals(
            "INSTRUCTION:\nFirst line.\n\nSecond line.",
            PromptBuilder.user(saved("First line.\n\n\n{{text}}\n\n\nSecond line."), text, includeField = false),
        )
    }

    @Test fun prompt_saved_run_rewrite_cap_is_null_even_when_include_field_false() {
        val longField = "word ".repeat(400).trim()
        val k = KeyboardSettings(
            sampling = KeyboardSampling(maxOutputMultiplier = 1.5, maxOutputFloor = 64),
            prompt = PromptSettings(includeField = false, useKeyboardDefaults = true),
        )
        val spec = saved("Reply ok. {{text}}")
        val sentPayload = KeyboardPrompt.user(spec, longField, includeField = false)
        // Saved prompts are non-rewrite actions so RewriteCap.forRun intentionally returns null (uncapped).
        val expectedCap = RewriteCap.forRun(spec, sentPayload, multiplier = 1.5, floor = 64)
        val fieldCap = RewriteCap.forRun(spec, longField, multiplier = 1.5, floor = 64)
        val req = RefineSession(RefineBufferPort(longField), Router(mapOf(EngineId.GEMMA to NoEngine), { true }, emptyList()))
            .request(run(spec, k), longField)
        assertEquals("INSTRUCTION:\nReply ok.", sentPayload)
        assertNull(expectedCap)
        assertNull(fieldCap)
        assertEquals(expectedCap, req.maxTokens)
    }

    private object NoEngine : ChatEngine {
        override val id = EngineId.GEMMA
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flowOf(ChatEvent.Done)
    }
}
