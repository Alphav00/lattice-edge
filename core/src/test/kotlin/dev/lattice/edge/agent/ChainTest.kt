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
    fun a_prompt_hole_no_input_fills_is_refused() {
        val chain = Chain("open", "Open", listOf(ChainStep.Prompt("draft", "draft-note")))
        val errors = ChainCompiler.compile(chain, templates, tools).errors
        assertTrue(errors.toString(), errors.any { it.contains("unfilled hole topic") })
    }

    @Test
    fun a_good_chain_with_declared_inputs_compiles() {
        val chain = Chain("open", "Open", listOf(ChainStep.Prompt("draft", "draft-note")), inputs = listOf("topic"))
        val compiled = ChainCompiler.compile(chain, templates, tools)
        assertTrue(compiled.errors.toString(), compiled.ok)
    }
}
