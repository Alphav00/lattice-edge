package dev.lattice.edge.runner

/**
 * What one host can run. A node whose needs are not all here fails the check: the Runner never
 * swaps a cloud model in for an on-device one, because that would move private data off the phone.
 */
data class HostProfile(val name: String, val capabilities: Set<String>) {
    companion object {
        const val MODEL_ON_DEVICE = "model.on_device"
        const val MODEL_NANO = "model.nano"
        const val MODEL_CLOUD = "model.cloud"
        const val TOOLS = "tools"
        const val MCP = "mcp"
        const val DECIDE = "decide"
        const val HUMAN = "human"
        const val SCREEN = "screen"
        const val FILES = "files"
        const val DISCORD_HANDOFF = "discord_handoff"

        /** Proposed host profiles from the design doc, section 4. */
        val PIXEL = HostProfile("pixel", setOf(MODEL_ON_DEVICE, MODEL_NANO, TOOLS, DECIDE, SCREEN, HUMAN))
        val PC = HostProfile("pc", setOf(MODEL_CLOUD, TOOLS, MCP, FILES, HUMAN))
        val GOLDEN = HostProfile("golden", setOf(MODEL_CLOUD, MCP, DISCORD_HANDOFF))

        fun named(name: String): HostProfile? = listOf(PIXEL, PC, GOLDEN).firstOrNull { it.name == name }
    }
}

/**
 * Checks a loaded graph before any node runs. The checks are structural (shape, limits, pins) and,
 * when a host is given, whether that host can run every node. Every problem is reported at once.
 */
object GraphValidator {
    val MODEL_ROUTES = mapOf(
        "on_device" to HostProfile.MODEL_ON_DEVICE,
        "nano" to HostProfile.MODEL_NANO,
        "cloud" to HostProfile.MODEL_CLOUD,
    )

    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun validate(graph: RunnerGraph, host: HostProfile? = null): List<GraphProblem> {
        val problems = mutableListOf<GraphProblem>()
        val ids = graph.nodes.map { it.id }
        ids.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.forEach {
            problems += GraphProblem(ProblemCode.DUPLICATE_NODE, "Node id \"$it\" is used more than once.")
        }
        val byId = graph.nodeById

        if (graph.nodes.size > graph.limits.maxNodeRuns) {
            problems += GraphProblem(
                ProblemCode.TOO_MANY_NODES,
                "The graph has ${graph.nodes.size} nodes but max_node_runs is ${graph.limits.maxNodeRuns}, so it could never finish.",
            )
        }

        val goodEdges = graph.edges.filter { edge ->
            val missing = listOf(edge.from, edge.to).filter { it !in byId }
            missing.forEach {
                problems += GraphProblem(ProblemCode.DANGLING_EDGE, "An edge ${edge.from} -> ${edge.to} names node \"$it\", which does not exist.")
            }
            missing.isEmpty()
        }

        checkEdgeLabels(goodEdges, byId, problems)
        checkFanOut(graph, goodEdges, problems)
        checkCycles(graph, goodEdges, problems)
        checkEnds(graph, goodEdges, problems)
        graph.nodes.forEach { checkNode(it, graph.limits, problems) }
        if (host != null) checkHost(graph, host, problems)
        return problems
    }

    /** The capabilities a node needs: what it declares, plus what its kind implies. */
    fun effectiveNeeds(node: RunnerNode): Set<String> {
        val implied = when (node.kind) {
            NodeKind.MODEL -> setOfNotNull(MODEL_ROUTES[node.params["route"]])
            NodeKind.TOOL -> setOf(HostProfile.TOOLS)
            NodeKind.DECIDE -> setOf(HostProfile.DECIDE)
            NodeKind.HUMAN -> setOf(HostProfile.HUMAN)
            else -> emptySet()
        }
        return node.needs + implied
    }

    private fun checkEdgeLabels(edges: List<RunnerEdge>, byId: Map<String, RunnerNode>, problems: MutableList<GraphProblem>) {
        edges.groupBy { it.from }.forEach { (from, out) ->
            val isBranch = byId[from]?.kind == NodeKind.BRANCH
            if (isBranch) {
                out.filter { it.label.isNullOrBlank() }.forEach {
                    problems += GraphProblem(ProblemCode.BRANCH_EDGE_UNLABELLED, "Branch \"$from\" has an edge to \"${it.to}\" with no label.")
                }
                out.mapNotNull { it.label }.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.forEach {
                    problems += GraphProblem(ProblemCode.DUPLICATE_BRANCH_LABEL, "Branch \"$from\" uses label \"$it\" twice.")
                }
            } else {
                out.filter { it.label != null }.forEach {
                    problems += GraphProblem(
                        ProblemCode.EDGE_LABEL_NOT_ON_BRANCH,
                        "Edge $from -> ${it.to} has a label, but only branch nodes pick an edge by label.",
                    )
                }
            }
        }
    }

