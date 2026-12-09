package dev.lattice.edge.ui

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

    @Test fun answering_engine_is_second_in_order_after_a_fallback() {
        assertEquals(EngineId.OWUI, hubAnsweringEngine(decision, fellBack = false))
        assertEquals(EngineId.GEMMA, hubAnsweringEngine(decision, fellBack = true))
        assertNull(hubAnsweringEngine(null, fellBack = false))
    }

    @Test fun chat_node_carries_route_and_state_counts_carry_none() {
        val nodes = hubNodes(HubUi(sessions = 1, prompts = 12, memories = 0, decision = decision, fellBack = true))
        val chat = nodes.first { it.target == HubTarget.CHAT }
        assertEquals("1 session", chat.value)
        assertEquals(SignalRoute.LOCAL, chat.route)
        assertEquals(SignalKind.CAUTION, chat.signal)
        assertEquals("Chat, 1 session, on-device, caution", chat.spoken)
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
        assertEquals("0 of 2 ready", none.value)
        assertEquals(SignalKind.FAULT, none.signal)
        assertFalse(none.busy)
    }

    @Test fun keyboard_node_is_idle_until_enabled() {
        assertEquals(SignalRoute.IDLE, hubNodes(HubUi(keyboardEnabled = false)).first { it.target == HubTarget.KEYBOARD }.route)
        assertEquals("Enabled", hubNodes(HubUi(keyboardEnabled = true)).first { it.target == HubTarget.KEYBOARD }.value)
        assertEquals("Checking", hubNodes(HubUi()).first { it.target == HubTarget.KEYBOARD }.value)
    }
}
