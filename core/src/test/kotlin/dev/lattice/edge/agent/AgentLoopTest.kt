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
    fun a_second_run_of_the_same_loop_gets_a_fresh_budget() = runTest {
        val calls = (1..12).map { ChatEvent.ToolCall("c$it", "get_time", "{}") }
        val engine = FakeEngine(calls + listOf(ChatEvent.Token("done"), ChatEvent.Done))
        val runner = FakeRunner()
        val chain = Chain("spin", "Spin", listOf(ChainStep.Model("m", tools = listOf("get_time"))))
        val compiled = compile(chain)
        val loop = loop(engine, runner)
        loop.run(compiled, templates, emptyMap()).toList()
        assertEquals(12, runner.calls.size)
        loop.run(compiled, templates, emptyMap()).toList()
        assertEquals(24, runner.calls.size)
    }

    @Test
    fun an_explicit_tool_step_spends_the_same_turn_budget() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("draft"), ChatEvent.Done))
        val runner = FakeRunner()
        val steps = listOf(ChainStep.Prompt("p", "draft-note", mapOf("topic" to "x")), ChainStep.Model("m")) +
            (1..13).map { ChainStep.Tool("t$it", "get_time") }
        val events = loop(engine, runner).run(compile(Chain("many", "Many", steps)), templates, emptyMap()).toList()

        assertEquals(12, runner.calls.size)
        val last = events.filterIsInstance<AgentEvent.ToolRan>().last().output
        assertTrue(last, last.contains("Tool call limit (12)"))
    }

    @Test
    fun an_engine_error_stops_the_run_after_the_failure_and_before_done() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Error("model failed")))
        val chain = Chain("bad", "Bad", listOf(ChainStep.Model("m")))
        val events = loop(engine, FakeRunner()).run(compile(chain), templates, emptyMap()).toList()

        assertEquals(AgentEvent.Failed("m", "model failed"), events.last())
        assertTrue(events.none { it == AgentEvent.Done })
    }

    @Test
    fun a_broken_chain_never_reaches_the_model_or_a_tool() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("x"), ChatEvent.Done))
        val runner = FakeRunner()
        val chain = Chain("bad", "Bad", listOf(ChainStep.Tool("t", "no-such-tool")))
        val events = loop(engine, runner).run(compile(chain), templates, emptyMap()).toList()

        assertEquals(0, engine.calls)
        assertTrue(runner.calls.isEmpty())
        assertTrue(events.single() is AgentEvent.Failed)
    }

    @Test
    fun a_prompt_hole_no_input_fills_fails_the_step() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("x"), ChatEvent.Done))
        val chain = Chain("q", "Q", listOf(ChainStep.Prompt("p", "notes-answer"), ChainStep.Model("m")))
        val events = loop(engine, FakeRunner()).run(compile(chain), templates, mapOf("question" to "salt?"))
            .toList()

        assertEquals(0, engine.calls)
        val failed = events.filterIsInstance<AgentEvent.Failed>().single()
        assertTrue(failed.message, failed.message.contains("notes"))
    }

    @Test
    fun a_retrieve_step_puts_the_sources_in_front_of_the_model() = runTest {
        val doc = Document("d1", "bread.txt", "Bread needs 10 g salt. The oven heats for ten minutes.")
        val retriever = Retriever(Embedder { text ->
            if ("salt" in text.lowercase()) floatArrayOf(1f, 0f) else floatArrayOf(0f, 1f)
        })
        retriever.indexDocuments(listOf(doc))
        val engine = FakeEngine(listOf(ChatEvent.Token("10 g [bread.txt part 1]"), ChatEvent.Done))
        val chain = Chain(
            "ask-doc",
            "Ask a document",
            listOf(ChainStep.Prompt("q", "notes-answer"), ChainStep.Retrieve("find", topK = 1), ChainStep.Model("m")),
            inputs = listOf("question", "notes"),
        )
        val events = loop(engine, FakeRunner(), retriever)
            .run(compile(chain), templates, mapOf("question" to "how much salt", "notes" to "none"))
            .toList()

        assertEquals(1, events.filterIsInstance<AgentEvent.Retrieved>().single().count)
        val prompt = engine.lastHistory.last().content
        assertTrue(prompt, prompt.contains("[source bread.txt part 1]"))
        assertTrue(prompt, prompt.contains("10 g salt"))
        assertEquals(AgentEvent.Done, events.last())
    }

    @Test
    fun a_prompt_step_can_take_the_text_of_the_tool_step_before_it() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("10 g [bread note]"), ChatEvent.Done))
        val runner = FakeRunner()
        val chain = Chain(
            "notes",
            "Notes",
            listOf(
                ChainStep.Tool("recall", "get_time", mapOf("query" to "[[probe]]")),
                ChainStep.Prompt("fill", "notes-answer", mapOf("notes" to "[[probe]]")),
                ChainStep.Model("ask"),
            ),
            inputs = listOf("question"),
        )
        val events = loop(engine, runner)
            .run(compile(chain), templates, mapOf("question" to "how much salt"))
            .toList()

        assertEquals(listOf("get_time" to "{\"query\":\"how much salt\"}"), runner.calls)
        val prompt = engine.lastHistory.last().content
        assertTrue(prompt, prompt.contains("Notes:\nSaved"))
        assertTrue(prompt, prompt.contains("Question: how much salt"))
        assertEquals(AgentEvent.Done, events.last())
    }

    @Test
    fun a_retrieve_step_with_no_documents_fails_instead_of_answering_from_nowhere() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("invented"), ChatEvent.Done))
        val retriever = Retriever(Embedder { null })
        val chain = Chain("ask-doc", "Ask a document", listOf(ChainStep.Retrieve("find"), ChainStep.Model("m")))
        val events = loop(engine, FakeRunner(), retriever).run(compile(chain), templates, emptyMap()).toList()

        assertEquals(0, engine.calls)
        assertTrue(events.last() is AgentEvent.Failed)
    }

    @Test
    fun the_conversation_summary_reaches_the_model_as_a_context_block() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Token("ok"), ChatEvent.Done))
        val conversation = (1..12).flatMap { i ->
            listOf(ChatMsg(Role.USER, "q$i"), ChatMsg(Role.ASSISTANT, "a$i"))
        }
        val chain = Chain("c", "C", listOf(ChainStep.Model("m")))
        loop(engine, FakeRunner()).run(compile(chain), templates, mapOf("probe" to "next"), conversation).toList()

        assertEquals(Role.SYSTEM, engine.lastHistory.first().role)
        assertTrue(engine.lastHistory.first().summary)
        assertEquals(14, engine.lastHistory.size)
        assertEquals(Role.USER, engine.lastHistory.last().role)
        assertEquals("next", engine.lastHistory.last().content)
    }

    @Test
    fun a_denied_tool_is_reported_as_refused_not_ran() = runTest {
        val engine = FakeEngine(listOf(ChatEvent.Done))
        val runner = object : ToolRunner {
            override suspend fun run(name: String, argumentsJson: String): String = "Saved"
            override suspend fun runOnDevice(name: String, argumentsJson: String): String =
                "The user did not approve remember. It was NOT done. Tell the user."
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
            override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>): Flow<ChatEvent> =
                stream(history, tools, TurnContext())
            override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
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
}
