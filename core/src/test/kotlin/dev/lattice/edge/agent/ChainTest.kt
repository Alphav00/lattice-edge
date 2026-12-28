package dev.lattice.edge.agent

import dev.lattice.edge.model.ParamType
import dev.lattice.edge.model.ToolParamSpec
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.runner.GRAPH_FORMAT
import dev.lattice.edge.runner.NodeKind
import dev.lattice.edge.runner.RunnerGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChainTest {
    private val templates = InMemoryTemplateStore(StarterTemplates.all)
    private val tools = listOf(
        ToolSpec(
            "remember",
            "Save a short note to on-device memory.",
            listOf(ToolParamSpec("note", ParamType.STRING, "The note to save.")),
            sideEffect = true,
        ),
        ToolSpec("get_time", "Current local date and time."),
    )

    private val draft = Chain(
        id = "draft-and-save",
        title = "Draft a note, then save it",
        steps = listOf(
            ChainStep.Prompt("draft", "draft-note", mapOf("topic" to "groceries")),
            ChainStep.Model("ask", tools = emptyList()),
            ChainStep.Tool("save", "remember", mapOf("note" to "[[probe]]")),
        ),
    )

    @Test
    fun a_good_chain_compiles_with_no_errors() {
        val compiled = ChainCompiler.compile(draft, templates, tools)
        assertTrue(compiled.errors.toString(), compiled.ok)
        assertEquals(listOf("draft", "ask", "save"), compiled.chain.steps.map { it.id })
    }

    @Test
    fun required_inputs_leave_out_values_the_step_itself_fills() {
        assertEquals(emptyList<String>(), draft.requiredInputs(templates))
        val open = draft.copy(steps = listOf(ChainStep.Prompt("draft", "draft-note")))
        assertEquals(listOf("topic"), open.requiredInputs(templates))
    }

    @Test
    fun an_empty_chain_is_refused() {
        val errors = ChainCompiler.compile(Chain("empty", "Empty", emptyList()), templates, tools).errors
        assertTrue(errors.toString(), errors.any { it.contains("no steps") })
    }

    @Test
    fun a_repeated_or_bad_step_id_is_refused() {
        val chain = draft.copy(
            steps = listOf(
                ChainStep.Prompt("draft", "draft-note", mapOf("topic" to "x")),
                ChainStep.Model("draft"),
                ChainStep.Model("Bad Id"),
            ),
        )
        val errors = ChainCompiler.compile(chain, templates, tools).errors
        assertTrue(errors.toString(), errors.any { it.contains("used twice") })
        assertTrue(errors.toString(), errors.any { it.contains("id must be") })
    }

    @Test
    fun an_unknown_template_a_blank_value_and_an_unknown_tool_are_refused() {
        val chain = draft.copy(
            steps = listOf(
                ChainStep.Prompt("p", "no-such-template"),
                ChainStep.Prompt("q", "draft-note", mapOf("topic" to " ")),
                ChainStep.Model("m", tools = listOf("weather_lookup")),
                ChainStep.Tool("t", "no-such-tool"),
            ),
        )
        val errors = ChainCompiler.compile(chain, templates, tools).errors
        assertTrue(errors.toString(), errors.any { it.contains("no template no-such-template") })
        assertTrue(errors.toString(), errors.any { it.contains("blank value for topic") })
        assertTrue(errors.toString(), errors.any { it.contains("no tool weather_lookup") })
        assertTrue(errors.toString(), errors.any { it.contains("no tool no-such-tool") })
    }

    @Test
    fun a_retrieve_step_needs_a_positive_top_k() {
        val chain = Chain("r", "R", listOf(ChainStep.Retrieve("find", topK = 0)))
        val errors = ChainCompiler.compile(chain, templates, tools).errors
        assertTrue(errors.toString(), errors.any { it.contains("topK must be at least 1") })
    }

    @Test
    fun the_runner_graph_export_is_linear_with_a_source_and_a_sink() {
        val graph: RunnerGraph = ChainCompiler.toRunnerGraph(draft)
        assertEquals(GRAPH_FORMAT, "lattice-runner/graph@1")
        assertEquals(listOf("input", "draft", "ask", "save", "sink"), graph.nodes.map { it.id })
        assertEquals(NodeKind.PROMPT, graph.nodeById.getValue("draft").kind)
        assertEquals(NodeKind.MODEL, graph.nodeById.getValue("ask").kind)
        assertEquals(NodeKind.TOOL, graph.nodeById.getValue("save").kind)
        assertEquals(4, graph.edges.size)
        assertTrue(graph.edges.all { it.from in graph.nodeById && it.to in graph.nodeById })
        assertEquals(1, graph.limits.maxFanOut)
        assertEquals(0.0, graph.limits.maxCostUsd, 0.0)
    }
}
