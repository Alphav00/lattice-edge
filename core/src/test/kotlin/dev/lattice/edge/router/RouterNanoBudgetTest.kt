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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A source longer than Nano's turn budget skips Nano rather than being cut to its tail (PR 249 M2). */
class RouterNanoBudgetTest {

    private class Fake(override val id: EngineId) : ChatEngine {
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow { emit(ChatEvent.Done) }
    }

    private val router = Router(
        engines = listOf(Fake(EngineId.NANO), Fake(EngineId.GEMMA), Fake(EngineId.GGUF)).associateBy { it.id },
        network = { false },
        tools = emptyList(),
    )

    @Test fun short_source_keeps_nano_first() = runTest {
        val d = router.decide(RouteRequest(listOf(ChatMsg(Role.USER, "a".repeat(500))), mode = RouteMode.LOCAL))
        assertEquals(EngineId.NANO, d.order.first())
    }

    @Test fun eight_thousand_char_source_skips_nano() = runTest {
        val d = router.decide(RouteRequest(listOf(ChatMsg(Role.USER, "a".repeat(8000))), mode = RouteMode.LOCAL))
        assertFalse(d.order.toString(), EngineId.NANO in d.order)
        assertTrue(d.order.toString(), EngineId.GEMMA in d.order)
    }

    @Test fun nano_picked_is_still_skipped_for_an_over_budget_source() = runTest {
        val long = "a".repeat(RouterConfig().nanoMaxTurnChars + 1)
        val d = router.decide(RouteRequest(listOf(ChatMsg(Role.USER, long)), choice = ModelChoice.Local(EngineId.NANO)))
        assertFalse(d.order.toString(), EngineId.NANO in d.order)
    }

    @Test fun source_at_the_budget_still_reaches_nano() = runTest {
        val edge = "a".repeat(RouterConfig().nanoMaxTurnChars)
        val d = router.decide(RouteRequest(listOf(ChatMsg(Role.USER, edge)), choice = ModelChoice.Local(EngineId.NANO)))
        assertEquals(EngineId.NANO, d.order.first())
    }
}
