package dev.lattice.edge.router

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.tools.LocalTools
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WO-B2: with Open WebUI paused it is never routed to, never probed, and no error asks to connect it. */
class RouterOwuiPausedTest {

    /** Counts availability probes, so a test can prove a paused Open WebUI is never asked. */
    private class CountingOwui(up: Boolean = true) {
        val engine = FakeEngine(EngineId.OWUI, up)
        var probes = 0
        val wrapped = object : dev.lattice.edge.engine.ChatEngine by engine {
            override suspend fun available(): Boolean { probes++; return engine.available() }
        }
    }

    private fun router(
        paused: Boolean,
        owui: CountingOwui = CountingOwui(),
        local: Boolean = true,
    ): Router {
        val engines = buildMap<EngineId, dev.lattice.edge.engine.ChatEngine> {
            put(EngineId.NANO, FakeEngine(EngineId.NANO, up = local))
            put(EngineId.GEMMA, FakeEngine(EngineId.GEMMA, up = local))
            put(EngineId.OWUI, owui.wrapped)
        }
        return Router(engines, network = { true }, tools = LocalTools.specs, remotePaused = { paused })
    }

    private val hi = listOf(ChatMsg(Role.USER, "hello"))

    @Test fun paused_auto_chat_has_no_owui_and_no_probe() = runTest {
        val owui = CountingOwui()
        val d = router(paused = true, owui = owui).decide(RouteRequest(hi))
        assertFalse(EngineId.OWUI in d.order)
        assertTrue(d.order.isNotEmpty())
        assertEquals(0, owui.probes)
    }

    /** Gemini finding 1: a normal on-device turn must not say "Open WebUI paused" (the keyboard header reads it). */
    @Test fun paused_auto_chat_reason_does_not_mention_the_pause() = runTest {
        val d = router(paused = true).decide(RouteRequest(hi))
        assertFalse(d.reason, d.reason.contains("paused"))
        assertTrue(d.owuiPaused)
    }

    /** Gemini finding 4: the no-engine error uses the pause read once by decide(), not a second read. */
    @Test fun no_engine_error_uses_the_pause_state_of_its_own_route() = runTest {
        var reads = 0
        val engines = mapOf<EngineId, dev.lattice.edge.engine.ChatEngine>(
            EngineId.NANO to FakeEngine(EngineId.NANO, up = false),
            EngineId.GEMMA to FakeEngine(EngineId.GEMMA, up = false),
            EngineId.OWUI to FakeEngine(EngineId.OWUI),
        )
        // Paused on the first read only: a second read would see it unpaused.
        val r = Router(engines, network = { true }, tools = LocalTools.specs, remotePaused = { reads++ == 0 })
        val err = r.run(RouteRequest(hi)).toList().filterIsInstance<RouterEvent.Event>()
            .map { it.event }.filterIsInstance<ChatEvent.Error>().single()
        assertEquals(Router.noEngineMessage("", owuiPaused = true), err.message)
        assertEquals(1, reads)
    }

    @Test fun unpaused_auto_chat_keeps_owui_as_last_fallback() = runTest {
        val d = router(paused = false).decide(RouteRequest(hi))
        assertEquals(EngineId.OWUI, d.order.last())
    }

    @Test fun paused_remote_mode_goes_local_and_says_paused() = runTest {
        val owui = CountingOwui()
        val d = router(paused = true, owui = owui).decide(RouteRequest(hi, mode = RouteMode.REMOTE))
        assertFalse(EngineId.OWUI in d.order)
        assertTrue(d.reason, d.reason.contains("Open WebUI paused"))
        assertFalse(d.reason.contains("health check failed"))
        assertEquals(0, owui.probes)
    }

    @Test fun paused_cloud_model_pick_goes_local() = runTest {
        val d = router(paused = true).decide(RouteRequest(hi, choice = ModelChoice.Remote("gpt")))
        assertFalse(EngineId.OWUI in d.order)
        assertTrue(d.reason, d.reason.contains("Open WebUI paused"))
    }

    @Test fun paused_beats_an_owui_pin() = runTest {
        val d = router(paused = true).decide(RouteRequest(hi, fallback = FallbackPolicy(pin = EngineId.OWUI)))
        assertFalse(EngineId.OWUI in d.order)
        assertTrue(d.reason, d.reason.endsWith("; Open WebUI paused"))
    }

    @Test fun paused_with_no_local_model_never_asks_to_connect_owui() = runTest {
        val owui = CountingOwui()
        val events = router(paused = true, owui = owui, local = false).run(RouteRequest(hi)).toList()
        val err = events.filterIsInstance<RouterEvent.Event>().map { it.event }.filterIsInstance<ChatEvent.Error>().single()
        assertTrue(err.message, err.message.contains("Settings > Models"))
        assertFalse(err.message, err.message.contains("OWUI"))
        assertFalse(err.message, err.message.contains("Open WebUI"))
        assertEquals(0, owui.engine.calls)
        assertEquals(0, owui.probes)
    }

    @Test fun no_engine_message_never_says_connect_owui() {
        val paused = Router.noEngineMessage("short plain chat: on-device", owuiPaused = true)
        assertEquals("No on-device model is ready. Download or pick one in Settings > Models.", paused)
        val open = Router.noEngineMessage("short plain chat: on-device", owuiPaused = false)
        assertTrue(open, open.contains("Settings > Models"))
        assertFalse(open, open.contains("connect OWUI"))
    }
}
