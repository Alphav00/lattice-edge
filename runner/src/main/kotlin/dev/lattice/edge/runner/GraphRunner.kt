package dev.lattice.edge.runner

/** What a seat returns. A seat signals failure by throwing; the runner retries within budget. */
data class SeatResult(val output: String, val tokens: Long = 0, val costUsd: Double = 0.0)

/** Who does a transmitting node's job. Real seats (Router, ToolRunner, Decision) come in a later round. */
fun interface Seat {
    fun run(node: RunnerNode, input: String): SeatResult
}

sealed class RunOutcome {
    data class Finished(val sinks: List<String>) : RunOutcome()
    data class Parked(val nodeId: String, val reason: String, val payload: GatePayload? = null) : RunOutcome()
    data class Stopped(val reason: String) : RunOutcome()
    data class Refused(val report: SimulationReport) : RunOutcome()
}

/**
 * Chi's answer at a parked step. For a gate or an ask: [approve] (optionally with [output] as the
 * edited value) or reject. For a hold step: [output] is what Chi pasted back after copying out.
 */
data class Answer(val nodeId: String, val approve: Boolean = true, val output: String? = null, val escalate: Boolean = false)

/** What Chi sees at a gate (Sprint 4, design doc 3.4): what would run next, what changes, what it may cost, and whether it is a fat tail. */
data class GatePayload(
    val proposedAction: String,
    val diff: String,
    val maxTokens: Long,
    val maxCostUsd: Double,
    val fatTail: Boolean,
    val sideEffects: List<String>,
    val escalated: Boolean = false,
)

/**
 * Runs a validated graph one checkpointed transition at a time (Sprint 3). Every transition is
 * written to the [store] before the run moves on, each record chained to the one before, so a run
 * survives a restart and its log can be checked for tampering. Resume always goes through the log.
 *
 * A step whose last record is RUNNING was interrupted mid-send. The runner never sends it again on
 * its own: it holds the step and asks Chi, so a resume cannot double-send.
 */
