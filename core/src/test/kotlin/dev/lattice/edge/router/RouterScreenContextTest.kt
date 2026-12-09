package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.screen.ScreenContext
import dev.lattice.edge.screen.ScreenNode
import dev.lattice.edge.screen.ScreenSnapshot
import dev.lattice.edge.screen.ScreenSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterScreenContextTest {
    private class Fake(override val id: EngineId, val fail: Boolean = false) : ChatEngine {
        var calls = 0
        var history: List<ChatMsg> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++; this@Fake.history = history
            if (fail) emit(ChatEvent.Error("boom")) else { emit(ChatEvent.Token("ok")); emit(ChatEvent.Done) }
        }
    }

    private val snap = ScreenSnapshot(
        ScreenSource.ACCESSIBILITY, "com.android.chrome", "Chrome", null,
        listOf(ScreenNode("Headline"), ScreenNode("Body " + "x".repeat(3000))),
    )
    private fun blocks(cloud: Boolean) = ScreenContext.blocks(snap, cloud)
    private val q = listOf(ChatMsg(Role.SYSTEM, "sys"), ChatMsg(Role.USER, "summarise this screen"))

    private class Rig(
        val nano: Fake = Fake(EngineId.NANO), val gemma: Fake = Fake(EngineId.GEMMA), val owui: Fake = Fake(EngineId.OWUI),
        online: Boolean = true,
    ) {
        val router = Router(listOf(nano, gemma, owui).associateBy { it.id }, { online }, emptyList())
    }

    @Test fun denied_screen_keeps_owui_out_of_the_order() = runTest {
        val d = Rig().router.decide(RouteRequest(q, screen = blocks(false)))
        assertFalse(EngineId.OWUI in d.order)
        assertEquals("screen context: on-device only", d.reason)
    }

    @Test fun private_plus_screen_keeps_owui_out() = runTest {
        val d = Rig().router.decide(RouteRequest(q, private = true, screen = blocks(true)))
        assertFalse(EngineId.OWUI in d.order)
    }

    @Test fun denied_screen_beats_remote_mode_and_a_remote_model() = runTest {
        val r = Rig().router
        val a = r.decide(RouteRequest(q, mode = RouteMode.REMOTE, screen = blocks(false)))
        val b = r.decide(RouteRequest(q, choice = ModelChoice.Remote("big"), screen = blocks(false)))
        assertFalse(EngineId.OWUI in a.order); assertFalse(EngineId.OWUI in b.order)
        assertTrue(a.order.isNotEmpty() && b.order.isNotEmpty())
    }

    @Test fun a_pin_to_owui_is_ignored() = runTest {
        val d = Rig().router.decide(RouteRequest(q, screen = blocks(false), fallback = FallbackPolicy(pin = EngineId.OWUI)))
        assertFalse(EngineId.OWUI in d.order)
        assertTrue(d.reason.contains("pin OWUI ignored"))
    }

    @Test fun a_failing_local_engine_never_hands_the_screen_to_owui() = runTest {
        val rig = Rig(nano = Fake(EngineId.NANO, fail = true), gemma = Fake(EngineId.GEMMA, fail = true))
        val events = rig.router.run(RouteRequest(q, screen = blocks(false))).toList()
        assertEquals(0, rig.owui.calls)
        assertTrue(events.any { it is RouterEvent.Event && it.event is ChatEvent.Error })
    }

    @Test fun no_local_engine_ready_does_not_fall_to_owui_for_a_denied_screen() = runTest {
        val rig = object {
            val owui = Fake(EngineId.OWUI)
            val router = Router(mapOf(EngineId.OWUI to owui), { true }, emptyList())
        }
        val d = rig.router.decide(RouteRequest(q, screen = blocks(false)))
        assertTrue(d.order.isEmpty())
        rig.router.run(RouteRequest(q, screen = blocks(false))).toList()
        assertEquals(0, rig.owui.calls)
    }

    @Test fun run_never_calls_owui_even_if_forced_into_the_order() = runTest {
        // A pin to OWUI with a denied screen: still never streamed.
        val rig = Rig()
        rig.router.run(RouteRequest(q, mode = RouteMode.REMOTE, screen = blocks(false), fallback = FallbackPolicy(pin = EngineId.OWUI))).toList()
        assertEquals(0, rig.owui.calls)
        assertEquals(1, rig.nano.calls + rig.gemma.calls)
    }

    @Test fun allowed_screen_sends_each_engine_its_own_block() = runTest {
        val b = blocks(true)
        val nano = Rig().also { it.router.run(RouteRequest(q, screen = b)).toList() }
        assertEquals(b.nano.text, nano.nano.history.single { it.screen }.content)

        val gemma = Rig(nano = Fake(EngineId.NANO, fail = true)).also { it.router.run(RouteRequest(q, screen = b)).toList() }
        assertEquals(b.local.text, gemma.gemma.history.single { it.screen }.content)

        val owui = Rig().also { it.router.run(RouteRequest(q, mode = RouteMode.REMOTE, screen = b)).toList() }
        assertEquals(b.cloud.text, owui.owui.history.single { it.screen }.content)
        assertTrue(owui.owui.history.single { it.screen }.content.length > b.local.text.length)
    }

    @Test fun screen_block_sits_after_the_system_text_and_before_the_turns() = runTest {
        val rig = Rig().also { it.router.run(RouteRequest(q, screen = blocks(true))).toList() }
        val h = rig.nano.history
        assertEquals(listOf(Role.SYSTEM, Role.SYSTEM, Role.USER), h.map { it.role })
        assertTrue(h[1].screen && !h[0].screen)
        assertEquals("summarise this screen", h.last().content)
    }

    @Test fun denied_screen_text_reaches_no_owui_history_even_when_it_is_asked_for_directly() = runTest {
        val rig = Rig()
        val screen = blocks(false)
        rig.router.run(RouteRequest(q, mode = RouteMode.REMOTE, screen = screen)).toList()
        assertEquals(0, rig.owui.calls)
        assertTrue(screen.forEngine(EngineId.OWUI).isEmpty)
    }

    @Test fun screen_chars_never_move_the_decision_past_the_local_token_limit() = runTest {
        val big = ScreenContext.blocks(snap.copy(nodes = List(400) { ScreenNode("w$it " + "y".repeat(100)) }), true)
        val d = Rig().router.decide(RouteRequest(q, screen = big))
        assertFalse(d.reason.startsWith("long context"))
        assertEquals(EngineId.OWUI, d.order.last())
    }

    @Test fun without_screen_nothing_changes() = runTest {
        val rig = Rig().also { it.router.run(RouteRequest(q)).toList() }
        assertEquals(q, rig.nano.history)
    }
}
