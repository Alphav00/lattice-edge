package dev.lattice.edge.ui

import dev.lattice.edge.data.SessionEntity
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure logic behind the tabbed menus: Settings tabs, Status tabs and the Chat settings sheet. */
class MenuTabsTest {
    // Settings tabs

    @Test fun settings_tabs_are_privacy_models_voice_system_in_that_order() {
        assertEquals(listOf("Privacy", "Models", "Voice", "System"), SettingsTab.entries.map { it.label })
        assertEquals(listOf("consent", "models", "voice", "system"), SettingsTab.entries.map { it.key })
    }

    @Test fun settings_tab_from_key_round_trips_every_tab() {
        SettingsTab.entries.forEach { assertEquals(it, SettingsTab.fromKey(it.key)) }
    }

    @Test fun settings_tab_from_an_unknown_or_missing_key_is_the_first_tab() {
        assertEquals(SettingsTab.CONSENT, SettingsTab.fromKey("limits"))
        assertEquals(SettingsTab.CONSENT, SettingsTab.fromKey(""))
        assertEquals(SettingsTab.CONSENT, SettingsTab.fromKey(null))
    }

    // Status tabs

    private fun tile(section: StatusSection, state: String) =
        OverviewTile(section, "title", state, "detail", route = null, signal = null)

    private val tiles = listOf(
        tile(StatusSection.ENGINES, "On-device"),
        tile(StatusSection.VOICE, "Checking"),
        tile(StatusSection.NETWORK, "Offline"),
        tile(StatusSection.ROUTE, "None yet"),
    )

    @Test fun status_tab_keys_are_unique() {
        assertEquals(StatusTab.entries.size, StatusTab.entries.map { it.key }.toSet().size)
    }

    @Test fun status_tabs_leave_voice_out_without_a_voice_backend() {
        assertEquals(StatusTab.entries.toList(), StatusTab.offered(hasVoice = true))
        assertEquals(
            listOf(StatusTab.ENGINES, StatusTab.NETWORK, StatusTab.ROUTE, StatusTab.COMPANION, StatusTab.DEBUG),
            StatusTab.offered(hasVoice = false),
        )
    }

    @Test fun status_tab_resolve_opens_the_saved_tab_when_it_is_offered() {
        StatusTab.entries.forEach { assertEquals(it, StatusTab.resolve(it.key, hasVoice = true)) }
        assertEquals(StatusTab.DEBUG, StatusTab.resolve("debug", hasVoice = false))
    }

    @Test fun status_tab_resolve_falls_back_to_engines() {
        // The Voice tab was open and the voice backend went away: no empty pane, Engines shows.
        assertEquals(StatusTab.ENGINES, StatusTab.resolve("voice", hasVoice = false))
        assertEquals(StatusTab.ENGINES, StatusTab.resolve("tiles", hasVoice = true))
        assertEquals(StatusTab.ENGINES, StatusTab.resolve(null, hasVoice = true))
    }

    @Test fun status_badge_is_the_state_word_of_the_matching_overview() {
        assertEquals("On-device", StatusTab.ENGINES.badge(tiles, hasVoice = true))
        assertEquals("Checking", StatusTab.VOICE.badge(tiles, hasVoice = true))
        assertEquals("Offline", StatusTab.NETWORK.badge(tiles, hasVoice = true))
        assertEquals("None yet", StatusTab.ROUTE.badge(tiles, hasVoice = true))
    }

    @Test fun status_badge_reads_the_real_overviews() {
        val real = listOf(networkOverview(online = true), lastRouteOverview(null) { "" })
        assertEquals("Online", StatusTab.NETWORK.badge(real, hasVoice = false))
        assertEquals("None yet", StatusTab.ROUTE.badge(real, hasVoice = false))
    }

    @Test fun status_badge_is_absent_for_tabs_without_an_overview() {
        assertNull(StatusTab.COMPANION.badge(tiles, hasVoice = true))
        assertNull(StatusTab.DEBUG.badge(tiles, hasVoice = true))
    }

    @Test fun status_badge_is_absent_for_voice_without_a_backend_and_for_a_missing_overview() {
        assertNull(StatusTab.VOICE.badge(tiles, hasVoice = false))
        assertNull(StatusTab.ENGINES.badge(emptyList(), hasVoice = true))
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
