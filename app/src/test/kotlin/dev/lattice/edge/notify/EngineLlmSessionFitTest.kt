package dev.lattice.edge.notify

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineLlmSessionFitTest {
    private class Fake(
        override val contextTokens: Int?,
        private val throwCounter: Boolean = false,
    ) : ChatEngine {
        var lastHistory: List<ChatMsg> = emptyList()
        override val id = EngineId.GEMMA
        override suspend fun available() = true
        override fun countTokens(text: String): Int? = if (throwCounter) error("no counter") else null
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            lastHistory = history
            emit(ChatEvent.Token("ok"))
            emit(ChatEvent.Done)
        }
    }

    @Test fun long_payload_is_fitted_to_the_engine_window() = runBlocking {
        val engine = Fake(4_096)
        val user = "密".repeat(4_000)
        EngineLlmSession(engine).generate("RULE", user)
        assertEquals(2, engine.lastHistory.size)
        assertEquals(Role.SYSTEM, engine.lastHistory[0].role)
        assertEquals("RULE", engine.lastHistory[0].content)
        val budget = ContextBudget.windowFor(4_096, null).inputBudget
        assertTrue(ContextBudget.estimate(engine.lastHistory) <= budget)
    }

    @Test fun engine_without_window_keeps_both_messages() = runBlocking {
        val engine = Fake(null)
        val user = "密".repeat(4_000)
        EngineLlmSession(engine).generate("RULE", user)
        assertEquals(listOf("RULE", user), engine.lastHistory.map { it.content })
    }

    @Test fun counter_failure_falls_back_to_estimate() = runBlocking {
        val engine = Fake(4_096, throwCounter = true)
        EngineLlmSession(engine).generate("RULE", "密".repeat(4_000))
        val budget = ContextBudget.windowFor(4_096, null).inputBudget
        assertTrue(ContextBudget.estimate(engine.lastHistory) <= budget)
    }
}
