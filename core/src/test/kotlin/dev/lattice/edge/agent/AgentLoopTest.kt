package dev.lattice.edge.agent

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ParamType
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolParamSpec
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {
    private val remember = ToolSpec(
        "remember",
        "Save a short note to on-device memory.",
        listOf(ToolParamSpec("note", ParamType.STRING, "The note to save.")),
        sideEffect = true,
    )
    private val templates = InMemoryTemplateStore(StarterTemplates.all)
    private val tools = listOf(remember, ToolSpec("get_time", "Current local date and time."))

    /** A scripted engine: the reply is given per call, so a test decides every token and tool call. */
    private class FakeEngine(private val script: List<ChatEvent>) : ChatEngine {
        override val id = EngineId.GEMMA
        var calls = 0
        var lastHistory: List<ChatMsg> = emptyList()
        var lastTools: List<ToolSpec> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
            stream(history, tools, TurnContext())

        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
            calls++
            lastHistory = history
            lastTools = tools
            script.forEach { emit(it) }
        }
    }

    private class FakeRunner : ToolRunner {
        val calls = mutableListOf<Pair<String, String>>()
        override suspend fun run(name: String, argumentsJson: String): String {
            calls += name to argumentsJson
            return "Saved"
        }
    }

    private fun compile(chain: Chain) = ChainCompiler.compile(chain, templates, tools)

    private fun loop(engine: ChatEngine, runner: ToolRunner, retriever: Retriever? = null) =
        AgentLoop(engine, tools, runner, retriever)

    @Test
    fun a_prompt_then_a_model_step_streams_and_finishes() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("hello "), ChatEvent.Token("Chi"), ChatEvent.Done))
        val chain = Chain("hello", "Hello", listOf(ChainStep.Prompt("p", "draft-note", mapOf("topic" to "tea")), ChainStep.Model("m")))
        val events = loop(engine, FakeRunner()).run(compile(chain), templates, emptyMap()).toList()

        assertEquals(listOf("p", "m"), events.filterIsInstance<AgentEvent.StepStarted>().map { it.step })
        assertEquals("hello Chi", events.filterIsInstance<AgentEvent.Token>().joinToString("") { it.text })
        assertEquals(AgentEvent.Done, events.last())
        assertTrue(engine.lastHistory.last().content, engine.lastHistory.last().content.contains("tea"))
    }

    @Test
    fun a_side_effect_tool_step_runs_through_the_app_runner_with_the_probe_as_its_argument() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("Buy oat milk."), ChatEvent.Done))
        val runner = FakeRunner()
        val chain = Chain(
            "draft-and-save",
            "Draft a note, then save it",
            listOf(
                ChainStep.Prompt("draft", "draft-note", mapOf("topic" to "milk")),
                ChainStep.Model("ask"),
                ChainStep.Tool("save", "remember", mapOf("note" to "[[probe]]")),
            ),
        )
        val events = loop(engine, runner).run(compile(chain), templates, emptyMap()).toList()

        assertEquals(listOf("remember" to "{\"note\":\"Buy oat milk.\"}"), runner.calls)
        val asked = events.filterIsInstance<AgentEvent.ToolAsked>().single()
        assertEquals("save", asked.step)
        assertEquals("Saved", events.filterIsInstance<AgentEvent.ToolRan>().single().output)
        assertEquals(AgentEvent.Done, events.last())
    }

    @Test
    fun a_tool_call_inside_a_model_stream_is_dispatched_once_with_its_result_reported() = runTest {
        val engine = FakeEngine(
            listOf(
                ChatEvent.ToolCall("c1", "get_time", "{}"),
                ChatEvent.Token("It is noon."),
                ChatEvent.Done,
            ),
        )
        val runner = FakeRunner()
        val chain = Chain("time", "Time", listOf(ChainStep.Model("m", tools = listOf("get_time"))))
        val events = loop(engine, runner).run(compile(chain), templates, emptyMap()).toList()

        assertEquals(listOf("get_time" to "{}"), runner.calls)
        assertEquals(listOf("get_time"), engine.lastTools.map { it.name })
        assertTrue(events.filterIsInstance<AgentEvent.ToolRan>().isNotEmpty())
        assertEquals("It is noon.", events.filterIsInstance<AgentEvent.Token>().joinToString("") { it.text })
    }

    @Test
    fun a_model_step_offers_only_the_tools_it_names() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("ok"), ChatEvent.Done))
        val chain = Chain("quiet", "Quiet", listOf(ChainStep.Model("m")))
        loop(engine, FakeRunner()).run(compile(chain), templates, emptyMap()).toList()
        assertTrue(engine.lastTools.isEmpty())
    }

    @Test
    fun the_turn_budget_caps_tool_calls_across_two_model_steps_of_one_run() = runTest {
        val calls = (1..7).map { ChatEvent.ToolCall("c$it", "get_time", "{}") }
        val engine = FakeEngine(calls + listOf(ChatEvent.Token("first"), ChatEvent.Done, ChatEvent.Token("second"), ChatEvent.Done))
        val runner = FakeRunner()
        val chain = Chain(
            "spin",
            "Spin",
            listOf(
                ChainStep.Model("m1", tools = listOf("get_time")),
                ChainStep.Model("m2", tools = listOf("get_time")),
            ),
        )
        val events = loop(engine, runner).run(compile(chain), templates, emptyMap()).toList()

        assertEquals(12, runner.calls.size)
        val limit = events.filterIsInstance<AgentEvent.ToolRan>().last().output
        assertTrue(limit, limit.contains("Tool call limit (12)"))
    }

    @Test
    fun a_denied_tool_is_reported_as_refused_not_ran() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Done))
        val runner = object : ToolRunner {
            override suspend fun run(name: String, argumentsJson: String): String = "Saved"
            override suspend fun runOnDevice(name: String, argumentsJson: String): String =
                "The user did not approve remember. It was NOT saved. Tell the user."
            override suspend fun runWithContext(name: String, argumentsJson: String, context: dev.lattice.edge.tools.ToolExecutionContext): String = run(name, argumentsJson)
        }
        val chain = Chain("c", "C", listOf(ChainStep.Tool("save", "remember", mapOf("note" to "[[probe]]"))))
        val events = loop(engine, runner).run(compile(chain), templates, mapOf("probe" to "milk")).toList()
        assertTrue(events.any { it is AgentEvent.ToolRefused })
        assertTrue(events.none { it is AgentEvent.ToolRan })
        assertTrue(events.last() is AgentEvent.ToolRefused)
    }

    @Test
    fun a_run_with_a_deadline_stops_a_hanging_engine() = runTest {
        val engine = object : ChatEngine {
            override val id = EngineId.GEMMA
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
                stream(history, tools, TurnContext())
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
                kotlinx.coroutines.delay(10_000)
                emit(ChatEvent.Done)
            }
        }
        val chain = Chain("h", "H", listOf(ChainStep.Model("m")))
        val events = loop(engine, FakeRunner()).run(compile(chain), templates, emptyMap(), deadlineMs = 100).toList()
        assertTrue(events.last() is AgentEvent.Failed)
        assertTrue((events.last() as AgentEvent.Failed).message.contains("timed out"))
    }

    @Test
    fun an_uncompiled_chain_emits_failed_and_runs_no_step() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("ok"), ChatEvent.Done))
        val chain = Chain("open", "Open", listOf(ChainStep.Prompt("draft", "draft-note")))
        val compiled = compile(chain)
        assertTrue(!compiled.ok)
        val events = loop(engine, FakeRunner()).run(compiled, templates, mapOf("probe" to "x")).toList()
        assertTrue(events.any { it is AgentEvent.Failed })
        assertTrue(events.none { it is AgentEvent.StepStarted })
    }

    @Test
    fun a_pending_approval_tool_step_does_not_finish_as_done() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Done))
        val runner = object : ToolRunner {
            override suspend fun run(name: String, argumentsJson: String): String =
                "PENDING_APPROVAL: tool=$name requestId=42 status=QUEUED receipt=r"
            override suspend fun runOnDevice(name: String, argumentsJson: String): String = run(name, argumentsJson)
            override suspend fun runWithContext(name: String, argumentsJson: String, context: dev.lattice.edge.tools.ToolExecutionContext): String = run(name, argumentsJson)
        }
        val chain = Chain("c", "C", listOf(ChainStep.Tool("save", "remember", mapOf("note" to "[[probe]]"))))
        val events = loop(engine, runner).run(compile(chain), templates, mapOf("probe" to "milk")).toList()
        val pending = events.filterIsInstance<AgentEvent.PendingApproval>().single()
        assertEquals(42L, pending.requestId)
        assertEquals("{\"note\":\"milk\"}", pending.arguments)
        assertTrue(events.none { it is AgentEvent.ToolRan })
        assertTrue(events.none { it == AgentEvent.Done })
    }

    @Test
    fun a_pending_approval_inside_a_model_stream_does_not_finish_as_done() = runTest {
        val engine = FakeEngine(
            listOf(
                ChatEvent.ToolCall("c1", "remember", "{\"note\":\"milk\"}"),
                ChatEvent.Token("Saved."),
                ChatEvent.Done,
            ),
        )
        val runner = object : ToolRunner {
            override suspend fun run(name: String, argumentsJson: String): String =
                "PENDING_APPROVAL: tool=$name requestId=7 status=QUEUED receipt=r"
            override suspend fun runOnDevice(name: String, argumentsJson: String): String = run(name, argumentsJson)
            override suspend fun runWithContext(name: String, argumentsJson: String, context: dev.lattice.edge.tools.ToolExecutionContext): String = run(name, argumentsJson)
        }
        val chain = Chain("draft-and-save", "Draft", listOf(ChainStep.Model("m", tools = listOf("remember"))))
        val events = loop(engine, runner).run(compile(chain), templates, emptyMap()).toList()
        val pending = events.filterIsInstance<AgentEvent.PendingApproval>().single()
        assertEquals(7L, pending.requestId)
        assertEquals("{\"note\":\"milk\"}", pending.arguments)
        val pendingIdx = events.indexOfFirst { it is AgentEvent.PendingApproval }
        assertTrue(pendingIdx >= 0)
        val afterPending = events.drop(pendingIdx + 1)
        assertTrue("Token after PendingApproval", afterPending.none { it is AgentEvent.Token })
        assertTrue("ToolRan after PendingApproval", afterPending.none { it is AgentEvent.ToolRan })
        assertTrue(events.none { it == AgentEvent.Done })
        assertTrue(events.none { it is AgentEvent.ToolRan })
    }

    @Test
    fun a_confirmation_denied_tool_call_inside_a_model_stream_fails_and_does_not_finish() = runTest {
        val engine = FakeEngine(
            listOf(
                ChatEvent.ToolCall("c1", "remember", "{\"note\":\"milk\"}"),
                ChatEvent.Token("Saved."),
                ChatEvent.Done,
            ),
        )
        val runner = object : ToolRunner {
            override suspend fun run(name: String, argumentsJson: String): String =
                "REFUSED (confirm/denied): user said no"
        }
        val chain = Chain("draft-and-save", "Draft", listOf(ChainStep.Model("m", tools = listOf("remember"))))
        val events = loop(engine, runner).run(compile(chain), templates, emptyMap()).toList()

        assertTrue(events.filterIsInstance<AgentEvent.ToolRefused>().isNotEmpty())
        assertTrue(events.filterIsInstance<AgentEvent.Failed>().isNotEmpty())
        assertTrue(events.none { it == AgentEvent.Done })
        assertTrue(events.none { it is AgentEvent.ToolRan })
        assertTrue(events.last() is AgentEvent.Failed)
    }

    @Test
    fun a_pending_marker_without_an_id_emits_no_pending_approval_and_fails() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Done))
        val runner = object : ToolRunner {
            override suspend fun run(name: String, argumentsJson: String): String =
                "PENDING_APPROVAL: tool=$name status=QUEUED receipt=r"
            override suspend fun runOnDevice(name: String, argumentsJson: String): String = run(name, argumentsJson)
            override suspend fun runWithContext(name: String, argumentsJson: String, context: dev.lattice.edge.tools.ToolExecutionContext): String = run(name, argumentsJson)
        }
        val chain = Chain("c", "C", listOf(ChainStep.Tool("save", "remember", mapOf("note" to "[[probe]]"))))
        val events = loop(engine, runner).run(compile(chain), templates, mapOf("probe" to "milk")).toList()
        assertTrue(events.none { it is AgentEvent.PendingApproval })
        assertTrue(events.any { it is AgentEvent.Failed })
        assertTrue(events.none { it == AgentEvent.Done })
    }

    @Test
    fun a_pending_marker_without_an_id_inside_a_model_stream_fails_without_pending() = runTest {
        val engine = FakeEngine(
            listOf(
                ChatEvent.ToolCall("c1", "remember", "{\"note\":\"milk\"}"),
                ChatEvent.Token("Saved."),
                ChatEvent.Done,
            ),
        )
        val runner = object : ToolRunner {
            override suspend fun run(name: String, argumentsJson: String): String =
                "PENDING_APPROVAL: tool=$name status=QUEUED receipt=r"
            override suspend fun runOnDevice(name: String, argumentsJson: String): String = run(name, argumentsJson)
            override suspend fun runWithContext(name: String, argumentsJson: String, context: dev.lattice.edge.tools.ToolExecutionContext): String = run(name, argumentsJson)
        }
        val chain = Chain("draft-and-save", "Draft", listOf(ChainStep.Model("m", tools = listOf("remember"))))
        val events = loop(engine, runner).run(compile(chain), templates, emptyMap()).toList()
        assertTrue(events.none { it is AgentEvent.PendingApproval })
        assertTrue(events.filterIsInstance<AgentEvent.Failed>().isNotEmpty())
        assertTrue(events.none { it == AgentEvent.Done })
    }
}
