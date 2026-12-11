package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * An engine whose available() throws a java.lang.Error (a native library or static initializer that
 * fails on this device) must count as not available, like a stream Error does, not escape Router.run.
 */
class RouterAvailableErrorTest {
    private class Fake(override val id: EngineId, val avail: () -> Boolean) : ChatEngine {
        override suspend fun available() = avail()
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
            flowOf(ChatEvent.Token("ok"), ChatEvent.Done)
    }

    @Test fun available_error_skips_that_engine() = runBlocking {
        val engines = mapOf(
            EngineId.NANO to Fake(EngineId.NANO) { throw ExceptionInInitializerError("AICore static init failed") },
            EngineId.GEMMA to Fake(EngineId.GEMMA) { true },
        )
        val events = Router(engines = engines, network = { false }, tools = emptyList())
            .run(RouteRequest(listOf(ChatMsg(Role.USER, "hi")), mode = RouteMode.LOCAL))
            .toList()
        assertEquals(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done), events.last())
    }
    @Test fun owui_health_error_falls_back_on_device() = runBlocking {
        val engines = mapOf(
            EngineId.OWUI to Fake(EngineId.OWUI) { throw NoClassDefFoundError("okhttp") },
            EngineId.GEMMA to Fake(EngineId.GEMMA) { true },
        )
        val events = Router(engines = engines, network = { true }, tools = emptyList())
            .run(RouteRequest(listOf(ChatMsg(Role.USER, "hi")), mode = RouteMode.REMOTE))
            .toList()
        assertEquals(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done), events.last())
    }

    @Test fun available_cancellation_is_not_swallowed() {
        val engines = mapOf(
            EngineId.NANO to Fake(EngineId.NANO) { throw CancellationException("turn cancelled") },
            EngineId.GEMMA to Fake(EngineId.GEMMA) { true },
        )
        val router = Router(engines = engines, network = { false }, tools = emptyList())
        assertThrows(CancellationException::class.java) {
            runBlocking { router.run(RouteRequest(listOf(ChatMsg(Role.USER, "hi")), mode = RouteMode.LOCAL)).toList() }
        }
    }
}
