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

        /** Proposed host profiles (design addendum, section 4). */
        val PIXEL = HostProfile("pixel", setOf(MODEL_ON_DEVICE, MODEL_NANO, TOOLS, DECIDE, SCREEN, HUMAN))
        val PC = HostProfile("pc", setOf(MODEL_CLOUD, TOOLS, MCP, FILES, DECIDE, HUMAN))
        val GOLDEN = HostProfile("golden", setOf(MODEL_CLOUD, MCP, DISCORD_HANDOFF))

        fun named(name: String): HostProfile? = listOf(PIXEL, PC, GOLDEN).firstOrNull { it.name == name }
    }
}

/**
 * Checks a loaded graph before any node runs (Sprint 0 of the design doc). Forward edges must form a
 * DAG: Kahn's algorithm emits every node or the exact cycle path is named. Loop-back and rumination
 * edges are budgeted constructs and are left out of that check. Every problem is reported at once.
 */
object GraphValidator {
    /** Model seats and the capability each needs when the node transmits. */
    val MODEL_SEATS = mapOf(
        "on_device" to HostProfile.MODEL_ON_DEVICE,
        "nano" to HostProfile.MODEL_NANO,
        "cloud" to HostProfile.MODEL_CLOUD,
    )

    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun validate(graph: RunnerGraph, host: HostProfile? = null): List<GraphProblem> {
        val problems = mutableListOf<GraphProblem>()
        graph.nodes.map { it.id }.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.forEach {
            problems += GraphProblem(ProblemCode.DUPLICATE_NODE, "Node id \"$it\" is used more than once.")
        }
        if (graph.nodes.size > graph.limits.maxNodeRuns) {
            problems += GraphProblem(
                ProblemCode.TOO_MANY_NODES,
                "The graph has ${graph.nodes.size} nodes but max_node_runs is ${graph.limits.maxNodeRuns}, so it could never finish.",
            )
        }
        val byId = graph.nodeById
        val edges = graph.edges.filter { edge ->
            val missing = listOf(edge.from, edge.to).distinct().filter { it !in byId }
            missing.forEach {
                problems += GraphProblem(ProblemCode.DANGLING_EDGE, "An edge ${edge.from} -> ${edge.to} names node \"$it\", which does not exist.")
            }
            missing.isEmpty()
        }
        val forward = edges.filterNot { it.isLoop }

        checkBranches(forward, byId, problems)
        checkFanOut(graph, forward, problems)
        val acyclic = checkCycles(graph, forward, problems)
        checkEnds(graph, forward, edges, problems)
        edges.forEach { checkEdge(it, graph, forward, acyclic, problems) }
        graph.nodes.forEach { checkNode(it, graph.limits, problems) }
        if (host != null) checkHost(graph, host, problems)
        return problems
    }

    /**
     * The capabilities a node needs: what it declares, plus what its kind and mode imply. A node on
     * hold needs a person to copy its prompt out, so it is portable to any host with a person on it.
     */
    fun effectiveNeeds(node: RunnerNode): Set<String> {
        val worker = node.kind == NodeKind.MODEL || node.kind == NodeKind.TOOL || node.kind == NodeKind.DECIDE
        val implied = when {
            node.kind == NodeKind.GATE || node.kind == NodeKind.HUMAN -> setOf(HostProfile.HUMAN)
            worker && node.mode == NodeMode.HOLD -> setOf(HostProfile.HUMAN)
            node.kind == NodeKind.MODEL -> setOfNotNull(MODEL_SEATS[node.seat])
            node.kind == NodeKind.TOOL -> setOf(HostProfile.TOOLS)
            node.kind == NodeKind.DECIDE -> setOf(HostProfile.DECIDE)
            else -> emptySet()
        }
        return node.needs + implied
    }

    /**
     * Spec v1.3.1 order "<" (T27): Kahn over forward edges, always popping the ready node with the
     * smallest file index. Null when a cycle stops it.
     */
    fun minHeapOrder(graph: RunnerGraph): List<String>? {
        val index = graph.nodes.withIndex().associate { (i, n) -> n.id to i }
        // Fail closed (Sprint 5 audit): a dangling edge means there is no order, not a quietly shorter one.
        if (graph.forwardEdges.any { it.from !in index || it.to !in index }) return null
        val forward = graph.forwardEdges
        val indegree = index.keys.associateWith { 0 }.toMutableMap()
        forward.forEach { indegree[it.to] = indegree.getValue(it.to) + 1 }
        val next = forward.groupBy({ it.from }, { it.to })
        val ready = java.util.PriorityQueue<String>(compareBy { index.getValue(it) })
        ready.addAll(indegree.filterValues { it == 0 }.keys)
        val order = mutableListOf<String>()
        while (ready.isNotEmpty()) {
            val id = ready.poll()
            order += id
            next[id].orEmpty().forEach { to ->
                indegree[to] = indegree.getValue(to) - 1
                if (indegree[to] == 0) ready.add(to)
            }
        }
        return order.takeIf { it.size == index.size }
    }

