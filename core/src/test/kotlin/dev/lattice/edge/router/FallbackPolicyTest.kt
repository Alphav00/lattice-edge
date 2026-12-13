@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackPolicyTest {

    private class Fake(
        override val id: EngineId,
        val delayMs: Long = 0,
        val script: List<ChatEvent> = listOf(ChatEvent.Token("hi from ${id.name}"), ChatEvent.Done),
    ) : ChatEngine {
        var calls = 0
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++
            delay(delayMs)
            script.forEach { emit(it) }
        }
    }

    private fun router(vararg e: Fake) = Router(e.associateBy { it.id }, { true }, emptyList())
    private val hi = listOf(ChatMsg(Role.USER, "hello"))
    private val boom = listOf(ChatEvent.Error("boom"))

    @Test fun fallback_off_never_switches() = runTest {
        val nano = Fake(EngineId.NANO, script = boom)
        val gemma = Fake(EngineId.GEMMA)
        val events = router(nano, gemma, Fake(EngineId.OWUI))
            .run(RouteRequest(hi, fallback = FallbackPolicy(enabled = false))).toList()
        assertTrue(events.none { it is RouterEvent.FellBack })
        assertEquals(0, gemma.calls)
        val last = events.last() as RouterEvent.Event
        assertEquals(EngineId.NANO, last.engine)
        assertTrue((last.event as ChatEvent.Error).message.contains("boom"))
    }

    @Test fun fallback_off_keeps_only_first_engine_in_decision() = runTest {
        val d = router(Fake(EngineId.NANO), Fake(EngineId.GEMMA), Fake(EngineId.OWUI))
            .decide(RouteRequest(hi, fallback = FallbackPolicy(enabled = false)))
        assertEquals(listOf(EngineId.NANO), d.order)
        assertTrue(d.reason.contains("fallback off"))
    }

    @Test fun pinned_engine_is_tried_first() = runTest {
        val owui = Fake(EngineId.OWUI)
        val events = router(Fake(EngineId.NANO), Fake(EngineId.GEMMA), owui)
            .run(RouteRequest(hi, fallback = FallbackPolicy(pin = EngineId.OWUI))).toList()
        val started = events.first() as RouterEvent.Started
        assertEquals(EngineId.OWUI, started.engine)
        assertEquals(EngineId.OWUI, started.decision.order.first())
        assertEquals(1, owui.calls)
    }

    @Test fun pinned_engine_with_fallback_off_is_the_only_engine() = runTest {
        val d = router(Fake(EngineId.NANO), Fake(EngineId.GEMMA), Fake(EngineId.OWUI))
            .decide(RouteRequest(hi, fallback = FallbackPolicy(enabled = false, pin = EngineId.GEMMA)))
        assertEquals(listOf(EngineId.GEMMA), d.order)
    }

    @Test fun private_beats_owui_pin() = runTest {
        val d = router(Fake(EngineId.NANO), Fake(EngineId.GEMMA), Fake(EngineId.OWUI))
            .decide(RouteRequest(hi, private = true, fallback = FallbackPolicy(pin = EngineId.OWUI)))
        assertFalse(EngineId.OWUI in d.order)
    }

    @Test fun silent_engine_falls_back_after_wait() = runTest {
        val nano = Fake(EngineId.NANO, delayMs = 60_000)
        val events = router(nano, Fake(EngineId.GEMMA), Fake(EngineId.OWUI))
            .run(RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000))).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertEquals(EngineId.NANO, fb.from)
        assertEquals(EngineId.GEMMA, fb.to)
        assertTrue(fb.reason.contains("no reply within 5 s"))
        assertEquals(5_000, currentTime)
    }

    @Test fun engine_inside_wait_is_kept() = runTest {
        val nano = Fake(EngineId.NANO, delayMs = 4_000)
        val events = router(nano, Fake(EngineId.GEMMA), Fake(EngineId.OWUI))
            .run(RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000))).toList()
        assertTrue(events.none { it is RouterEvent.FellBack })
        assertEquals(EngineId.NANO, (events.last() as RouterEvent.Event).engine)
    }

    @Test fun fallback_off_waits_as_long_as_needed() = runTest {
        val nano = Fake(EngineId.NANO, delayMs = 120_000)
        val events = router(nano, Fake(EngineId.GEMMA), Fake(EngineId.OWUI))
            .run(RouteRequest(hi, fallback = FallbackPolicy(enabled = false, waitMillis = 5_000))).toList()
        assertTrue(events.none { it is RouterEvent.FellBack })
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
    }
}