    private fun checkFanOut(graph: RunnerGraph, edges: List<RunnerEdge>, problems: MutableList<GraphProblem>) {
        edges.groupBy { it.from }.forEach { (from, out) ->
            val node = graph.nodeById[from] ?: return@forEach
            val cap = node.limits.maxFanOut ?: graph.limits.maxFanOut
            if (node.kind != NodeKind.BRANCH && out.size > cap) {
                problems += GraphProblem(ProblemCode.FAN_OUT, "Node \"$from\" fans out to ${out.size} nodes; max_fan_out is $cap.")
            }
        }
    }

    /** Graphs must be acyclic. Repetition lives only inside a loop node, which runs a pinned body graph. */
    private fun checkCycles(graph: RunnerGraph, edges: List<RunnerEdge>, problems: MutableList<GraphProblem>) {
        val next = edges.groupBy({ it.from }, { it.to })
        val state = HashMap<String, Int>() // 1 = on the current path, 2 = done
        val reported = HashSet<String>()
        fun visit(id: String, path: ArrayDeque<String>) {
            state[id] = 1
            path.addLast(id)
            for (to in next[id].orEmpty()) {
                when (state[to]) {
                    1 -> {
                        val cycle = path.toList().dropWhile { it != to } + to
                        if (reported.add(cycle.toSet().sorted().joinToString())) {
                            problems += GraphProblem(
                                ProblemCode.CYCLE,
                                "The graph loops: ${cycle.joinToString(" -> ")}. Put repeated steps in a loop node instead.",
                            )
                        }
                    }
                    null -> visit(to, path)
                }
            }
            path.removeLast()
            state[id] = 2
        }
        graph.nodes.forEach { if (state[it.id] == null) visit(it.id, ArrayDeque()) }
    }

    private fun checkEnds(graph: RunnerGraph, edges: List<RunnerEdge>, problems: MutableList<GraphProblem>) {
        val inputs = graph.nodes.filter { it.kind == NodeKind.INPUT }
        if (inputs.isEmpty()) problems += GraphProblem(ProblemCode.NO_INPUT, "The graph has no input node, so it has nowhere to start.")
        if (graph.nodes.none { it.kind == NodeKind.OUTPUT }) {
            problems += GraphProblem(ProblemCode.NO_OUTPUT, "The graph has no output node, so a run has no result.")
        }
        if (inputs.isEmpty()) return
        val next = edges.groupBy({ it.from }, { it.to })
        val seen = HashSet<String>()
        val queue = ArrayDeque(inputs.map { it.id })
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (seen.add(id)) queue.addAll(next[id].orEmpty())
        }
        graph.nodes.filter { it.id !in seen }.forEach {
            problems += GraphProblem(ProblemCode.UNREACHABLE, "Node \"${it.id}\" cannot be reached from any input node.")
        }
    }

    private fun checkNode(node: RunnerNode, limits: RunLimits, problems: MutableList<GraphProblem>) {
        if (!limits.allowsWithin(node.limits)) {
            problems += GraphProblem(ProblemCode.NODE_LIMIT_LOOSER, "Node \"${node.id}\" sets a limit above the graph's. Node limits may only tighten.")
        }
        when (node.kind) {
            NodeKind.MODEL -> if (node.params["route"] !in MODEL_ROUTES) {
                problems += GraphProblem(
                    ProblemCode.BAD_ROUTE,
                    "Model node \"${node.id}\" needs params.route set to one of ${MODEL_ROUTES.keys.joinToString()}.",
                )
            }
            NodeKind.TOOL -> if (node.params["name"].isNullOrBlank()) {
                problems += GraphProblem(ProblemCode.MISSING_FIELD, "Tool node \"${node.id}\" needs params.name, the tool to call.")
            }
            NodeKind.SUBGRAPH -> checkPin(node, "graph_id", "sha256", problems)
            NodeKind.LOOP -> {
                checkPin(node, "body", "body_sha256", problems)
                val max = node.params["max_iterations"]?.toIntOrNull()
                if (max == null || max < 1 || max > limits.maxNodeRuns) {
                    problems += GraphProblem(
                        ProblemCode.LOOP_UNBOUNDED,
                        "Loop \"${node.id}\" needs params.max_iterations from 1 to ${limits.maxNodeRuns} (max_node_runs).",
                    )
                }
            }
            else -> Unit
        }
    }

    private fun checkPin(node: RunnerNode, idKey: String, shaKey: String, problems: MutableList<GraphProblem>) {
        val sha = node.params[shaKey]
        if (node.params[idKey].isNullOrBlank() || sha == null || !SHA256.matches(sha)) {
            problems += GraphProblem(
                ProblemCode.SUBGRAPH_UNPINNED,
                "Node \"${node.id}\" must name params.$idKey and pin it with params.$shaKey (64 lowercase hex).",
            )
        }
    }

    private fun checkHost(graph: RunnerGraph, host: HostProfile, problems: MutableList<GraphProblem>) {
        graph.nodes.forEach { node ->
            val missing = effectiveNeeds(node) - host.capabilities
            if (missing.isNotEmpty()) {
                problems += GraphProblem(
                    ProblemCode.MISSING_CAPABILITY,
                    "Host \"${host.name}\" cannot run node \"${node.id}\": it lacks ${missing.sorted().joinToString()}.",
                )
            }
        }
    }
}
