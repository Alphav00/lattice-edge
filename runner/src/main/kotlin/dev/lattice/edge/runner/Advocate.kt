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
    /** Seats that keep data on this device. Every other seat counts as leaving it (not only "cloud"). */
    val onDeviceSeats: Set<String> = setOf("on_device", "decision_maker"),
    /** Tool seats that only read. Any other tool step counts as a side effect, whatever its params say. */
    val readOnlyTools: Set<String> = setOf("fetch_url"),
    /** A6-A11: the governance rules ported from Runner Studio (builder != auditor, no self-certify, ...). */
    val governance: Boolean = true,
    /** T39: seats that bill per call. Empty until Chi names them; a seat is paid only if listed here. */
    val meteredSeats: Set<String> = emptySet(),
)

/**
 * The advocate's dry run: walks the graph in Kahn order, applies [AdvocateRules] and the graph's
 * limits to every step, and runs nothing. A graph that fails validation is not simulated.
 */
object Advocate {
    private val SELF_CERTIFY = setOf("tested", "verified", "done", "shipped", "pass", "passed", "approved")
    internal val BLOCKED_ACTIONS = setOf("spend", "spending", "pay", "payment", "purchase", "buy", "deploy", "deployment", "release", "publish")
    internal val SELF_CERT_KEYS = setOf("status", "verdict", "result", "reconciled", "certified", "verified", "approved")
    private val TRUTHY = setOf("true", "yes", "1")
    private val WORD = Regex("[a-z]+")

    /** A9: a spend or deploy named anywhere in a node's params, as an action value or as a flag key set true. */
    private fun blockedAction(n: RunnerNode): String? {
        n.params["action"]?.lowercase()?.let { a -> WORD.findAll(a).map { it.value }.firstOrNull { it in BLOCKED_ACTIONS }?.let { return it } }
        return n.params.entries.firstOrNull { (k, v) -> k.lowercase() in BLOCKED_ACTIONS && v.trim().lowercase() in TRUTHY }?.key
    }

    /** A7: a param that certifies the node's own work (a self-certify word, or a certify flag set true). */
    private fun selfCertified(n: RunnerNode): String? = n.params.entries.firstOrNull { (k, v) ->
        val key = k.lowercase()
        val words = WORD.findAll(v.lowercase()).map { it.value }.toSet()
        key in SELF_CERT_KEYS && (words.any { it in SELF_CERTIFY } || v.trim().lowercase() in TRUTHY)
    }?.let { "${it.key}=${it.value}" }

    private fun httpsHost(source: String?): Boolean {
        val u = source?.let { runCatching { java.net.URI(it.trim()) }.getOrNull() } ?: return false
        return u.scheme == "https" && !u.host.isNullOrBlank() && u.host.contains('.')
    }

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

