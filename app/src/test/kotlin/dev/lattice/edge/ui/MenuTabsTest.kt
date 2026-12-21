package dev.lattice.edge.ui

import dev.lattice.edge.data.SessionEntity
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure logic behind the tabbed menus: Settings tabs and the Chat settings sheet. */
class MenuTabsTest {
    // Settings tabs

    @Test fun settings_tabs_are_privacy_models_voice_system_in_that_order() {
        assertEquals(listOf("Privacy", "Memory", "Models", "Voice", "System"), SettingsTab.entries.map { it.label })
        assertEquals(listOf("consent", "memory", "models", "voice", "system"), SettingsTab.entries.map { it.key })
    }

    @Test fun settings_tab_from_key_round_trips_every_tab() {
        SettingsTab.entries.forEach { assertEquals(it, SettingsTab.fromKey(it.key)) }
    }

    @Test fun settings_tab_from_an_unknown_or_missing_key_is_the_first_tab() {
        assertEquals(SettingsTab.CONSENT, SettingsTab.fromKey("limits"))
        assertEquals(SettingsTab.CONSENT, SettingsTab.fromKey(""))
        assertEquals(SettingsTab.CONSENT, SettingsTab.fromKey(null))
    }

    // Chat settings sheet

    private fun gen(chat: GenerationOptions?, defaults: GenerationOptions = GenerationOptions()) =
        ChatGenUi(chat, defaults, onSave = {})

    @Test fun chat_overlays_are_none_sessions_and_the_settings_sheet() {
        assertEquals(listOf("NONE", "SESSIONS", "DECK"), ChatOverlay.entries.map { it.name })
    }

    @Test fun thinking_is_off_only_when_the_chat_or_the_default_says_off() {
        assertFalse(gen(chat = null).thinkingOff())
        assertTrue(gen(chat = null, defaults = GenerationOptions(thinking = false)).thinkingOff())
        assertTrue(gen(chat = GenerationOptions(thinking = false)).thinkingOff())
        // The chat's own choice wins over the app default.
        assertFalse(gen(chat = GenerationOptions(thinking = true), defaults = GenerationOptions(thinking = false)).thinkingOff())
    }

    @Test fun thinking_toggle_flips_the_state_and_keeps_the_other_options() {
        assertEquals(GenerationOptions(thinking = false), gen(chat = null).thinkingToggled())
        assertEquals(
            GenerationOptions(temperature = 0.3, thinking = true),
            gen(chat = GenerationOptions(temperature = 0.3, thinking = false)).thinkingToggled(),
        )
        // Off by app default, no chat options yet: the tap turns thinking on for this chat only.
        assertEquals(
            GenerationOptions(thinking = true),
            gen(chat = null, defaults = GenerationOptions(thinking = false)).thinkingToggled(),
        )
    }

    @Test fun sampling_label_marks_a_chat_with_its_own_options() {
        assertEquals("Sampling", samplingLabel(chatHasOptions = false))
        assertEquals("Sampling (set)", samplingLabel(chatHasOptions = true))
    }

    @Test fun a_chat_without_its_own_rule_follows_the_app_default() {
        val defaults = FallbackUi(enabled = true, pin = EngineId.NANO, waitSeconds = 30)
        assertNull(ChatSessionsUi(defaults = defaults).override)
        val plain = ChatSessionsUi(SessionEntity(1, "Chat"), defaults = defaults)
        assertNull(plain.override)
        assertEquals(defaults, plain.effective())
    }

    @Test fun a_chat_with_its_own_rule_overrides_the_app_default() {
        val defaults = FallbackUi(enabled = true, pin = null, waitSeconds = 30)
        val own = ChatSessionsUi(SessionEntity(1, "Chat", fallbackEnabled = false, pin = "GEMMA"), defaults = defaults)
        // The wait was not set for this chat, so the default's wait is used.
        assertEquals(FallbackUi(enabled = false, pin = EngineId.GEMMA, waitSeconds = 30), own.override)
        assertEquals(own.override, own.effective())
    }

    @Test fun an_auto_or_unknown_pin_means_no_pin() {
        val auto = ChatSessionsUi(SessionEntity(1, "Chat", fallbackEnabled = true, pin = "AUTO", waitSeconds = 45))
        assertEquals(FallbackUi(enabled = true, pin = null, waitSeconds = 45), auto.override)
        val unknown = ChatSessionsUi(SessionEntity(1, "Chat", fallbackEnabled = true, pin = "NOT_AN_ENGINE"))
        assertNull(unknown.override?.pin)
    }
}
