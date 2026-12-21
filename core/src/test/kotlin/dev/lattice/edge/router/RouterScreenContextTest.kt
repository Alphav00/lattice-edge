package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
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
        /** How often the router asked this engine whether it is ready: the probe that costs the wait. */
        var availabilityChecks = 0
        var history: List<ChatMsg> = emptyList()
        override suspend fun available(): Boolean { availabilityChecks++; return true }
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++; this@Fake.history = history
            if (fail) emit(ChatEvent.Error("boom")) else { emit(ChatEvent.Token("ok")); emit(ChatEvent.Done) }
        }
    }

    private val snap = ScreenSnapshot(
        ScreenSource.ACCESSIBILITY, "com.android.chrome", "Chrome", null,
        listOf(ScreenNode("Headline"), ScreenNode("Body " + "x".repeat(3000))),
    )
    private fun blocks() = ScreenContext.blocks(snap)
    private val q = listOf(ChatMsg(Role.SYSTEM, "sys"), ChatMsg(Role.USER, "summarise this screen"))

    private class Rig(
        val nano: Fake = Fake(EngineId.NANO), val gemma: Fake = Fake(EngineId.GEMMA),
    ) {
        val router = Router(listOf(nano, gemma).associateBy { it.id }, { true }, emptyList())
    }

    @Test fun a_screen_turn_stays_on_device_and_says_so() = runTest {
        val d = Rig().router.decide(RouteRequest(q, screen = blocks()))
        assertTrue(d.order.isNotEmpty())
        assertTrue(d.order.all { it.local })
        assertEquals("screen context: on-device only", d.reason)
    }

    @Test fun private_plus_screen_keeps_the_on_device_order() = runTest {
        val d = Rig().router.decide(RouteRequest(q, private = true, screen = blocks()))
        assertTrue(d.order.isNotEmpty())
        assertTrue(d.order.all { it.local })
    }

    @Test fun a_failing_local_engine_ends_in_an_error_not_a_cloud_call() = runTest {
        val rig = Rig(nano = Fake(EngineId.NANO, fail = true), gemma = Fake(EngineId.GEMMA, fail = true))
        val events = rig.router.run(RouteRequest(q, screen = blocks())).toList()
        assertTrue(events.any { it is RouterEvent.Event && it.event is ChatEvent.Error })
    }

    /** A screen turn closes the off-device tool gate: no tool call can carry screen text off the phone. */
    @Test fun a_screen_turn_closes_the_off_device_tool_gate() = runTest {
        var open: Boolean? = null
        val engine = object : ChatEngine {
            override val id = EngineId.GEMMA
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                open = OffDeviceToolGate.open
                emit(ChatEvent.Done)
            }
        }
        val r = Router(mapOf(EngineId.GEMMA to engine), { true }, emptyList())
        r.run(RouteRequest(q, screen = blocks())).toList()
        assertEquals(false, open)
        r.run(RouteRequest(q)).toList()
        assertEquals(true, open)
    }

    @Test fun no_local_engine_ready_gives_an_empty_order_for_a_screen_turn() = runTest {
        val r = Router(emptyMap(), { true }, emptyList())
        assertTrue(r.decide(RouteRequest(q, screen = blocks())).order.isEmpty())
    }

    @Test fun each_engine_gets_its_own_screen_block() = runTest {
        val b = blocks()
        // A screen turn skips Nano unless the user pinned it, so the small nano block is used only then.
        val nano = Rig().also {
            it.router.run(RouteRequest(q, screen = b, choice = ModelChoice.Local(EngineId.NANO))).toList()
        }
        assertEquals(b.nano.text, nano.nano.history.single { it.screen }.content)

        val gemma = Rig().also { it.router.run(RouteRequest(q, screen = b)).toList() }
        assertEquals(b.local.text, gemma.gemma.history.single { it.screen }.content)
        assertTrue(b.local.text.length > b.nano.text.length)
    }

    /** The default screen turn reaches Gemma, with the screen block in the same place in the prompt. */
    @Test fun a_screen_turn_reaches_gemma_with_the_screen_block_in_place() = runTest {
        val rig = Rig().also { it.router.run(RouteRequest(q, screen = blocks())).toList() }
        val h = rig.gemma.history
        assertEquals(listOf(Role.SYSTEM, Role.SYSTEM, Role.USER), h.map { it.role })
        assertTrue(h[1].screen && !h[0].screen)
        assertEquals("summarise this screen", h.last().content)
    }

    /**
     * Chi 2026-12-21: a screen turn does not wait for Gemini Nano. The readiness probe costs about two
     * seconds when AICore is not ready, and the screen turn falls back to Gemma anyway.
     */
    @Test fun a_screen_turn_does_not_probe_nano() = runTest {
        val rig = Rig()
        val d = rig.router.decide(RouteRequest(q, screen = blocks()))
        assertEquals(0, rig.nano.availabilityChecks)
        assertEquals(listOf(EngineId.GEMMA), d.order)
        assertTrue(rig.gemma.availabilityChecks > 0)
    }

    @Test fun a_plain_turn_still_probes_nano() = runTest {
        val rig = Rig()
        rig.router.decide(RouteRequest(q))
        assertTrue(rig.nano.availabilityChecks > 0)
    }

    /** A Nano the user pinned explicitly still takes a screen turn, with its own smaller block. */
    @Test fun a_pinned_nano_still_takes_a_screen_turn() = runTest {
        val rig = Rig()
        val d = rig.router.decide(RouteRequest(q, screen = blocks(), choice = ModelChoice.Local(EngineId.NANO)))
        assertEquals(EngineId.NANO, d.order.first())
        assertTrue(rig.nano.availabilityChecks > 0)
    }

    @Test fun screen_block_sits_after_the_system_text_and_before_the_turns() = runTest {
        val rig = Rig().also {
            it.router.run(RouteRequest(q, screen = blocks(), choice = ModelChoice.Local(EngineId.NANO))).toList()
        }
        val h = rig.nano.history
        assertEquals(listOf(Role.SYSTEM, Role.SYSTEM, Role.USER), h.map { it.role })
        assertTrue(h[1].screen && !h[0].screen)
        assertEquals("summarise this screen", h.last().content)
    }

    @Test fun screen_chars_never_move_a_long_chat_off_the_phone() = runTest {
        val big = ScreenContext.blocks(snap.copy(nodes = List(400) { ScreenNode("w$it " + "y".repeat(100)) }))
        val d = Rig().router.decide(RouteRequest(q, screen = big))
        assertFalse(d.reason.startsWith("long context"))
        assertTrue(d.order.all { it.local })
    }

    @Test fun without_screen_nothing_changes() = runTest {
        val rig = Rig().also { it.router.run(RouteRequest(q)).toList() }
        assertEquals(q, rig.nano.history)
    }
}