class GraphRunner(
    private val graph: RunnerGraph,
    private val seats: Map<String, Seat>,
    private val store: CheckpointStore,
    private val rules: AdvocateRules = AdvocateRules(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val order: List<String> = requireNotNull(GraphValidator.topologicalOrder(graph)) { "Graph ${graph.id} has a cycle." }
    private val incoming = graph.forwardEdges.groupBy { it.to }
    private val advice = Advocate.simulate(graph, rules)

    /** Pins a thread to the exact graph file it started with (canonical JSON), so a resume can never continue it with another one. */
    val graphSha256: String = graph.canonicalSha256.also { require(it.isNotEmpty()) { "Load graphs with GraphLoader so they carry their canonical hash." } }

    fun start(threadId: String, input: String): RunOutcome {
        require(store.read(threadId).isEmpty()) { "Thread $threadId already has a log; resume it instead." }
        if (advice.verdict == Verdict.REFUSE) return RunOutcome.Refused(advice)
        val t = RunThread(threadId, store, mutableListOf())
        t.write(RUN, NodeState.READY, input, "graph=${graph.id} v${graph.version} sha=$graphSha256 started=${clock()} ${LogMeta.V2}")
        return drive(t)
    }

    fun resume(threadId: String, answer: Answer? = null): RunOutcome {
        val records = try { store.read(threadId) } catch (e: CorruptLogException) {
            return RunOutcome.Stopped("The log failed its check: ${e.message} Nothing was run.")
        }
        if (records.isEmpty()) return RunOutcome.Stopped("No log for thread $threadId.")
        LogVerifier.verify(records)?.let { return RunOutcome.Stopped("The log failed its check: $it Nothing was run.") }
        val t = RunThread(threadId, store, records.toMutableList())
        pinProblem(t)?.let { return RunOutcome.Stopped(it) }
        if (LogMeta.V2 !in LogMeta.body(t.records.first().note).split(" ")) {
            return RunOutcome.Stopped("This thread was started under log v1. It stays readable and verifiable, but it cannot be resumed. Start a new --thread.")
        }
        // A stop is final. A thread that ended (budget, rejection, no matching path) never runs again,
        // so re-running the same command can never call a seat or re-ask a gate Chi already answered.
        t.records.firstOrNull { it.state == NodeState.ERROR }?.let {
            return RunOutcome.Stopped("This thread ended at ${it.nodeId} (${LogMeta.body(it.note)}). Nothing was run. Start a new --thread to run again.")
        }
        if (answer != null) {
            val state = t.state(answer.nodeId)
            if (state != NodeState.AWAITING_APPROVAL && state != NodeState.HELD) {
                return RunOutcome.Stopped("Step ${answer.nodeId} is not waiting for an answer (it is $state).")
            }
            if (answer.escalate) {
                // Escalation keeps the step parked and marks it; nothing runs and nothing is approved.
                t.write(answer.nodeId, NodeState.AWAITING_APPROVAL, null, ESCALATED)
                return RunOutcome.Parked(answer.nodeId, "Escalated: ${answer.nodeId} waits for Chi with a closer look. Nothing ran.", payload(t, answer.nodeId))
            }
            if (!answer.approve) {
                t.write(answer.nodeId, NodeState.ERROR, null, "rejected by Chi")
                return RunOutcome.Stopped("Chi rejected ${answer.nodeId}. The run ends here; the log is sealed.")
            }
            val node = graph.nodeById.getValue(answer.nodeId)
            val passThrough = node.kind == NodeKind.GATE || node.kind == NodeKind.HUMAN
            when {
                node.kind == NodeKind.BRANCH -> {
                    val pick = answer.output ?: return RunOutcome.Stopped("Pick a condition for ${node.id}; nothing was changed.")
                    t.write(answer.nodeId, NodeState.DONE, pick, "path picked by Chi")
                }
                state == NodeState.HELD -> t.write(answer.nodeId, NodeState.DONE, answer.output ?: "", "pasted by Chi")
                passThrough -> t.write(answer.nodeId, NodeState.DONE, answer.output ?: t.inputFor(answer.nodeId), if (answer.output != null) EDITED else "approved by Chi")
                else -> t.write(answer.nodeId, NodeState.READY, null, APPROVED)
            }
        }
        return drive(t)
    }

    /** Every log must carry the graph's sha256 in its first record; there is no fallback to id and version. */
    private fun pinProblem(t: RunThread): String? {
        val first = t.records.first()
        if (first.nodeId != RUN || first.seq != 0) return "The log has no start record. Nothing was run."
        val sha = first.note.substringAfter(" sha=", "").substringBefore(" ")
        if (sha.isEmpty()) return "The log has no graph pin (sha=). Nothing was run. Start a new --thread."
        return if (sha == graphSha256) null else "This thread was started with a different graph. Nothing was run. Use a new --thread for this graph."
    }

    private fun drive(t: RunThread): RunOutcome {
        val started = LogMeta.body(t.records.first { it.nodeId == RUN }.note).substringAfter("started=").substringBefore(" ").toLongOrNull() ?: clock()
        val sinks = mutableListOf<String>()
        var pos = 0
        while (pos < order.size) {
            val id = order[pos]
            val node = graph.nodeById.getValue(id)
            val state = t.state(id)
            if (state in FINAL) {
                if (node.kind == NodeKind.SINK && state == NodeState.DONE) sinks += id
                pos++
                continue
            }
            if (state == NodeState.AWAITING_APPROVAL) return RunOutcome.Parked(id, waitReason(t, id), payload(t, id))
            if (state == NodeState.HELD) return RunOutcome.Parked(id, "Holding $id for copy-out.")
            if (state == NodeState.RUNNING) {
                t.write(id, NodeState.HELD, null, "interrupted mid-send; check whether it went out, then paste the result")
                return RunOutcome.Parked(id, "Step $id was interrupted mid-send. It will not be sent again on its own.")
            }
            val wallRun = maxOf(0L, (clock() - started) - t.parkedMs())
            if (wallRun > graph.limits.totalWallSeconds * 1000) {
                t.write(id, NodeState.ERROR, null, "total_wall_seconds spent")
                return RunOutcome.Stopped("The run used its ${graph.limits.totalWallSeconds} s. Stopped at $id.")
            }

            val ins = incoming[id].orEmpty()
            val active = ins.filter { t.edgeActive(it) }
            if (node.kind != NodeKind.INPUT && active.isEmpty()) {
                t.write(id, NodeState.SKIPPED, null, "no active input")
                pos++
                continue
            }
            val input = if (node.kind == NodeKind.INPUT) t.runInput() else active.joinToString("\n") { t.output(it.from) ?: "" }

            when (node.bypass) {
                Bypass.MUTED -> { t.write(id, NodeState.MUTED, null, "muted"); pos++; continue }
                Bypass.BYPASS -> { t.write(id, NodeState.BYPASSED, input, "bypassed"); pos++; continue }
                Bypass.NONE -> Unit
            }

            val needsAsk = advice.steps.firstOrNull { it.nodeId == id }?.verdict == Verdict.ASK
            if (needsAsk && node.kind != NodeKind.GATE && node.kind != NodeKind.HUMAN && !t.approved(id)) {
                t.write(id, NodeState.AWAITING_APPROVAL, null, "advocate asks: " + advice.steps.first { it.nodeId == id }.reasons.joinToString(" "))
                return RunOutcome.Parked(id, "The advocate asks Chi before $id.", payload(t, id))
            }

            costProblem(t, node)?.let { return it } // T28: every node, before it runs

            when (node.kind) {
                NodeKind.INPUT -> t.write(id, NodeState.DONE, input, "input")
                NodeKind.PROMPT -> t.write(id, NodeState.DONE, node.params["template"]?.replace("{{input}}", input) ?: input, "prompt")
                NodeKind.SINK -> { t.write(id, NodeState.DONE, input, "sink: ${node.params["reason"] ?: "terminated"}"); sinks += id }
                NodeKind.GATE, NodeKind.HUMAN -> {
                    t.write(id, NodeState.AWAITING_APPROVAL, null, node.params["ask"] ?: "gate")
                    return RunOutcome.Parked(id, "Waiting for Chi at $id.", payload(t, id))
                }
                NodeKind.BRANCH -> {
                    val choice = input.trim()
                    t.write(id, NodeState.DONE, choice, "branch")
                    val loop = graph.edges.firstOrNull { it.from == id && it.isLoop && it.condition == choice }
                    if (loop != null) {
                        val used = t.loopsUsed(loop)
                        val max = loop.budget?.maxIterations ?: 0
                        if (used >= max) {
                            t.write(id, NodeState.AWAITING_APPROVAL, choice, "loop budget spent ($max); escalated to Chi")
                            return RunOutcome.Parked(id, "Loop $id -> ${loop.to} used its $max iterations. Chi decides.")
                        }
                        t.write(id, NodeState.READY, choice, loopNote(loop))
                        Advocate.loopBody(graph, loop).forEach { t.write(it, NodeState.IDLE, null, "loop reset") }
                        pos = order.indexOf(loop.to)
                        continue
                    }
                    if (graph.forwardEdges.none { it.from == id && it.condition == choice }) {
                        t.write(id, NodeState.ERROR, choice, "no edge for condition")
                        return RunOutcome.Stopped("Branch $id got \"$choice\", which matches none of its conditions.")
                    }
                }
                NodeKind.MODEL, NodeKind.TOOL, NodeKind.DECIDE, NodeKind.SUBGRAPH -> {
                    val stop = work(t, node, input)
                    if (stop != null) return stop
                }
            }
            pos++
        }
        if (sinks.isEmpty()) return RunOutcome.Stopped("The run reached no end step (every path was skipped or dead). It did not finish.")
        return RunOutcome.Finished(sinks.distinct())
    }

    /** Runs one worker step. Returns an outcome when the run must stop or park, else null. */
    private fun work(t: RunThread, node: RunnerNode, input: String): RunOutcome? {
        val id = node.id
        if (node.mode == NodeMode.HOLD) {
            t.write(id, NodeState.HELD, input, "hold: copy the prompt out")
            return RunOutcome.Parked(id, "Holding $id for copy-out.")
        }
        val seat = seats[node.seat]
        if (seat == null) {
            t.write(id, NodeState.HELD, input, "seat ${node.seat} unreachable; dropped back to hold")
            return RunOutcome.Parked(id, "Seat ${node.seat} is unreachable, so $id is on hold.")
        }
        val usesTokens = node.kind in SPENDING
        if (if (usesTokens) t.tokens() >= graph.limits.maxTokens else t.tokens() > graph.limits.maxTokens) {
            t.write(id, NodeState.ERROR, null, "budget spent before the call")
            return RunOutcome.Stopped("The token budget is spent, so $id was not called. Stopped.")
        }
        val tokCap = if (usesTokens) graph.limits.maxTokens - t.tokens() else 0L
        val costCap = maxCostMicro - t.cost()
        val retries = node.limits.maxRetries ?: graph.limits.maxRetries
        var attempt = 0
        while (true) {
            if (t.nodeRuns() + 1 > graph.limits.maxNodeRuns) {
                t.write(id, NodeState.ERROR, null, "max_node_runs spent")
                return RunOutcome.Stopped("The run used its ${graph.limits.maxNodeRuns} node runs. Stopped at $id.")
            }
            t.write(id, NodeState.RUNNING, null, "key=${t.threadId}:$id:${t.nodeRuns() + 1}")
            val result = runCatching { seat.run(node, input) }
            val ok = result.getOrNull()
            val okMicro = ok?.let { Money.micro(it.costUsd) }
            if (ok != null && (ok.tokens < 0 || okMicro == null)) {
                t.write(id, NodeState.ERROR, null, "budget spent tokens=0 cost_micro=0 (seat reported an impossible spend)")
                return RunOutcome.Stopped("Seat ${node.seat} reported spend that is negative or not a finite number at $id. Stopped.")
            }
            if (ok != null) {
                val tokens = runCatching { Math.addExact(t.tokens(), ok.tokens) }.getOrNull()
                if (tokens == null) {
                    t.write(id, NodeState.ERROR, null, "budget spent tokens=${ok.tokens} cost_micro=$okMicro (token count overflowed)")
                    return RunOutcome.Stopped("The token count at $id overflowed. Stopped.")
                }
                val nodeTokens = node.limits.maxTokens
                if (ok.tokens > tokCap || okMicro!! > costCap || tokens > graph.limits.maxTokens || (nodeTokens != null && ok.tokens > nodeTokens)) {
                    // True spend is logged (it counts toward B), then the run stops (T35).
                    t.write(id, NodeState.ERROR, null, "budget spent tokens=${ok.tokens} cost_micro=$okMicro")
                    return RunOutcome.Stopped("Step $id went over the token or cost budget. Stopped.")
                }
                t.write(id, NodeState.DONE, ok.output, "tokens=${ok.tokens} cost_micro=$okMicro")
                return null
            }
            if (attempt >= retries) {
                t.write(id, NodeState.HELD, input, "failed ${attempt + 1} time(s): ${result.exceptionOrNull()?.message}; escalated to hold")
                return RunOutcome.Parked(id, "Step $id failed ${attempt + 1} time(s). It is on hold for Chi.")
            }
            attempt++
            t.write(id, NodeState.RETRYING, null, "retry $attempt of $retries")
        }
    }

    /**
     * A gate never times out into a yes. Past `timeout_s` the reason says it timed out, and it stays parked.
     */
    private fun waitReason(t: RunThread, id: String): String {
        val node = graph.nodeById.getValue(id)
        val timeout = node.params["timeout_s"]?.toLongOrNull()
        val since = t.parkedSince(id)
        return if (timeout != null && since != null && clock() - since > timeout * 1000)
            "The wait at $id passed its ${timeout}s. It is still waiting for Chi; a timeout never approves."
        else "Waiting for Chi at $id."
    }

    /** The gate's payload: the worker steps it lets through (up to the next gate), their budgets, side effects and fat-tail exposure. */
    private fun payload(t: RunThread, id: String): GatePayload {
        val next = graph.forwardEdges.groupBy({ it.from }, { it.to })
        val gated = LinkedHashSet<String>()
        val queue = ArrayDeque(next[id].orEmpty())
        while (queue.isNotEmpty()) {
            val n = graph.nodeById.getValue(queue.removeFirst())
            if (!gated.add(n.id)) continue
            if (n.kind != NodeKind.GATE && n.kind != NodeKind.HUMAN) queue.addAll(next[n.id].orEmpty())
        }
        val node = graph.nodeById.getValue(id)
        val workers = (listOf(node) + gated.map { graph.nodeById.getValue(it) }).filter { it.kind in WORKERS }
        val action = workers.joinToString("; ") { "${it.kind.name.lowercase()} ${it.id}${it.seat?.let { s -> " on $s" } ?: ""}" }.ifEmpty { "nothing runs; the path continues to ${gated.firstOrNull() ?: "the end"}" }
        val fat = graph.edges.any { it.type == EdgeType.FAT_TAIL && (it.to == id || it.from == id || it.to in gated) }
        return GatePayload(
            proposedAction = action,
            diff = node.params["diff"] ?: t.inputFor(id),
            maxTokens = workers.sumOf { it.limits.maxTokens ?: graph.limits.maxTokens }.coerceAtMost(graph.limits.maxTokens - t.tokens()).coerceAtLeast(0),
            maxCostUsd = Money.usd(workers.fold(0L) { a, w -> Money.satAdd(a, w.limits.maxCostUsd?.let { Money.micro(it) } ?: maxCostMicro) }.coerceAtMost(maxCostMicro - t.cost()).coerceAtLeast(0L)),
            fatTail = fat,
            sideEffects = workers.filter { Advocate.isSideEffect(it, rules) }.map { it.id },
            escalated = t.escalated(id),
        )
    }

    /** The log of one thread, folded into current state as it grows. */
    private inner class RunThread(val threadId: String, val store: CheckpointStore, val records: MutableList<LogRecord>) {
        fun write(nodeId: String, state: NodeState, output: String?, rawNote: String) {
            val noteText = LogMeta.escape(rawNote)
            // A wait records when it began (in the hashed note), so a timeout survives a restart.
            val now = clock()
            val body = if (state == NodeState.AWAITING_APPROVAL) "$noteText $SINCE$now" else noteText
            val note = "$body${LogMeta.SEP}${eventFor(nodeId, state, noteText)} clk=$now"
            val r = LogRecord.make(threadId, records.size, nodeId, state, output, note, records.lastOrNull()?.hash ?: LogRecord.GENESIS)
            store.append(r)
            records += r
        }

        private fun last(nodeId: String) = records.lastOrNull { it.nodeId == nodeId }
        fun state(nodeId: String): NodeState = last(nodeId)?.state ?: NodeState.IDLE
        fun output(nodeId: String): String? = records.lastOrNull { it.nodeId == nodeId && it.state in OUTPUT_STATES }?.output
        fun runInput(): String = records.first { it.nodeId == RUN }.output ?: ""
        fun approved(nodeId: String) = last(nodeId)?.let { LogMeta.body(it.note) } == APPROVED
        fun escalated(nodeId: String) = last(nodeId)?.let { LogMeta.body(it.note).startsWith(ESCALATED) } == true
        /** When this step first started waiting in its current wait (escalations keep the original time). */
        fun parkedSince(nodeId: String): Long? {
            val i = records.indexOfLast { it.nodeId == nodeId && it.state != NodeState.AWAITING_APPROVAL }
            val first = records.drop(i + 1).firstOrNull { it.nodeId == nodeId && it.state == NodeState.AWAITING_APPROVAL } ?: return null
            return LogMeta.body(first.note).substringAfterLast(SINCE, "").toLongOrNull()
        }
        fun nodeRuns() = records.count { it.state == NodeState.RUNNING }
        fun loopsUsed(edge: RunnerEdge) = records.count { LogMeta.body(it.note) == loopNote(edge) }

        /**
         * T37: milliseconds spent parked, folded from the log. A park (PARKED, HELD, INFLIGHT) opens at its
         * clk, or at the SENT clk for an interrupted send; the next record for that node that is not an
         * escalation closes it. A normal RESULT after SENT is seat time and is not paused.
         */
        fun parkedMs(): Long {
            var total = 0L
            val open = HashMap<String, Long>()
            var lastSent = HashMap<String, Long>()
            for (r in records) {
                val ev = LogMeta.event(r.note) ?: continue
                val clk = LogMeta.clk(r.note) ?: continue
                val o = open[r.nodeId]
                when {
                    ev == "SENT" -> lastSent[r.nodeId] = clk
                    ev == "ESCALATED" -> Unit
                    ev == "PARKED" || ev == "HELD" -> if (o == null) open[r.nodeId] = clk
                    ev == "INFLIGHT" -> if (o == null) open[r.nodeId] = lastSent[r.nodeId] ?: clk
                    o != null -> { total = Money.satAdd(total, maxOf(0L, clk - o)); open.remove(r.nodeId) }
                }
            }
            return total
        }
        // Spend is read only from notes the runner itself writes for a worker step's result, never from
        // text a graph or a seat supplies (a gate's ask, a graph id, an error message).
        private fun spendNote(r: LogRecord): String? {
            val kind = graph.nodeById[r.nodeId]?.kind ?: return null
            if (kind !in WORKERS) return null
            return when {
                r.state == NodeState.DONE && LogMeta.body(r.note).startsWith("tokens=") -> LogMeta.body(r.note)
                r.state == NodeState.ERROR && LogMeta.body(r.note).startsWith("budget spent tokens=") -> LogMeta.body(r.note).removePrefix("budget spent ")
                else -> null
            }
        }
        fun tokens() = records.fold(0L) { a, r -> Money.satAdd(a, spendNote(r)?.removePrefix("tokens=")?.substringBefore(" ")?.toLongOrNull() ?: 0L) }
        /** Spent micro-USD (T06). */
        fun cost() = records.fold(0L) { a, r -> Money.satAdd(a, spendNote(r)?.substringAfter(" cost_micro=", "")?.substringBefore(" ")?.toLongOrNull() ?: 0L) }

        fun inputFor(nodeId: String): String =
            incoming[nodeId].orEmpty().filter { edgeActive(it) }.joinToString("\n") { output(it.from) ?: "" }

        fun edgeActive(edge: RunnerEdge): Boolean {
            val from = graph.nodeById.getValue(edge.from)
            val s = state(edge.from)
            if (s != NodeState.DONE && s != NodeState.BYPASSED) return false
            return from.kind != NodeKind.BRANCH || edge.condition == output(edge.from)
        }
    }

    private fun loopNote(edge: RunnerEdge) = "loop ${edge.from}->${edge.to}"

    private val maxCostMicro: Long = requireNotNull(Money.micro(graph.limits.maxCostUsd)) { "max_cost_usd must be finite and >= 0." }

    /** T28: c + kappa(v) <= C_max, checked for every node before it runs, without overflow. */
    private fun costProblem(t: RunThread, node: RunnerNode): RunOutcome? {
        val kappa = node.limits.maxCostUsd?.let { Money.micro(it) } ?: 0L
        val c = t.cost()
        if (kappa <= maxCostMicro - c) return null
        t.write(node.id, NodeState.ERROR, null, "cost budget too small before the call")
        return RunOutcome.Stopped("Step ${node.id} may cost up to USD ${Money.usd(kappa)} and the run has USD ${Money.usd(maxOf(0L, maxCostMicro - c))} left, so it was not run. Stopped.")
    }

    /** T36: the event name stored in every record, one fixed table. */
    private fun eventFor(nodeId: String, state: NodeState, body: String): String = when {
        nodeId == RUN -> "RUN"
        state == NodeState.RUNNING -> "SENT"
        state == NodeState.AWAITING_APPROVAL -> if (body.startsWith(ESCALATED)) "ESCALATED" else "PARKED"
        state == NodeState.DONE -> when {
            body == APPROVED -> "APPROVED"
            body == EDITED -> "EDITED"
            body == "pasted by Chi" -> "CONFIRMED"
            body == "path picked by Chi" -> "PICKED"
            else -> "RESULT"
        }
        state == NodeState.READY -> when {
            body == APPROVED -> "APPROVED_ASK"
            body.startsWith("loop ") -> "LOOP"
            else -> "READY"
        }
        state == NodeState.HELD -> if (body.startsWith("interrupted mid-send")) "INFLIGHT" else "HELD"
        state == NodeState.ERROR -> when {
            body == "rejected by Chi" -> "REJECTED"
            body.startsWith("budget spent") || body.startsWith("cost budget") || body.endsWith("spent") -> "STOPPED"
            else -> "ERROR"
        }
        state == NodeState.RETRYING -> "RETRY"
        state == NodeState.IDLE -> "RESET"
        else -> state.name
    }

    private companion object {
        const val RUN = "@run"
        const val APPROVED = "approved by Chi"
        const val ESCALATED = "escalated to Chi"
        const val EDITED = "edited by Chi"
        const val SINCE = "since="
        val WORKERS = setOf(NodeKind.MODEL, NodeKind.TOOL, NodeKind.DECIDE, NodeKind.SUBGRAPH)
        val SPENDING = setOf(NodeKind.MODEL, NodeKind.DECIDE, NodeKind.SUBGRAPH)
        val FINAL = setOf(NodeState.DONE, NodeState.SKIPPED, NodeState.MUTED, NodeState.BYPASSED)
        val OUTPUT_STATES = setOf(NodeState.DONE, NodeState.BYPASSED)
    }
}
