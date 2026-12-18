package dev.lattice.edge.runner

/** What the advocate says about one step. It can allow, pause for Chi, or refuse. Never approve for her. */
enum class Verdict { ALLOW, ASK, REFUSE }

/** The state a step would reach in a dry run, from the design doc's 3.3 state machine. */
enum class SimState { DONE, HELD_FOR_COPY_OUT, AWAITING_APPROVAL, BYPASSED, MUTED, SKIPPED }

data class SimStep(val nodeId: String, val state: SimState, val verdict: Verdict, val reasons: List<String>)

data class SimulationReport(val steps: List<SimStep>, val graphFindings: List<String>, val graphVerdict: Verdict) {
    val verdict: Verdict get() = (steps.map { it.verdict } + graphVerdict).maxBy { it.ordinal }
}

/**
 * Chi's standing rules as the advocate applies them. Each comes from a rule Chi already set
 * (project memory and the operating contract); none is the Runner's own invention.
 */
data class AdvocateRules(
    /** Private data never goes to a cloud seat (privacy rule, picture turns never cloud). */
    val privateStaysOnDevice: Boolean = true,
    /** A send, post, spend or delete needs a gate or human node before it (recorded approval). */
    val sideEffectsNeedGate: Boolean = true,
    /** Fat-tail branches always ask; they are never auto-approved (design doc 3.4). */
    val fatTailAlwaysAsks: Boolean = true,
)

/**
 * The advocate's dry run: walks the graph in Kahn order, applies [AdvocateRules] and the graph's
 * limits to every step, and runs nothing. A graph that fails validation is not simulated.
 */
object Advocate {
    private val CLOUD_SEATS = setOf("cloud")

    fun simulate(graph: RunnerGraph, rules: AdvocateRules = AdvocateRules()): SimulationReport {
        val order = GraphValidator.topologicalOrder(graph)
            ?: return SimulationReport(emptyList(), listOf("The graph has a cycle; fix it before a dry run."), Verdict.REFUSE)
        val incoming = graph.forwardEdges.groupBy { it.to }
        val parents = graph.forwardEdges.groupBy({ it.to }, { it.from })
        val tainted = HashSet<String>()
        val guarded = HashSet<String>()
        val blocked = HashSet<String>()
        val steps = mutableListOf<SimStep>()

        for (id in order) {
            val node = graph.nodeById.getValue(id)
            val ups = parents[id].orEmpty()
            val reasons = mutableListOf<String>()
            var verdict = Verdict.ALLOW

            if (node.params["private"] == "true" || ups.any { it in tainted }) tainted += id
            if (ups.isNotEmpty() && ups.all { it in guarded }) guarded += id
            if (node.kind == NodeKind.GATE || node.kind == NodeKind.HUMAN) guarded += id

            if (ups.isNotEmpty() && ups.all { it in blocked }) {
                blocked += id
                steps += SimStep(id, SimState.SKIPPED, Verdict.ALLOW, listOf("Every input is muted, so this step never runs."))
                continue
            }
            if (node.bypass == Bypass.MUTED) {
                blocked += id
                steps += SimStep(id, SimState.MUTED, Verdict.ALLOW, listOf("Muted: steps that depend only on it are skipped."))
                continue
            }

            if (rules.privateStaysOnDevice && id in tainted && node.mode == NodeMode.TRANSMIT && node.seat in CLOUD_SEATS) {
                verdict = Verdict.REFUSE
                reasons += "Private data reaches this step and it would send it to a cloud seat."
            }
            if (rules.sideEffectsNeedGate && node.params["side_effect"] == "true" && id !in guarded) {
                verdict = maxOf(verdict, Verdict.ASK)
                reasons += "It has side effects and no gate or human step comes before it on every path. Add a gate."
            }
            if (rules.fatTailAlwaysAsks && incoming[id].orEmpty().any { it.type == EdgeType.FAT_TAIL }) {
                verdict = maxOf(verdict, Verdict.ASK)
                reasons += "It is reached by a fat-tail branch, which always waits for Chi."
            }

            val state = when {
                node.bypass == Bypass.BYPASS -> SimState.BYPASSED
                node.kind == NodeKind.GATE || node.kind == NodeKind.HUMAN -> SimState.AWAITING_APPROVAL
                node.mode == NodeMode.HOLD && node.kind in setOf(NodeKind.MODEL, NodeKind.TOOL, NodeKind.DECIDE) -> SimState.HELD_FOR_COPY_OUT
                verdict == Verdict.ASK -> SimState.AWAITING_APPROVAL
                else -> SimState.DONE
            }
            steps += SimStep(id, state, verdict, reasons)
        }

        val findings = mutableListOf<String>()
        var graphVerdict = Verdict.ALLOW
        val worstRuns = graph.nodes.size + graph.edges.filter { it.isLoop }.sumOf { loop ->
            (loop.budget?.maxIterations ?: 0) * loopBody(graph, loop).size
        }
        if (worstRuns > graph.limits.maxNodeRuns) {
            graphVerdict = Verdict.REFUSE
            findings += "Worst case is $worstRuns node runs with every loop at its budget; max_node_runs is ${graph.limits.maxNodeRuns}."
        }
        val declaredTokens = graph.nodes.sumOf { it.limits.maxTokens ?: 0L }
        if (declaredTokens > graph.limits.maxTokens) {
            graphVerdict = maxOf(graphVerdict, Verdict.ASK)
            findings += "Node token budgets add up to $declaredTokens, above the graph's ${graph.limits.maxTokens}; the run can stop early."
        }
        return SimulationReport(steps, findings, graphVerdict)
    }

    /** The nodes a loop-back repeats: on a forward path from its header (target) to its source. */
    fun loopBody(graph: RunnerGraph, loop: RunnerEdge): Set<String> {
        if (loop.from == loop.to) return setOf(loop.from)
        val next = graph.forwardEdges.groupBy({ it.from }, { it.to })
        val prev = graph.forwardEdges.groupBy({ it.to }, { it.from })
        fun walk(start: String, step: Map<String, List<String>>): Set<String> {
            val seen = HashSet<String>()
            val queue = ArrayDeque(listOf(start))
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                if (seen.add(id)) queue.addAll(step[id].orEmpty())
            }
            return seen
        }
        return walk(loop.to, next) intersect walk(loop.from, prev)
    }
}