            val worker = node.kind in setOf(NodeKind.MODEL, NodeKind.TOOL, NodeKind.DECIDE, NodeKind.SUBGRAPH)
            if (rules.privateStaysOnDevice && id in tainted && worker && node.mode == NodeMode.TRANSMIT && node.seat !in rules.onDeviceSeats) {
                verdict = Verdict.REFUSE
                reasons += "Private data reaches this step and it would send it to seat ${node.seat}, which is not on this device."
            }
            if (rules.sideEffectsNeedGate && isSideEffect(node, rules) && id !in guarded) {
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
        if (rules.governance) {
            governance(graph).forEach { (v, why) -> graphVerdict = maxOf(graphVerdict, v); findings += why }
        }
        // T39 (A12): a graph-level dry-run verdict, not a per-step park, so runs and goldens are unchanged.
        for (n in graph.nodes) {
            val worker = n.kind in setOf(NodeKind.MODEL, NodeKind.TOOL, NodeKind.DECIDE, NodeKind.SUBGRAPH)
            val seat = n.seat ?: continue
            if (!worker || seat in rules.onDeviceSeats || n.bypass == Bypass.MUTED) continue
            if ((n.limits.maxCostUsd ?: graph.limits.maxCostUsd) != 0.0) continue
            if (seat in rules.meteredSeats) {
                graphVerdict = Verdict.REFUSE
                findings += "A12: ${n.id} uses seat $seat, which is paid per call, under a \$0 cost cap, so it can never run."
            } else {
                graphVerdict = maxOf(graphVerdict, Verdict.ASK)
                findings += "A12: ${n.id} sends to seat $seat under a \$0 cost cap. Fine only if that seat is a subscription with no per-call charge."
            }
        }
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

    /** A tool step is a side effect unless it is a known read-only tool; a declared flag can add one, never remove one. */
    fun isSideEffect(node: RunnerNode, rules: AdvocateRules = AdvocateRules()): Boolean =
        node.params["side_effect"] == "true" ||
            blockedAction(node) != null ||
            (node.kind == NodeKind.TOOL && node.seat !in rules.readOnlyTools)

    /**
     * A6-A11, ported from Runner Studio's guardian (R06, R09, R10, R11, R13). Each returns a verdict and why.
     * A6 builder != auditor; A7 no self-certified status; A8 sourced claims; A9 no spend or deploy;
     * A10 every build step reaches a kill gate; A11 node cost limits are finite (also enforced on load).
     */
    fun governance(graph: RunnerGraph): List<Pair<Verdict, String>> {
        val out = mutableListOf<Pair<Verdict, String>>()
        for (n in graph.nodes) {
            n.params["audits"]?.let { builderId ->
                val builder = graph.nodeById[builderId]
                when {
                    builder == null -> out += Verdict.REFUSE to "A6: ${n.id} audits $builderId, which is not in the graph."
                    builderId == n.id -> out += Verdict.REFUSE to "A6: ${n.id} would audit itself."
                    builder.seat.isNullOrBlank() || n.seat.isNullOrBlank() ->
                        out += Verdict.REFUSE to "A6: ${n.id} and $builderId must both name a seat, so they can be told apart."
                    builder.seat.equals(n.seat, ignoreCase = true) ->
                        out += Verdict.REFUSE to "A6: ${n.id} would audit its own seat's work (${n.seat}). Builder and auditor must differ."
                    graph.forwardEdges.none { it.from == builderId && it.to == n.id } && !reaches(graph, builderId, n.id) ->
                        out += Verdict.REFUSE to "A6: auditor ${n.id} does not come after the builder $builderId."
                }
            }
            selfCertified(n)?.let { out += Verdict.REFUSE to "A7: ${n.id} sets $it in the graph. Only a gate, Chi or an auditor step may say that." }
            if (n.params["claim"] != null && !httpsHost(n.params["source"])) {
                out += Verdict.REFUSE to "A8: ${n.id} makes a claim with no https source."
            }
            blockedAction(n)?.let { out += Verdict.REFUSE to "A9: ${n.id} would $it. Spending money or deploying needs Chi outside the Runner." }
            if (n.params["role"]?.trim()?.lowercase() == "build") {
                val leak = sinkWithoutGate(graph, n.id)
                when {
                    leak != null -> out += Verdict.REFUSE to "A10: build step ${n.id} reaches $leak with no gate or human step to stop it."
                    !reachesGate(graph, n.id) -> out += Verdict.REFUSE to "A10: build step ${n.id} reaches no gate or human step (kill gate) at all."
                }
            }
            val c = n.limits.maxCostUsd
            if (c != null && (!c.isFinite() || c < 0.0)) out += Verdict.REFUSE to "A11: ${n.id} has a cost limit that is not a finite number, 0 or more."
        }
        return out
    }

    private fun reaches(graph: RunnerGraph, from: String, to: String): Boolean {
        val next = graph.forwardEdges.groupBy({ it.from }, { it.to })
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(from))
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (id == to) return true
            if (seen.add(id)) queue.addAll(next[id].orEmpty())
        }
        return false
    }

    private fun reachesGate(graph: RunnerGraph, start: String): Boolean {
        val next = graph.forwardEdges.groupBy({ it.from }, { it.to })
        val seen = HashSet<String>()
        val queue = ArrayDeque(next[start].orEmpty())
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (!seen.add(id)) continue
            val kind = graph.nodeById.getValue(id).kind
            if (kind == NodeKind.GATE || kind == NodeKind.HUMAN) return true
            queue.addAll(next[id].orEmpty())
        }
        return false
    }

    /** A sink reachable from [start] on a forward path that passes no gate or human step, or null. */
    private fun sinkWithoutGate(graph: RunnerGraph, start: String): String? {
        val next = graph.forwardEdges.groupBy({ it.from }, { it.to })
        val seen = HashSet<String>()
        val queue = ArrayDeque(next[start].orEmpty())
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (!seen.add(id)) continue
            val node = graph.nodeById.getValue(id)
            if (node.kind == NodeKind.GATE || node.kind == NodeKind.HUMAN) continue
            if (node.kind == NodeKind.SINK) return id
            queue.addAll(next[id].orEmpty())
        }
        return null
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
