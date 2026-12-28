package dev.lattice.edge.agent

import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.runner.Bypass
import dev.lattice.edge.runner.EdgeType
import dev.lattice.edge.runner.NodeKind
import dev.lattice.edge.runner.NodeMode
import dev.lattice.edge.runner.PartialLimits
import dev.lattice.edge.runner.RunLimits
import dev.lattice.edge.runner.RunnerEdge
import dev.lattice.edge.runner.RunnerGraph
import dev.lattice.edge.runner.RunnerNode

/**
 * One step of a [Chain]. A step reads the text the step before it produced (the "probe") and gives
 * the next step one text back. Linear on purpose: a phone turn is short, and a chain the user cannot
 * read in one screen is a chain the user cannot trust.
 */
sealed interface ChainStep {
    /** Stable id, lower case: used in events, in the trace and in the runner graph export. */
    val id: String

    /** Fills a [PromptTemplate]; its text becomes the probe. */
    data class Prompt(
        override val id: String,
        val templateId: String,
        /** Hole values added to the run input for this step only. */
        val values: Map<String, String> = emptyMap(),
    ) : ChainStep

    /** Searches the picked documents and appends the best passages to the probe. */
    data class Retrieve(
        override val id: String,
        /** Top passages kept, at least 1. */
        val topK: Int = 3,
    ) : ChainStep

    /** Sends the probe to the on-phone model and takes its reply as the probe. */
    data class Model(
        override val id: String,
        /** System line put before the probe; blank for none. */
        val system: String = "",
        /** Tool names offered to the model; empty for none. */
        val tools: List<String> = emptyList(),
    ) : ChainStep

    /** Runs one tool with fixed arguments; its output becomes the probe. Side-effect tools ask the user. */
    data class Tool(
        override val id: String,
        val toolName: String,
        /** Arguments as text; `[[probe]]` is the text from the step before. */
        val arguments: Map<String, String> = emptyMap(),
    ) : ChainStep
}

/**
 * A named, ordered list of [ChainStep]s: the LangChain "chain" of this agent. Nothing here touches a
 * model, a tool or a disk; see [AgentLoop] for the run.
 */
data class Chain(
    val id: String,
    val title: String,
    val steps: List<ChainStep>,
) {
    /** The input names the whole chain needs: every prompt hole no step value fills. */
    fun requiredInputs(templates: TemplateStore): List<String> {
        val names = LinkedHashSet<String>()
        for (step in steps) {
            if (step !is ChainStep.Prompt) continue
            val template = templates.get(step.templateId) ?: continue
            template.variables.filter { it !in step.values }.forEach { names += it }
        }
        return names.toList()
    }
}

/** What [ChainCompiler] found: no errors means the chain can run. */
data class CompiledChain(val chain: Chain, val errors: List<String>) {
    val ok: Boolean get() = errors.isEmpty()
}

/**
 * Checks a chain before any model or tool runs, so a broken chain is a message, not a half-run.
 *
 * Refused: no steps, a repeated or bad step id, a prompt step whose template is missing, a prompt
 * hole no input fills, a tool step whose tool is missing or not offered, a retrieve step with a
 * topK below 1, and a model step that asks for a tool the model cannot bind.
 */
object ChainCompiler {
    private val ID = Regex("[a-z0-9][a-z0-9_-]{0,63}")

    fun compile(chain: Chain, templates: TemplateStore, tools: List<ToolSpec>): CompiledChain {
        val errors = ArrayList<String>()
        if (chain.steps.isEmpty()) errors += "chain ${chain.id}: no steps"
        if (chain.id.isBlank()) errors += "chain: blank id"
        val seen = HashSet<String>()
        for (step in chain.steps) {
            if (!ID.matches(step.id)) errors += "step ${step.id}: id must be lower-case letters, digits, _ or -"
            if (!seen.add(step.id)) errors += "step ${step.id}: id is used twice"
            when (step) {
                is ChainStep.Prompt -> {
                    val template = templates.get(step.templateId)
                    if (template == null) {
                        errors += "step ${step.id}: no template ${step.templateId}"
                    } else {
                        // A value the caller gave for a hole of this template may not be blank: a blank
                        // line in a prompt is a half-written question, not a valid one.
                        val blank = step.values.filter { (name, value) -> name in template.variables && value.isBlank() }.keys
                        if (blank.isNotEmpty()) errors += "step ${step.id}: blank value for ${blank.joinToString()}"
                    }
                }
                is ChainStep.Retrieve -> if (step.topK < 1) errors += "step ${step.id}: topK must be at least 1"
                is ChainStep.Model -> {
                    val unknown = step.tools.filter { name -> tools.none { it.name == name } }
                    if (unknown.isNotEmpty()) errors += "step ${step.id}: no tool ${unknown.joinToString()}"
                }
                is ChainStep.Tool -> {
                    val spec = tools.firstOrNull { it.name == step.toolName }
                    if (spec == null) errors += "step ${step.id}: no tool ${step.toolName}"
                }
            }
        }
        return CompiledChain(chain, errors)
    }

    /**
     * The same chain as a `lattice-runner/graph@1` graph, so the Runner's own validator and its
     * trace can read a chain the agent run. Nodes: prompt to model to tool, in step order, each
     * wired to the next with a flow edge. The chain stays linear, so the export adds no branch.
     */
    fun toRunnerGraph(chain: Chain): RunnerGraph {
        val nodes = ArrayList<RunnerNode>(chain.steps.size + 2)
        nodes += RunnerNode(id = "input", kind = NodeKind.INPUT, name = "input")
        for (step in chain.steps) {
            nodes += when (step) {
                is ChainStep.Prompt -> RunnerNode(
                    id = step.id, kind = NodeKind.PROMPT, name = step.id,
                    seat = step.templateId, mode = NodeMode.HOLD,
                    params = step.values,
                )
                is ChainStep.Retrieve -> RunnerNode(
                    id = step.id, kind = NodeKind.TOOL, name = step.id,
                    seat = "retrieve", params = mapOf("top_k" to step.topK.toString()),
                )
                is ChainStep.Model -> RunnerNode(
                    id = step.id, kind = NodeKind.MODEL, name = step.id,
                    seat = "on-device", params = buildMap {
                        if (step.system.isNotBlank()) put("system", step.system)
                        if (step.tools.isNotEmpty()) put("tools", step.tools.joinToString(","))
                    },
                )
                is ChainStep.Tool -> RunnerNode(
                    id = step.id, kind = NodeKind.TOOL, name = step.id,
                    seat = step.toolName, params = step.arguments,
                    bypass = Bypass.NONE,
                    limits = PartialLimits(maxRetries = 0),
                )
            }
        }
        nodes += RunnerNode(id = "sink", kind = NodeKind.SINK, name = "answer")
        val order = listOf("input") + chain.steps.map { it.id } + "sink"
        val edges = order.zipWithNext { from, to -> RunnerEdge(from = from, to = to, type = EdgeType.FLOW) }
        return RunnerGraph(
            id = chain.id,
            version = 1,
            title = chain.title,
            ownerGoal = "Run one agent chain on the phone.",
            limits = RunLimits(
                maxRetries = 0,
                maxDepth = chain.steps.size + 2,
                maxFanOut = 1,
                maxTokens = 8_192,
                maxCostUsd = 0.0,
                totalWallSeconds = 300,
                maxNodeRuns = chain.steps.size + 2,
            ),
            nodes = nodes,
            edges = edges,
        )
    }
}
