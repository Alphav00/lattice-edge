package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An engine whose stream throws a java.lang.Error (UnsatisfiedLinkError from a native runtime,
 * ExceptionInInitializerError) must fail over to the next engine like any other engine failure,
 * not escape Router.run.
 */
class RouterEngineErrorFallbackTest {
    private class Fake(override val id: EngineId, val body: suspend FlowCollector<ChatEvent>.() -> Unit) : ChatEngine {
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow { body() }
    }

    private val answers: suspend FlowCollector<ChatEvent>.() -> Unit = { emit(ChatEvent.Token("ok")); emit(ChatEvent.Done) }

    private fun run(nano: suspend FlowCollector<ChatEvent>.() -> Unit, gemma: (suspend FlowCollector<ChatEvent>.() -> Unit)? = answers) =
        runBlocking {
            val engines = buildMap {
                put(EngineId.NANO, Fake(EngineId.NANO, nano))
                if (gemma != null) put(EngineId.GEMMA, Fake(EngineId.GEMMA, gemma))
            }
            Router(engines = engines, network = { false }, tools = emptyList())
                .run(RouteRequest(listOf(ChatMsg(Role.USER, "hi")), mode = RouteMode.LOCAL))
                .toList()
        }

    @Test fun native_library_load_error_falls_back_to_next_engine() {
        val events = run(nano = { throw UnsatisfiedLinkError("dlopen failed: libgemini.so") })
        val fellBack = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertEquals(EngineId.NANO, fellBack.from)
        assertEquals(EngineId.GEMMA, fellBack.to)
        assertTrue(fellBack.reason, fellBack.reason.contains("dlopen failed: libgemini.so"))
        assertEquals(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done), events.last())
    }

    @Test fun initializer_error_falls_back_to_next_engine() {
        val events = run(nano = { throw ExceptionInInitializerError("static init failed") })
        val fellBack = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertEquals(RouterEvent.FellBack(EngineId.NANO, EngineId.GEMMA, "${EngineId.NANO.label} failed: static init failed"), fellBack.copy(prompt = null))
        assertEquals(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done), events.last())
    }

    @Test fun error_after_partial_reply_falls_back_to_next_engine() {
        val events = run(nano = { emit(ChatEvent.Token("par")); throw UnsatisfiedLinkError("native crash") })
        assertEquals(1, events.filterIsInstance<RouterEvent.FellBack>().size)
        val partial = events.indexOf(RouterEvent.Event(EngineId.NANO, ChatEvent.Token("par")))
        val fellBackAt = events.indexOfFirst { it is RouterEvent.FellBack }
        assertTrue("partial=$partial fellBack=$fellBackAt", partial in 0 until fellBackAt)
        assertEquals(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done), events.last())
    }

    @Test fun error_in_only_engine_is_reported_as_error_event_not_thrown() {
        val events = run(nano = { throw UnsatisfiedLinkError("dlopen failed: libgemini.so") }, gemma = null)
        val last = events.last() as RouterEvent.Event
        val err = last.event as ChatEvent.Error
        assertTrue(err.message, err.message.contains("dlopen failed: libgemini.so"))
    }

    @Test fun healthy_first_engine_answers_without_fallback() {
        val events = run(nano = answers)
        assertTrue(events.none { it is RouterEvent.FellBack })
        assertEquals(RouterEvent.Event(EngineId.NANO, ChatEvent.Done), events.last())
    }
}
