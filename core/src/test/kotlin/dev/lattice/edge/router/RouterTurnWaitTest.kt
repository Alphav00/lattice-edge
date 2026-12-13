@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One limit on a turn's first-reply waits, and slow engines moved back for later turns (#68, H8). */
class RouterTurnWaitTest {

    private class Fake(
        override val id: EngineId, var delayMs: Long = 0, val fails: Boolean = false, val ready: Boolean = true,
    ) : ChatEngine {
        var calls = 0
        override suspend fun available() = ready
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++
            delay(delayMs)
            if (fails) { emit(ChatEvent.Error("boom")); return@flow }
            emit(ChatEvent.Token("hi from ${id.name}"))
            emit(ChatEvent.Done)
        }
    }

    private val hi = listOf(ChatMsg(Role.USER, "hello"))
    private fun TestScope.router(vararg e: Fake) =
        Router(e.associateBy { it.id }, { true }, emptyList(), nowMillis = { currentTime })
    private val sixtyEach = FallbackPolicy(
        waitMillis = 20_000,
        engineWaitMillis = mapOf(EngineId.NANO to 60_000L, EngineId.GEMMA to 60_000L),
    )

    @Test fun two_silent_engines_share_one_turn_limit() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val gemma = Fake(EngineId.GEMMA, 100_000)
        val events = router(nano, gemma, Fake(EngineId.OWUI)).run(RouteRequest(hi, fallback = sixtyEach)).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>()
        assertEquals(listOf(EngineId.GEMMA, EngineId.OWUI), fb.map { it.to })
        assertTrue(fb[0].reason, fb[0].reason.contains("no reply within 60 s"))
        // 1.5 x 60 s in all: Gemma gets the 30 s that are left, not another 60 s.
        assertTrue(fb[1].reason, fb[1].reason.contains("no reply within 30 s"))
        assertEquals(90_000, currentTime)
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
    }

    @Test fun an_engine_with_too_little_wait_left_is_skipped() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val gemma = Fake(EngineId.GEMMA, 100_000)
        val gguf = Fake(EngineId.GGUF)
        val events = router(nano, gemma, gguf, Fake(EngineId.OWUI))
            .run(RouteRequest(hi, fallback = sixtyEach.copy(totalWaitMillis = 62_000))).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertEquals(EngineId.NANO, fb.from)
        assertEquals(EngineId.GGUF, fb.to)
        assertTrue(fb.reason, fb.reason.contains("LiteRT-LM skipped: turn wait used up"))
        assertEquals(0, gemma.calls)
        assertEquals(60_000, currentTime)
        assertEquals(EngineId.GGUF, (events.last() as RouterEvent.Event).engine)
    }

    @Test fun the_last_on_device_engine_still_gets_a_short_wait_before_the_cloud() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val gemma = Fake(EngineId.GEMMA, 100_000)
        val events = router(nano, gemma, Fake(EngineId.OWUI))
            .run(RouteRequest(hi, fallback = sixtyEach.copy(totalWaitMillis = 62_000))).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>()
        assertEquals(listOf(EngineId.GEMMA, EngineId.OWUI), fb.map { it.to })
        assertTrue(fb[1].reason, fb[1].reason.contains("no reply within 5 s"))
        assertEquals(1, gemma.calls)
        assertEquals(65_000, currentTime)
    }

    @Test fun a_fast_failure_costs_only_its_own_time() = runTest {
        val nano = Fake(EngineId.NANO, 10_000, fails = true)
        val gemma = Fake(EngineId.GEMMA, 100_000)
        val events = router(nano, gemma, Fake(EngineId.OWUI)).run(RouteRequest(hi, fallback = sixtyEach)).toList()
        // Nano used 10 s of the 90 s limit, so Gemma keeps its whole 60 s wait.
        val fb = events.filterIsInstance<RouterEvent.FellBack>()
        assertTrue(fb[0].reason, fb[0].reason.contains("boom"))
        assertTrue(fb[1].reason, fb[1].reason.contains("no reply within 60 s"))
        assertEquals(70_000, currentTime)
    }

    @Test fun a_short_configured_wait_still_reaches_the_second_engine() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val gemma = Fake(EngineId.GEMMA)
        val events = router(nano, gemma, Fake(EngineId.OWUI)).run(RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000))).toList()
        // 7.5 s in all: Gemma gets the 2.5 s left (half its wait), and answers.
        assertEquals(EngineId.GEMMA, events.filterIsInstance<RouterEvent.FellBack>().single().to)
        assertEquals(EngineId.GEMMA, (events.last() as RouterEvent.Event).engine)
    }

    @Test fun the_last_engine_is_never_skipped_or_timed() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val gemma = Fake(EngineId.GEMMA, 200_000)
        val events = router(nano, gemma)
            // Mode Local keeps Open WebUI out of the order, so Gemma is the last engine.
            .run(RouteRequest(hi, mode = RouteMode.LOCAL, fallback = sixtyEach.copy(totalWaitMillis = 60_000))).toList()
        assertEquals(1, gemma.calls)
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
        assertEquals(EngineId.GEMMA, (events.last() as RouterEvent.Event).engine)
    }

    @Test fun a_slow_engine_goes_behind_the_others_on_the_next_turn() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val gemma = Fake(EngineId.GEMMA)
        val r = router(nano, gemma, Fake(EngineId.OWUI))
        val req = RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000), conversationId = "c1")
        r.run(req).toList()
        assertEquals(5_000, currentTime)
        val second = r.run(req).toList()
        val started = second.first() as RouterEvent.Started
        assertEquals(EngineId.GEMMA, started.engine)
        assertEquals(listOf(EngineId.GEMMA, EngineId.NANO, EngineId.OWUI), started.decision.order)
        assertTrue(started.decision.reason, started.decision.reason.contains("slow last time: Gemini Nano"))
        assertEquals(1, nano.calls)
        assertEquals(5_000, currentTime)
    }

    @Test fun another_chat_keeps_the_normal_order() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val r = router(nano, Fake(EngineId.GEMMA), Fake(EngineId.OWUI))
        r.run(RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000), conversationId = "c1")).toList()
        val other = r.run(RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000), conversationId = "c2")).toList()
        assertEquals(EngineId.NANO, (other.first() as RouterEvent.Started).engine)
    }

    @Test fun a_pinned_or_picked_engine_keeps_its_place() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val r = router(nano, Fake(EngineId.GEMMA), Fake(EngineId.OWUI))
        val pinned = RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000, pin = EngineId.NANO), conversationId = "c1")
        r.run(pinned).toList()
        assertEquals(EngineId.NANO, (r.run(pinned).toList().first() as RouterEvent.Started).engine)
        val picked = RouteRequest(
            hi, choice = ModelChoice.Local(EngineId.NANO), fallback = FallbackPolicy(waitMillis = 5_000), conversationId = "c2",
        )
        r.run(picked).toList()
        assertEquals(EngineId.NANO, (r.run(picked).toList().first() as RouterEvent.Started).engine)
    }

    @Test fun a_demotion_runs_out_after_its_turns() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val r = Router(
            listOf(nano, Fake(EngineId.GEMMA), Fake(EngineId.OWUI)).associateBy { it.id }, { true }, emptyList(),
            nowMillis = { currentTime }, slow = SlowEngines(turns = 1),
        )
        val req = RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000), conversationId = "c1")
        r.run(req).toList() // Nano times out
        assertEquals(EngineId.GEMMA, (r.run(req).toList().first() as RouterEvent.Started).engine)
        nano.delayMs = 0
        assertEquals(EngineId.NANO, (r.run(req).toList().first() as RouterEvent.Started).engine)
    }

    @Test fun gemma_stays_first_on_a_tools_turn_after_a_timeout() = runTest {
        val gemma = Fake(EngineId.GEMMA, 100_000)
        val r = router(Fake(EngineId.NANO), gemma, Fake(EngineId.OWUI))
        val req = RouteRequest(hi, toolsWanted = true, fallback = FallbackPolicy(waitMillis = 5_000), conversationId = "c1")
        assertEquals(EngineId.GEMMA, (r.run(req).toList().first() as RouterEvent.Started).engine)
        val second = r.run(req).toList().first() as RouterEvent.Started
        assertEquals(EngineId.GEMMA, second.engine)
        assertFalse(second.decision.reason, second.decision.reason.contains("slow last time"))
    }

    @Test fun a_wait_cut_short_by_the_turn_limit_does_not_demote() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val gemma = Fake(EngineId.GEMMA, 100_000)
        val gguf = Fake(EngineId.GGUF)
        val r = router(nano, gemma, gguf, Fake(EngineId.OWUI))
        val req = RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 20_000), conversationId = "c1")
        r.run(req).toList() // Nano 20 s (demoted), Gemma gets the 10 s left (cut short: not demoted), GGUF answers
        val second = r.run(req).toList().first() as RouterEvent.Started
        assertEquals(listOf(EngineId.GEMMA, EngineId.GGUF, EngineId.NANO, EngineId.OWUI), second.decision.order)
    }

    @Test fun the_last_hope_keeps_its_whole_wait_when_the_cloud_cannot_answer() = runTest {
        val nano = Fake(EngineId.NANO, 100_000)
        val gemma = Fake(EngineId.GEMMA, 100_000)
        val events = router(nano, gemma, Fake(EngineId.OWUI, ready = false))
            .run(RouteRequest(hi, fallback = sixtyEach)).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>()
        // Open WebUI cannot answer, so Gemma is the last hope and keeps its whole 60 s (not the 30 s left).
        assertTrue(fb.last().reason, fb.last().reason.contains("no reply within 60 s"))
        assertEquals(1, gemma.calls)
    }

    @Test fun a_skip_note_never_contains_the_route_reason_separator() = runTest {
        val events = router(Fake(EngineId.NANO, 100_000), Fake(EngineId.GEMMA, 100_000), Fake(EngineId.GGUF), Fake(EngineId.OWUI))
            .run(RouteRequest(hi, fallback = sixtyEach.copy(totalWaitMillis = 62_000))).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertFalse(fb.reason, fb.reason.contains("; "))
    }
}
