package dev.lattice.edge.ui

import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.theme.SignalKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubOverviewTest {
    private val decision = RouteDecision(listOf(EngineId.OWUI, EngineId.GEMMA), "cloud first", needsTools = false, atMillis = 1_000)

    @Test fun route_word_follows_private_mode_then_route_mode() {
        assertEquals("Private, on-device only", hubRouteWord(RouteMode.REMOTE, privateMode = true))
        assertEquals("Cloud first", hubRouteWord(RouteMode.REMOTE, privateMode = false))
        assertEquals("On-device only", hubRouteWord(RouteMode.LOCAL, privateMode = false))
        assertEquals("On-device first", hubRouteWord(RouteMode.AUTO, privateMode = false))
        assertEquals(SignalRoute.REMOTE, hubRouteShape(RouteMode.REMOTE, privateMode = false))
        assertEquals(SignalRoute.LOCAL, hubRouteShape(RouteMode.REMOTE, privateMode = true))
    }

    @Test fun outcome_reads_only_events_after_the_decision() {
        val before = DebugEvent(500, "fallback")
        val after = DebugEvent(1_500, "fallback")
        assertEquals(false to false, hubOutcome(decision, listOf(before)))
        assertEquals(true to false, hubOutcome(decision, listOf(before, after)))
        assertEquals(true to true, hubOutcome(decision, listOf(after, DebugEvent(1_600, "error"))))
        assertEquals(false to false, hubOutcome(null, listOf(after)))
    }

    @Test fun outcome_ignores_another_surface_turn_and_foreign_engines() {
        val ours = DebugEvent(1_000, "route", "OWUI")
        val next = DebugEvent(3_000, "route", "GEMMA")
        val imeError = DebugEvent(3_500, "error", "GEMMA")
        assertEquals(false to false, hubOutcome(decision, listOf(ours, next, imeError)))
        // A bare chat-turn error (no engine) inside our turn counts; a Nano event never does (not in the order).
        assertEquals(false to true, hubOutcome(decision, listOf(ours, DebugEvent(1_200, "error", null, detail = "chat turn failed"), next)))
        assertEquals(false to false, hubOutcome(decision, listOf(ours, DebugEvent(1_200, "fallback", "NANO"))))
    }

    @Test fun numbers_group_thousands() {
        assertTrue(hubNumber(1234), hubNumber(1234).length >= 5)
        assertEquals(hubNumber(1234) + " entries", hubNodes(HubUi(memories = 1234)).first { it.target == HubTarget.MEMORY }.value)
    }

    @Test fun failed_reply_keeps_the_route_and_adds_the_fault_mark() {
        val chat = hubNodes(HubUi(sessions = 2, decision = decision, failed = true)).first { it.target == HubTarget.CHAT }
        assertEquals("2 chats", chat.value)
        assertEquals("2 chats, OWUI", chat.spokenValue)
        assertEquals(SignalRoute.REMOTE, chat.route)
        assertEquals(SignalKind.FAULT, chat.signal)
    }

    @Test fun aero_theme_round_trips_through_storage() {
        assertEquals(ThemeMode.AERO_2000, ThemeMode.fromStored("AERO_2000"))
        assertEquals(ThemeMode.AERO_2000, ThemeMode.AERO_2000.canonical())
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStored("nonsense"))
    }

    @Test fun hellscape_theme_round_trips_through_storage() {
        assertEquals(ThemeMode.HELLSCAPE, ThemeMode.fromStored("HELLSCAPE"))
        assertEquals(ThemeMode.HELLSCAPE, ThemeMode.HELLSCAPE.canonical())
        assertFalse(ThemeMode.HELLSCAPE == ThemeMode.SYSTEM)
    }

    @Test fun answering_engine_is_second_in_order_after_a_fallback() {
        assertEquals(EngineId.OWUI, hubAnsweringEngine(decision, fellBack = false))
        assertEquals(EngineId.GEMMA, hubAnsweringEngine(decision, fellBack = true))
        assertNull(hubAnsweringEngine(null, fellBack = false))
    }

    @Test fun chat_node_carries_route_and_state_counts_carry_none() {
        val nodes = hubNodes(HubUi(sessions = 1, prompts = 12, memories = 0, decision = decision, fellBack = true))
        val chat = nodes.first { it.target == HubTarget.CHAT }
        assertEquals("1 chat", chat.value)
        assertEquals(SignalRoute.LOCAL, chat.route)
        assertEquals(SignalKind.CAUTION, chat.signal)
        assertEquals("Chat, 1 chat, LiteRT-LM, on-device, caution", chat.spoken)
        val prompts = nodes.first { it.target == HubTarget.PROMPTS }
        assertEquals("12 saved", prompts.value)
        assertNull(prompts.route)
        assertEquals("0 entries", nodes.first { it.target == HubTarget.MEMORY }.value)
    }

    @Test fun status_node_probing_then_fault_when_nothing_is_ready() {
        val probing = hubNodes(HubUi()).first { it.target == HubTarget.STATUS }
        assertEquals("Probing", probing.value)
        assertTrue(probing.busy)
        assertEquals(SignalRoute.IDLE, probing.route)
        val none = hubNodes(HubUi(engines = mapOf(EngineId.GEMMA to false, EngineId.OWUI to false))).first { it.target == HubTarget.STATUS }
        assertEquals("0/2 ready", none.value)
        assertTrue(none.spoken.startsWith("Status, 0 of 2 ready"))
        assertEquals(SignalKind.FAULT, none.signal)
        assertFalse(none.busy)
    }

    @Test fun status_node_names_every_offline_engine_on_its_own_line() {
        val one = hubNodes(HubUi(engines = mapOf(EngineId.NANO to false, EngineId.GEMMA to true))).first { it.target == HubTarget.STATUS }
        assertEquals("1/2 ready", one.value)
        assertTrue(one.spoken.startsWith("Status, 1 of 2 ready, Nano off"))
        val two = hubNodes(
            HubUi(engines = mapOf(EngineId.OWUI to false, EngineId.NANO to true, EngineId.GEMMA to true, EngineId.GGUF to false)),
        ).first { it.target == HubTarget.STATUS }
        // Engine order, not map order; short names so two fit the tile's second line.
        assertEquals("2/4 ready", two.value)
        // The tile's short count is read in full.
        assertTrue(two.spoken.startsWith("Status, 2 of 4 ready, GGUF, OWUI off"))
    }

    @Test fun keyboard_node_is_idle_until_enabled() {
        assertEquals(SignalRoute.IDLE, hubNodes(HubUi(keyboardEnabled = false)).first { it.target == HubTarget.KEYBOARD }.route)
        assertEquals("Enabled", hubNodes(HubUi(keyboardEnabled = true)).first { it.target == HubTarget.KEYBOARD }.value)
        assertEquals("Checking", hubNodes(HubUi()).first { it.target == HubTarget.KEYBOARD }.value)
    }
}
