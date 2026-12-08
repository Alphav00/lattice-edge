package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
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
        private val failInShutdown: Boolean = false,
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
                if (failInShutdown) throw IllegalStateException("native close failed")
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
    private fun router(vararg e: ChatEngine) = Router(e.associateBy { it.id }, { true }, emptyList())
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
        val job = launch {
            router(first, second).run(fiveSeconds).collect { }
        }
        advanceTimeBy(5_001)
        assertTrue("first engine abandoned", first.cancelled)
        assertFalse(second.cancelled)
        job.cancelAndJoin()
        assertTrue("active engine cancelled with the collector", second.cancelled)
        assertEquals(5_001, currentTime)
    }

    @Test fun failure_while_shutting_down_does_not_crash_the_flow() = runTest {
        val first = SlowShutdown(EngineId.NANO, shutdownMs = 1_000, failInShutdown = true)
        val second = Quick(EngineId.GEMMA)
        val events = mutableListOf<RouterEvent>()
        router(first, second).run(fiveSeconds).collect { events += it }
        assertEquals(ChatEvent.Done, (events.last() as RouterEvent.Event).event)
        advanceTimeBy(1_001)
        assertTrue(first.shutdownDone)
    }
}
