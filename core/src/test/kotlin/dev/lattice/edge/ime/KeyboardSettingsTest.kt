package dev.lattice.edge.ime

import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keyboard's own settings (mockup artboard 1) and what a run does with them. */
class KeyboardSettingsTest {
    @Test fun the_defaults_are_the_drawn_ones() {
        val s = KeyboardSettings()
        assertEquals(KeyboardEngine.AUTO, s.engine)
        assertFalse(s.useOpenChatSettings)
        assertEquals(0.2, s.sampling.temperature, 0.0001)
        assertEquals(40, s.sampling.topK)
        assertEquals(0.90, s.sampling.topP, 0.0001)
        assertEquals(1.5, s.sampling.maxOutputMultiplier, 0.0001)
        assertEquals(128, s.sampling.maxOutputFloor)
        assertFalse(s.thinking)
        assertFalse(s.applyResultsRightAway)
        assertTrue(s.showProgress)
        assertEquals(DEFAULT_LANGUAGES, s.languages)
        assertEquals(7, s.languages.size)
        assertTrue(s.translateInstruction.contains("{language}"))
        assertTrue(s.translateInstruction.contains("Keep names, numbers and formatting."))
    }

    @Test fun auto_asks_for_gemma_then_gguf_and_never_nano() {
        assertEquals(ModelChoice.Auto, KeyboardSettings().modelChoice())
        assertEquals(ModelChoice.Local(EngineId.GEMMA), KeyboardSettings(engine = KeyboardEngine.GEMMA).modelChoice())
        assertEquals(ModelChoice.Local(EngineId.GGUF), KeyboardSettings(engine = KeyboardEngine.GGUF).modelChoice())
        val choices = KeyboardEngine.entries.map { KeyboardSettings(engine = it).modelChoice() }
        assertFalse(choices.any { (it as? ModelChoice.Local)?.engine == EngineId.NANO })
    }

    @Test fun the_keyboard_keeps_its_own_sampling_unless_the_switch_is_on() {
        val own = KeyboardSettings()
        val chat = GenerationOptions(temperature = 1.0, topK = 200, topP = 0.5)
        val kept = own.options(chat)
        assertEquals(0.2, kept?.temperature ?: 0.0, 0.0001)
        assertEquals(40, kept?.topK)
        val borrowed = own.copy(useOpenChatSettings = true).options(chat)
        assertEquals(1.0, borrowed?.temperature ?: 0.0, 0.0001)
    }

    @Test fun a_chip_the_user_never_edited_uses_its_built_in_defaults() {
        val s = KeyboardSettings()
        assertFalse(s.chip("Tighten").pageContext)
        assertFalse(s.chip("Polish").pageContext)
        assertTrue(s.chip("Deconstruct").pageContext)
        assertFalse(s.chip("Tighten").chatContext)
        assertEquals(ChipScope.SELECTION_OR_FIELD, s.chip("Tighten").scope)
        assertEquals(ContextPlacement.BEFORE_INSTRUCTION, s.chip("Tighten").placement)
        assertEquals(ResultMode.SHOW_DIFF, s.chip("Tighten").result)
    }

    @Test fun an_edited_chip_keeps_its_own_values() {
        val s = KeyboardSettings(chips = mapOf("Tighten" to ChipSettings(pageContext = true, chatContext = true, result = ResultMode.APPLY_NOW)))
        assertTrue(s.chip("Tighten").pageContext)
        assertTrue(s.chip("Tighten").chatContext)
        assertEquals(ResultMode.APPLY_NOW, s.chip("Tighten").result)
        assertFalse(s.chip("Polish").pageContext)
    }

    @Test fun a_saved_tone_line_wins_and_a_blank_one_adds_nothing() {
        val s = KeyboardSettings(toneLines = mapOf("FORMAL" to "Write like a legal notice.", "DIRECT" to ""))
        assertEquals("Write like a legal notice.", s.toneLine(Tone.FORMAL))
        assertNull(s.toneLine(Tone.DIRECT))
        assertNull(s.toneLine(Tone.NEUTRAL))
        assertEquals("Use a casual tone.", s.toneLine(Tone.CASUAL))
    }

    @Test fun a_hidden_tone_leaves_the_screen_but_keeps_its_line() {
        val s = KeyboardSettings(hiddenTones = setOf("PLAYFUL"))
        assertFalse(s.visibleTones().any { it == Tone.PLAYFUL })
        assertEquals(9, s.visibleTones().size)
        assertEquals("Use a playful tone.", s.toneLine(Tone.PLAYFUL))
    }

    @Test fun the_prompt_screen_defaults_are_the_drawn_ones() {
        val p = KeyboardSettings().prompt
        assertTrue(p.systemPrompt.contains("writing helper inside a phone keyboard"))
        assertTrue(p.includeField)
        assertFalse(p.pageContext)
        assertFalse(p.chatContext)
        assertFalse(p.useKeyboardDefaults)
        assertEquals(0.7, p.sampling.temperature, 0.0001)
        assertEquals(64, p.sampling.topK)
        assertEquals(0.95, p.sampling.topP, 0.0001)
        assertEquals(512, p.sampling.maxOutputFloor)
        assertFalse(p.thinking)
        assertEquals(PromptResultMode.PREVIEW, p.result)
    }

    @Test fun the_context_sizes_are_the_drawn_ones() {
        val s = KeyboardSettings()
        assertEquals(1_200, s.pageContextChars)
        assertEquals(4_000, s.chatContextChars)
    }

    @Test fun the_settings_survive_a_round_trip_through_the_store() {
        val s = KeyboardSettings(
            engine = KeyboardEngine.GGUF,
            useOpenChatSettings = true,
            sampling = KeyboardSampling(temperature = 0.4, topK = 80, topP = 0.8, maxOutputMultiplier = 2.0, maxOutputFloor = 256),
            thinking = true,
            pageContextChars = 2_400,
            chatContextChars = 3_000,
            applyResultsRightAway = true,
            showProgress = false,
            chips = mapOf("Polish" to ChipSettings(neverLonger = false, scope = ChipScope.WHOLE_FIELD, placement = ContextPlacement.AFTER_INSTRUCTION, result = ResultMode.COPY)),
            toneLines = mapOf("WARM" to "Sound warm."),
            hiddenTones = setOf("FORMAL"),
            languages = listOf("English", "Korean"),
            translateInstruction = "Translate into {language}.",
            prompt = PromptSettings(includeField = false, sampling = KeyboardSampling(temperature = 0.9, topK = 32, topP = 0.9, maxOutputFloor = 256), result = PromptResultMode.INSERT),
        )
        assertEquals(s, KeyboardSettings.decode(s.encode()))
        assertEquals(KeyboardSettings(), KeyboardSettings.decode(null))
        assertEquals(KeyboardSettings(), KeyboardSettings.decode("not json"))
    }
}
