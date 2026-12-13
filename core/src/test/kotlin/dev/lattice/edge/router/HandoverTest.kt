@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hand-over must not wait for an abandoned engine's shutdown (#86). */
class HandoverTest {

    /** Streams [script], then hangs until cancelled; its shutdown takes [shutdownMs] and cannot be cancelled. */
    private class SlowShutdown(
        override val id: EngineId,
        private val script: List<ChatEvent> = emptyList(),
        private val shutdownMs: Long = 30_000,
        private val shutdownError: Throwable? = null,
    ) : ChatEngine {
        var cancelled = false
        var shutdownDone = false
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            try {
                script.forEach { emit(it) }
                awaitCancellation()
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                withContext(NonCancellable) { delay(shutdownMs) }
                shutdownDone = true
                shutdownError?.let { throw it }
            }
        }
    }

    private class Quick(override val id: EngineId, private val onStart: (EngineId) -> Unit = {}) : ChatEngine {
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            onStart(id)
            emit(ChatEvent.Token("hi from ${id.name}"))
            emit(ChatEvent.Done)
        }
    }

    private val hi = listOf(ChatMsg(Role.USER, "hello"))
    // Keep token counting on the virtual clock: a real dispatcher hop makes the timings above racy on CI.
    private fun TestScope.router(vararg e: ChatEngine) =
        Router(e.associateBy { it.id }, { true }, emptyList(), tokenDispatcher = StandardTestDispatcher(testScheduler))
    private val fiveSeconds = RouteRequest(hi, fallback = FallbackPolicy(waitMillis = 5_000))

    @Test fun slow_shutdown_after_timeout_does_not_delay_next_engine() = runTest {
        val gemma = SlowShutdown(EngineId.GEMMA)
        var nanoStartedAt = -1L
        val nano = Quick(EngineId.NANO) { nanoStartedAt = currentTime }
        val events = mutableListOf<RouterEvent>()
        val firstReplyAt = mutableListOf<Long>()
        // Order for a plain short chat is NANO first, so pin Gemma to put it first.
        router(gemma, nano).run(RouteRequest(hi, fallback = FallbackPolicy(pin = EngineId.GEMMA, waitMillis = 5_000)))
            .collect { events += it; if (it is RouterEvent.Event) firstReplyAt += currentTime }
        assertEquals(5_000, nanoStartedAt)
        assertEquals(5_000, firstReplyAt.first())
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertEquals(EngineId.GEMMA, fb.from)
        assertEquals(EngineId.NANO, fb.to)
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
        assertEquals(5_000, currentTime)
        assertTrue("abandoned engine must be cancelled", gemma.cancelled)
        assertFalse("its shutdown is still running in the background", gemma.shutdownDone)
        advanceTimeBy(30_001)
        assertTrue(gemma.shutdownDone)
    }

    @Test fun slow_shutdown_after_error_event_does_not_delay_next_engine() = runTest {
        val bad = SlowShutdown(EngineId.NANO, script = listOf(ChatEvent.Error("boom")))
        val gemma = Quick(EngineId.GEMMA)
        val events = mutableListOf<RouterEvent>()
        router(bad, gemma).run(RouteRequest(hi)).collect { events += it }
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertTrue(fb.reason.contains("boom"))
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
        assertEquals(0, currentTime)
        assertTrue(bad.cancelled)
        assertFalse(bad.shutdownDone)
    }

    @Test fun cancelling_the_collector_does_not_wait_for_shutdown_and_cancels_the_active_engine() = runTest {
        val first = SlowShutdown(EngineId.NANO)
        val second = SlowShutdown(EngineId.GEMMA)
        // The token fit runs on a dispatcher; keep it on the test scheduler so the virtual clock is deterministic.
        val r = Router(
            mapOf(first.id to first, second.id to second),
            { true },
            emptyList(),
            tokenDispatcher = StandardTestDispatcher(testScheduler),
        )
        val job = launch {
            r.run(fiveSeconds).collect { }
        }
        advanceTimeBy(5_001)
        assertTrue("first engine abandoned", first.cancelled)
        assertFalse(second.cancelled)
        job.cancelAndJoin()
        assertTrue("active engine cancelled with the collector", second.cancelled)
        assertEquals(5_001, currentTime)
    }

    @Test fun failure_while_shutting_down_does_not_crash_the_flow() = runTest {
        val first = SlowShutdown(EngineId.NANO, shutdownMs = 1_000, shutdownError = IllegalStateException("native close failed"))
        val second = Quick(EngineId.GEMMA)
        val events = mutableListOf<RouterEvent>()
        router(first, second).run(fiveSeconds).collect { events += it }
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
        advanceTimeBy(1_001)
        assertTrue(first.shutdownDone)
    }

    private fun TestScope.routerWithLate(late: MutableList<Pair<EngineId, String>>, vararg e: ChatEngine) =
        Router(
            e.associateBy { it.id },
            { true },
            emptyList(),
            onLateFailure = { id, m -> late += id to m },
            tokenDispatcher = StandardTestDispatcher(testScheduler),
        )

    @Test fun late_callback_fires_for_a_genuine_failure_only() = runTest {
        val late = mutableListOf<Pair<EngineId, String>>()
        val genuine = SlowShutdown(EngineId.NANO, shutdownMs = 1_000, shutdownError = IllegalStateException("native close failed"))
        routerWithLate(late, genuine, Quick(EngineId.GEMMA)).run(fiveSeconds).collect { }
        advanceTimeBy(1_001)
        assertEquals(listOf(EngineId.NANO to "native close failed"), late)

        late.clear()
        val echo = SlowShutdown(EngineId.NANO, shutdownMs = 1_000, shutdownError = java.io.IOException("Canceled"))
        routerWithLate(late, echo, Quick(EngineId.GEMMA)).run(fiveSeconds).collect { }
        advanceTimeBy(1_001)
        assertTrue(echo.shutdownDone)
        assertTrue(late.isEmpty())
    }

    @Test fun done_then_slow_close_does_not_delay_completion() = runTest {
        val e = SlowShutdown(EngineId.NANO, script = listOf(ChatEvent.Token("x"), ChatEvent.Done))
        val events = mutableListOf<RouterEvent>()
        router(e).run(RouteRequest(hi)).collect { events += it }
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
        assertEquals(0, currentTime)
    }

    private class Throwing(override val id: EngineId, val t: Throwable) : ChatEngine {
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow { throw t }
    }

    @Test fun throw_before_first_event_falls_back_with_its_message() = runTest {
        val events = mutableListOf<RouterEvent>()
        router(Throwing(EngineId.NANO, java.io.IOException("no route")), Quick(EngineId.GEMMA)).run(RouteRequest(hi)).collect { events += it }
        assertTrue(events.filterIsInstance<RouterEvent.FellBack>().single().reason.contains("no route"))
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
    }

    @Test fun engine_throwing_its_own_cancellation_is_a_failure_not_a_silent_end() = runTest {
        val events = mutableListOf<RouterEvent>()
        router(Throwing(EngineId.NANO, CancellationException("cancelProcess")), Quick(EngineId.GEMMA)).run(RouteRequest(hi)).collect { events += it }
        assertTrue(events.filterIsInstance<RouterEvent.FellBack>().single().reason.contains("cancelProcess"))
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)

        val last = mutableListOf<RouterEvent>()
        router(Throwing(EngineId.NANO, CancellationException("cancelProcess")))
            .run(RouteRequest(hi, fallback = FallbackPolicy(enabled = false))).collect { last += it }
        val err = (last.last() as RouterEvent.Event).event as ChatEvent.Error
        assertTrue(err.message.contains("cancelProcess"))
    }

    @Test fun fallback_off_engine_is_waited_on_normally() = runTest {
        val slow = object : ChatEngine {
            override val id = EngineId.NANO
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                delay(60_000); emit(ChatEvent.Token("late")); emit(ChatEvent.Done)
            }
        }
        val events = mutableListOf<RouterEvent>()
        router(slow, Quick(EngineId.GEMMA)).run(RouteRequest(hi, fallback = FallbackPolicy(enabled = false, waitMillis = 5_000))).collect { events += it }
        assertTrue(events.none { it is RouterEvent.FellBack })
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
        assertEquals(60_000, currentTime)
    }

    /** Models GemmaEngine: one conversation at a time behind a mutex, closed by a 30 s non-cancellable cleanup. */
    private class OneConversation(override val id: EngineId) : ChatEngine {
        private val convLock = Mutex()
        var inside = 0
        var maxInside = 0
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            convLock.withLock {
                inside++; maxInside = maxOf(maxInside, inside)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { delay(30_000) }
                    inside--
                }
            }
        }
    }

    @Test fun second_run_waits_behind_the_conversation_lock_and_falls_back_at_the_wait() = runTest {
        val gemma = OneConversation(EngineId.GEMMA)
        val r = router(gemma, Quick(EngineId.NANO))
        val req = RouteRequest(hi, fallback = FallbackPolicy(pin = EngineId.GEMMA, waitMillis = 5_000))
        val a = launch { r.run(req).collect { } }
        advanceTimeBy(6_000)
        val bEvents = mutableListOf<RouterEvent>()
        val bFellBackAt = mutableListOf<Long>()
        val b = launch { r.run(req).collect { bEvents += it; if (it is RouterEvent.FellBack) bFellBackAt += currentTime } }
        advanceTimeBy(5_001)
        assertEquals(listOf(11_000L), bFellBackAt)
        assertEquals(1, gemma.maxInside)
        a.join(); b.join()
        assertEquals(ChatEvent.Done, (bEvents.last() as RouterEvent.Event).event)
        advanceTimeBy(60_000)
        assertEquals(1, gemma.maxInside)
    }
}
