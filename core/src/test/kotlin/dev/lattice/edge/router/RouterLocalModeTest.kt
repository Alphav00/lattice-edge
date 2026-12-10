package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mode Local, or a local model picked, never goes to Open WebUI, even when no on-device engine is ready. */
class RouterLocalModeTest {

    private class Fake(override val id: EngineId, val up: Boolean = true) : ChatEngine {
        var calls = 0
        override suspend fun available() = up
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++
            emit(ChatEvent.Token("hi from ${id.name}"))
            emit(ChatEvent.Done)
        }
    }

    private val q = listOf(ChatMsg(Role.USER, "hello"))

    /** Online, OWUI healthy, Nano and Gemma both not ready. */
    private class Rig {
        val owui = Fake(EngineId.OWUI)
        val router = Router(
            engines = listOf(Fake(EngineId.NANO, up = false), Fake(EngineId.GEMMA, up = false), owui).associateBy { it.id },
            network = { true },
            tools = emptyList(),
        )
    }

    private suspend fun assertNoEngineOutcome(rig: Rig, req: RouteRequest) {
        val d = rig.router.decide(req)
        assertTrue("order should be empty, was ${d.order}", d.order.isEmpty())
        assertTrue(d.reason, d.reason.contains("Local"))
        val events = rig.router.run(req).toList()
        assertEquals(0, rig.owui.calls)
        val err = (events.single() as RouterEvent.Event).event as ChatEvent.Error
        assertTrue(err.message, err.message.startsWith("No engine available ("))
        assertTrue(err.message, err.message.contains("Local"))
    }

    @Test fun local_mode_with_no_local_engine_never_calls_owui() = runTest {
        assertNoEngineOutcome(Rig(), RouteRequest(q, mode = RouteMode.LOCAL))
    }

    @Test fun local_model_picked_in_auto_with_no_local_engine_never_calls_owui() = runTest {
        assertNoEngineOutcome(Rig(), RouteRequest(q, mode = RouteMode.AUTO, choice = ModelChoice.Local(EngineId.GEMMA)))
    }

    @Test fun private_with_no_local_engine_gives_the_same_outcome() = runTest {
        val rig = Rig()
        val events = rig.router.run(RouteRequest(q, private = true)).toList()
        assertEquals(0, rig.owui.calls)
        val err = (events.single() as RouterEvent.Event).event as ChatEvent.Error
        assertTrue(err.message, err.message.startsWith("No engine available ("))
    }

    @Test fun local_mode_with_local_engines_failing_mid_stream_never_calls_owui() = runTest {
        val owui = Fake(EngineId.OWUI)
        val nano = object : ChatEngine {
            override val id = EngineId.NANO
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                emit(ChatEvent.Token("par"))
                emit(ChatEvent.Error("nano crashed mid-stream"))
            }
        }
        val gemma = object : ChatEngine {
            override val id = EngineId.GEMMA
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                emit(ChatEvent.Error("gemma failed"))
            }
        }
        val router = Router(
            engines = listOf(nano, gemma, owui).associateBy { it.id },
            network = { true },
            tools = emptyList(),
        )
        val events = router.run(RouteRequest(q, mode = RouteMode.LOCAL)).toList()
        assertEquals(0, owui.calls)
        assertTrue(events.filterIsInstance<RouterEvent.Started>().none { it.engine == EngineId.OWUI })
        assertTrue(events.filterIsInstance<RouterEvent.FellBack>().none { it.to == EngineId.OWUI })
        val err = (events.last() as RouterEvent.Event).event as ChatEvent.Error
        assertTrue(err.message, err.message.contains("gemma failed"))
    }

    @Test fun auto_with_no_local_engine_still_uses_owui() = runTest {
        val rig = Rig()
        val d = rig.router.decide(RouteRequest(q))
        assertEquals(listOf(EngineId.OWUI), d.order)
        rig.router.run(RouteRequest(q)).toList()
        assertEquals(1, rig.owui.calls)
    }
}
