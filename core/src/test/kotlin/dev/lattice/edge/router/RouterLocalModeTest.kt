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

    /** Nano and Gemma both not ready. */
    private class Rig {
        val router = Router(
            engines = listOf(Fake(EngineId.NANO, up = false), Fake(EngineId.GEMMA, up = false)).associateBy { it.id },
            network = { true },
            tools = emptyList(),
        )
    }

    private val noModelMessage = "No on-device model is ready. Download or pick one in Settings > Models."

    private suspend fun assertNoEngineOutcome(rig: Rig, req: RouteRequest) {
        val d = rig.router.decide(req)
        assertTrue("order should be empty, was ${d.order}", d.order.isEmpty())
        assertTrue(d.reason, d.reason.contains("Local"))
        val events = rig.router.run(req).toList()
        val err = (events.single() as RouterEvent.Event).event as ChatEvent.Error
        assertEquals(noModelMessage, err.message)
    }

    @Test fun local_mode_with_no_local_engine_says_to_pick_a_model() = runTest {
        assertNoEngineOutcome(Rig(), RouteRequest(q, mode = RouteMode.LOCAL))
    }

    @Test fun local_model_picked_in_auto_with_no_local_engine_says_to_pick_a_model() = runTest {
        assertNoEngineOutcome(Rig(), RouteRequest(q, mode = RouteMode.AUTO, choice = ModelChoice.Local(EngineId.GEMMA)))
    }

    @Test fun auto_with_no_local_engine_gives_the_same_message() = runTest {
        val rig = Rig()
        assertTrue(rig.router.decide(RouteRequest(q)).order.isEmpty())
        val err = (rig.router.run(RouteRequest(q)).toList().single() as RouterEvent.Event).event as ChatEvent.Error
        assertEquals(noModelMessage, err.message)
    }

    @Test fun private_with_no_local_engine_gives_the_same_outcome() = runTest {
        val events = Rig().router.run(RouteRequest(q, private = true)).toList()
        val err = (events.single() as RouterEvent.Event).event as ChatEvent.Error
        assertEquals(noModelMessage, err.message)
    }

    @Test fun local_mode_with_local_engines_failing_mid_stream_ends_in_the_last_error() = runTest {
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
            engines = listOf(nano, gemma).associateBy { it.id },
            network = { true },
            tools = emptyList(),
        )
        val events = router.run(RouteRequest(q, mode = RouteMode.LOCAL)).toList()
        val err = (events.last() as RouterEvent.Event).event as ChatEvent.Error
        assertTrue(err.message, err.message.contains("gemma failed"))
    }
}
