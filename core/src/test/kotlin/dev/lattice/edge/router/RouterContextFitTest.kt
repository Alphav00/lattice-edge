package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterContextFitTest {
    private class Fake(override val id: EngineId, override val contextTokens: Int?) : ChatEngine {
        var history: List<ChatMsg> = emptyList()
        var turn: TurnContext? = null
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            this@Fake.history = history
            emit(ChatEvent.Token("ok")); emit(ChatEvent.Done)
        }
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> {
            this.turn = turn
            return stream(history, tools)
        }
    }

    private class LateWindow(override val id: EngineId) : ChatEngine {
        var prepared = false
        var window: Int? = null
        var history: List<ChatMsg> = emptyList()
        override suspend fun available() = true
        override suspend fun prepareContextWindow() {
            prepared = true
            window = 1024
        }
        override val contextTokens: Int? get() = window
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            this@LateWindow.history = history
            emit(ChatEvent.Token("ok")); emit(ChatEvent.Done)
        }
    }

    private val longChat: List<ChatMsg> = listOf(ChatMsg(Role.SYSTEM, "sys")) + (0 until 30).flatMap { i ->
        listOf(ChatMsg(Role.USER, "u$i " + "a".repeat(600)), ChatMsg(Role.ASSISTANT, "r$i " + "b".repeat(600)))
    } + ChatMsg(Role.USER, "last")

    @Test fun private_long_chat_is_fitted_for_gemma_with_a_trimmed_event() = runTest {
        val gemma = Fake(EngineId.GEMMA, 4096)
        val r = Router(mapOf(EngineId.GEMMA to gemma), network = { false }, tools = emptyList())
        val events = r.run(RouteRequest(longChat, private = true, conversationId = "chat:7")).toList()
        val trimmed = events.filterIsInstance<RouterEvent.ContextTrimmed>().single()
        assertEquals(EngineId.GEMMA, trimmed.engine)
        assertTrue(trimmed.turns > 0)
        assertTrue(gemma.history.size < longChat.size)
        assertEquals("last", gemma.history.last().content)
        assertEquals(Role.SYSTEM, gemma.history.first().role)
        assertEquals(TurnContext("chat:7", trimmed = true), gemma.turn)
    }

    @Test fun engine_without_window_gets_full_history() = runTest {
        val owui = Fake(EngineId.OWUI, null)
        val r = Router(mapOf(EngineId.OWUI to owui), network = { true }, tools = emptyList())
        val events = r.run(RouteRequest(longChat)).toList()
        assertTrue(events.none { it is RouterEvent.ContextTrimmed })
        assertEquals(longChat, owui.history)
        assertFalse(owui.turn!!.trimmed)
        assertNull(owui.turn!!.conversationId)
    }

    @Test fun prepared_window_is_used_by_the_fit() = runTest {
        val gguf = LateWindow(EngineId.GGUF)
        val events = Router(mapOf(EngineId.GGUF to gguf), network = { false }, tools = emptyList())
            .run(RouteRequest(longChat, private = true)).toList()
        assertTrue(gguf.prepared)
        assertTrue(events.any { it is RouterEvent.ContextTrimmed })
        assertTrue(gguf.history.size < longChat.size)
        assertEquals(Role.SYSTEM, gguf.history.first().role)
        assertEquals("last", gguf.history.last().content)
    }

    @Test fun a_smaller_context_size_shrinks_the_history_the_engine_sees() = runTest {
        val gemma = Fake(EngineId.GEMMA, 8192)
        val r = Router(mapOf(EngineId.GEMMA to gemma), network = { false }, tools = emptyList())
        r.run(RouteRequest(longChat, private = true, conversationId = "chat:7")).toList()
        val full = gemma.history.size
        r.run(RouteRequest(longChat, private = true, conversationId = "chat:8", contextTokens = 2048)).toList()
        val capped = gemma.history.size
        assertTrue("capped=$capped full=$full", capped < full)
        assertEquals("last", gemma.history.last().content)
    }

    @Test fun a_context_size_larger_than_the_engine_window_does_not_grow_it() = runTest {
        val gemma = Fake(EngineId.GEMMA, 2048)
        val r = Router(mapOf(EngineId.GEMMA to gemma), network = { false }, tools = emptyList())
        r.run(RouteRequest(longChat, private = true, conversationId = "chat:9")).toList()
        val full = gemma.history.size
        r.run(RouteRequest(longChat, private = true, conversationId = "chat:10", contextTokens = 32768)).toList()
        assertEquals(full, gemma.history.size)
    }
}