    /** Kahn's order over forward edges; null when a cycle stops it. */
    fun topologicalOrder(graph: RunnerGraph): List<String>? {
        val forward = graph.forwardEdges.filter { it.from in graph.nodeById && it.to in graph.nodeById }
        val indegree = graph.nodes.associate { it.id to 0 }.toMutableMap()
        forward.forEach { indegree[it.to] = indegree.getValue(it.to) + 1 }
        val next = forward.groupBy({ it.from }, { it.to })
        val ready = ArrayDeque(graph.nodes.map { it.id }.filter { indegree[it] == 0 })
        val order = mutableListOf<String>()
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst()
            order += id
            next[id].orEmpty().forEach { to ->
                indegree[to] = indegree.getValue(to) - 1
                if (indegree[to] == 0) ready.addLast(to)
            }
        }
        return order.takeIf { it.size == graph.nodes.distinctBy { n -> n.id }.size }
    }

    private fun checkBranches(forward: List<RunnerEdge>, byId: Map<String, RunnerNode>, problems: MutableList<GraphProblem>) {
        forward.groupBy { it.from }.forEach { (from, out) ->
            if (byId[from]?.kind == NodeKind.BRANCH) {
                out.filter { it.condition.isNullOrBlank() }.forEach {
                    problems += GraphProblem(ProblemCode.BRANCH_EDGE_UNLABELLED, "Branch \"$from\" has an edge to \"${it.to}\" with no condition.")
                }
                out.mapNotNull { it.condition }.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.forEach {
                    problems += GraphProblem(ProblemCode.DUPLICATE_BRANCH_LABEL, "Branch \"$from\" uses condition \"$it\" twice.")
                }
            } else {
                out.filter { it.type == EdgeType.FLOW && it.condition != null }.forEach {
                    problems += GraphProblem(
                        ProblemCode.EDGE_LABEL_NOT_ON_BRANCH,
                        "Flow edge $from -> ${it.to} has a condition, but only branch nodes pick an edge by condition.",
                    )
                }
            }
        }
    }

    private fun checkFanOut(graph: RunnerGraph, forward: List<RunnerEdge>, problems: MutableList<GraphProblem>) {
        forward.groupBy { it.from }.forEach { (from, out) ->
            val node = graph.nodeById[from] ?: return@forEach
            val cap = node.limits.maxFanOut ?: graph.limits.maxFanOut
            if (node.kind != NodeKind.BRANCH && out.size > cap) {
                problems += GraphProblem(ProblemCode.FAN_OUT, "Node \"$from\" fans out to ${out.size} nodes; max_fan_out is $cap.")
            }
        }
    }

    /** Returns true when the forward edges are acyclic; otherwise names each cycle path. */
    private fun checkCycles(graph: RunnerGraph, forward: List<RunnerEdge>, problems: MutableList<GraphProblem>): Boolean {
        if (topologicalOrder(graph) != null) return true
        val next = forward.groupBy({ it.from }, { it.to })
        val state = HashMap<String, Int>()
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
                                "The graph loops: ${cycle.joinToString(" -> ")}. Mark the return edge loopBack or rumination, with a budget.",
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
        return false
    }

    private fun checkEnds(graph: RunnerGraph, forward: List<RunnerEdge>, all: List<RunnerEdge>, problems: MutableList<GraphProblem>) {
        val inputs = graph.nodes.filter { it.kind == NodeKind.INPUT }
        if (inputs.isEmpty()) problems += GraphProblem(ProblemCode.NO_INPUT, "The graph has no input node, so it has nowhere to start.")
        if (graph.nodes.none { it.kind == NodeKind.SINK }) {
            problems += GraphProblem(ProblemCode.NO_SINK, "The graph has no sink, so no trace can terminate.")
        }
        val outgoing = forward.groupBy { it.from }
        all.filter { graph.nodeById[it.from]?.kind == NodeKind.SINK }.map { it.from }.distinct().forEach {
            problems += GraphProblem(ProblemCode.SINK_HAS_OUTPUT, "Sink \"$it\" has an outgoing edge. A trace ends at a sink.")
        }
        graph.nodes.filter { it.kind != NodeKind.SINK && it.kind != NodeKind.GATE && outgoing[it.id].isNullOrEmpty() }.forEach {
            problems += GraphProblem(ProblemCode.DEAD_END, "Node \"${it.id}\" leads nowhere. Every path must reach a sink or a gate.")
        }
        if (inputs.isEmpty()) return
        val next = forward.groupBy({ it.from }, { it.to })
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

    private fun checkEdge(edge: RunnerEdge, graph: RunnerGraph, forward: List<RunnerEdge>, acyclic: Boolean, problems: MutableList<GraphProblem>) {
        val name = "${edge.from} -> ${edge.to}"
        val target = graph.nodeById[edge.to]
        val b = edge.budget
        val limits = graph.limits
        when {
            edge.type == EdgeType.RUMINATION -> {
                val ok = b != null && (b.maxIterations ?: 0) in 1..limits.maxNodeRuns &&
                    (b.maxTokens ?: -1) in 0..limits.maxTokens && (b.maxSeconds ?: -1) in 0..limits.totalWallSeconds &&
                    (b.noProgressDelta ?: -1.0) >= 0.0
                if (!ok) {
                    problems += GraphProblem(
                        ProblemCode.LOOP_UNBUDGETED,
                        "Rumination $name needs all four budgets within the graph's limits: max_iterations, max_tokens, max_seconds, no_progress_delta.",
                    )
                }
            }
            edge.isLoop -> {
                val ok = b != null && (b.maxIterations ?: 0) in 1..limits.maxNodeRuns && !edge.condition.isNullOrBlank()
                if (!ok) {
                    problems += GraphProblem(
                        ProblemCode.LOOP_UNBUDGETED,
                        "Loop-back $name needs budget.max_iterations from 1 to ${limits.maxNodeRuns} and an exit condition.",
                    )
                } else if (acyclic && !reaches(edge.to, edge.from, forward)) {
                    problems += GraphProblem(ProblemCode.BAD_VALUE, "Loop-back $name must return to a node upstream of \"${edge.from}\" (its loop header).")
                }
            }
            edge.type == EdgeType.DROP_OFF && target?.kind != NodeKind.SINK -> problems += GraphProblem(
                ProblemCode.DROP_OFF_NOT_SINK,
                "Drop-off $name must end at a sink node.",
            )
            edge.type == EdgeType.FAT_TAIL -> {
                val labelled = edge.probability?.let { it > 0.0 && it <= 1.0 } == true || !edge.condition.isNullOrBlank()
                val gated = target?.kind == NodeKind.GATE || target?.kind == NodeKind.HUMAN
                if (!labelled || !gated) {
                    problems += GraphProblem(
                        ProblemCode.FAT_TAIL_UNGUARDED,
                        "Fat-tail $name needs a probability or trigger, and must lead into a gate or human node.",
                    )
                }
            }
        }
        if (edge.type == EdgeType.CUSTOM && edge.customName.isNullOrBlank()) {
            problems += GraphProblem(ProblemCode.CUSTOM_UNNAMED, "Custom edge $name needs custom_name: the label chip is mandatory.")
        }
    }

    private fun reaches(from: String, to: String, forward: List<RunnerEdge>): Boolean {
        val next = forward.groupBy({ it.from }, { it.to })
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(from))
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (id == to) return true
            if (seen.add(id)) queue.addAll(next[id].orEmpty())
        }
        return false
    }

    private fun checkNode(node: RunnerNode, limits: RunLimits, problems: MutableList<GraphProblem>) {
        if (!limits.allowsWithin(node.limits)) {
            problems += GraphProblem(ProblemCode.NODE_LIMIT_LOOSER, "Node \"${node.id}\" sets a limit above the graph's. Node limits may only tighten.")
        }
        if (node.mode == NodeMode.TRANSMIT && node.seat.isNullOrBlank()) {
            problems += GraphProblem(ProblemCode.TRANSMIT_NO_SEAT, "Node \"${node.id}\" transmits but names no seat to send to.")
        }
        when (node.kind) {
            NodeKind.MODEL -> if (node.seat !in MODEL_SEATS) {
                problems += GraphProblem(ProblemCode.BAD_SEAT, "Model node \"${node.id}\" needs seat set to one of ${MODEL_SEATS.keys.joinToString()}.")
            }
            NodeKind.TOOL -> if (node.params["name"].isNullOrBlank()) {
                problems += GraphProblem(ProblemCode.MISSING_FIELD, "Tool node \"${node.id}\" needs params.name, the tool to call.")
            }
            NodeKind.SUBGRAPH -> {
                val sha = node.params["sha256"]
                if (node.params["graph_id"].isNullOrBlank() || sha == null || !SHA256.matches(sha)) {
                    problems += GraphProblem(
                        ProblemCode.SUBGRAPH_UNPINNED,
                        "Node \"${node.id}\" must name params.graph_id and pin it with params.sha256 (64 lowercase hex).",
                    )
                }
            }
            else -> Unit
        }
        if (node.vaultRef != null && !SHA256.matches(node.vaultRef)) {
            problems += GraphProblem(ProblemCode.BAD_VALUE, "Node \"${node.id}\" has a vault_ref that is not a sha256 (64 lowercase hex).")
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
