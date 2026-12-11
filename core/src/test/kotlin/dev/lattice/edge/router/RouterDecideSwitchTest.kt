package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.LocalTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Decide switch asks for tools on every turn, so Auto routing reaches Gemma and its `decide` tool. */
class RouterDecideSwitchTest {

    private class FakeEngine(override val id: EngineId) : ChatEngine {
        var calls = 0
        var lastTools: List<ToolSpec> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++; lastTools = tools
            emit(ChatEvent.Token("hi")); emit(ChatEvent.Done)
        }
    }

    private val nano = FakeEngine(EngineId.NANO)
    private val gemma = FakeEngine(EngineId.GEMMA)
    private val owui = FakeEngine(EngineId.OWUI)
    private val router = Router(listOf(nano, gemma, owui).associateBy { it.id }, { true }, LocalTools.specs)

    private val history = listOf(ChatMsg(Role.USER, "Should I take the job in Lisbon or stay here?"))

    @Test fun decide_on_routes_auto_turn_to_gemma_with_decide_tool() = runTest {
        val req = RouteRequest(history, toolsWanted = true)
        val d = router.decide(req)
        assertTrue(d.needsTools)
        assertEquals(EngineId.GEMMA, d.order.first())
        router.run(req).toList()
        assertEquals(1, gemma.calls)
        assertEquals(0, nano.calls)
        assertTrue(gemma.lastTools.any { it.name == "decide" })
    }

    @Test fun decide_off_is_unchanged() = runTest {
        val d = router.decide(RouteRequest(history))
        assertFalse(d.needsTools)
        assertEquals(EngineId.NANO, d.order.first())
    }

    @Test fun decide_on_in_private_mode_stays_on_device() = runTest {
        val d = router.decide(RouteRequest(history, private = true, toolsWanted = true))
        assertFalse(EngineId.OWUI in d.order)
        assertEquals(EngineId.GEMMA, d.order.first())
    }

    @Test fun decide_on_with_tools_off_gets_no_tools() = runTest {
        val d = router.decide(RouteRequest(history, toolsEnabled = false, toolsWanted = true))
        assertFalse(d.needsTools)
        assertEquals(EngineId.NANO, d.order.first())
    }
}
