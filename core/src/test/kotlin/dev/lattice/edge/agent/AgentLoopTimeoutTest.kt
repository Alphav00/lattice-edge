package dev.lattice.edge.agent

import dev.lattice.edge.engine.GenerateRequest
import dev.lattice.edge.engine.LlmEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTimeoutTest {
    private val templates = TemplateStore(
        listOf(PromptTemplate("t1", "Summarize", "Summary for: {{question}}")),
    )

    private val chain = AgentChain(
        id = "summarize_chain",
        title = "Summarize",
        steps = listOf(
            ChainStep.Prompt("prompt_stage", "t1"),
            ChainStep.Model("model_stage"),
        ),
    )

    @Test
    fun partial_tokens_preserved_and_timeout_names_stalled_stage_with_token_estimate() = runTest {
        val compiled = ChainCompiler.compile(chain, templates, ToolRegistry.empty())
        assertTrue(compiled.ok)

        val stallingEngine = object : LlmEngine {
            override val isLoaded: Boolean = true
            override fun generate(request: GenerateRequest): Flow<String> = flow {
                emit("Partial ")
                emit("answer.")
                delay(10_000L)
            }
        }

        val loop = AgentLoop(
            engine = stallingEngine,
            tools = ToolRegistry.empty(),
            runner = ToolRunner { _, _ -> "" },
        )

        val events = ArrayList<AgentEvent>()
        val emitted = StringBuilder()
        loop.run(
            compiled = compiled,
            templates = templates,
            input = mapOf("question" to "Check thermal gate behavior on Pixel"),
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
        val healthyEngine = object : LlmEngine {
            override val isLoaded: Boolean = true
            override fun generate(request: GenerateRequest): Flow<String> = flow {
                emit("Clean retry.")
            }
        }
        val retryLoop = AgentLoop(healthyEngine, ToolRegistry.empty(), ToolRunner { _, _ -> "" })
        val retryEvents = ArrayList<AgentEvent>()
        retryLoop.run(compiled, templates, mapOf("question" to "Retry"), deadlineMs = 5_000L).collect {
            retryEvents += it
        }
        assertTrue(retryEvents.any { it is AgentEvent.Done })
        assertTrue(retryEvents.none { it is AgentEvent.Failed })
    }
}
