package dev.lattice.edge.agent

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTimeoutTest {
    private val templates = InMemoryTemplateStore(StarterTemplates.all)

    private class StallingEngine : ChatEngine {
        override val id = EngineId.GEMMA
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
            stream(history, tools, TurnContext())

        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
            emit(ChatEvent.Token("Partial "))
            emit(ChatEvent.Token("answer."))
            delay(10_000L)
        }
    }

    private class HealthyEngine : ChatEngine {
        override val id = EngineId.GEMMA
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
            stream(history, tools, TurnContext())

        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
            emit(ChatEvent.Token("Clean retry."))
            emit(ChatEvent.Done)
        }
    }

    private class NoopRunner : ToolRunner {
        override suspend fun run(name: String, argumentsJson: String): String = ""
    }

    @Test
    fun partial_tokens_preserved_and_timeout_names_stalled_stage_with_token_estimate() = runTest {
        val chain = Chain(
            "summarize_timeout",
            "Summarize",
            listOf(
                ChainStep.Prompt("prompt_stage", "draft-note", mapOf("topic" to "thermal gate")),
                ChainStep.Model("model_stage"),
            ),
        )
        val compiled = ChainCompiler.compile(chain, templates, emptyList())
        assertTrue(compiled.ok)

        val loop = AgentLoop(StallingEngine(), emptyList(), NoopRunner())
        val events = ArrayList<AgentEvent>()
        val emitted = StringBuilder()
        loop.run(
            compiled = compiled,
            templates = templates,
            input = mapOf("topic" to "Check thermal gate behavior on Pixel"),
            deadlineMs = 100L,
        ).collect { ev ->
            if (ev is AgentEvent.Token) emitted.append(ev.text)
            events += ev
        }

        assertEquals("Partial answer.", emitted.toString())
        val failed = events.filterIsInstance<AgentEvent.Failed>().single()
        assertEquals("model_stage", failed.step)
        assertTrue(failed.message, failed.message.contains("model_stage"))
        assertTrue(failed.message, failed.message.contains("timed out after 100 ms"))
        assertTrue(failed.message, failed.message.contains("tokens"))

        // Retry with healthy engine succeeds cleanly with zero stale failure state.
        val retryLoop = AgentLoop(HealthyEngine(), emptyList(), NoopRunner())
        val retryEvents = ArrayList<AgentEvent>()
        retryLoop.run(compiled, templates, mapOf("topic" to "Retry"), deadlineMs = 5_000L).collect {
            retryEvents += it
        }
        assertTrue(retryEvents.any { it is AgentEvent.Done })
        assertTrue(retryEvents.none { it is AgentEvent.Failed })
    }
}
