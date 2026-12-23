package dev.lattice.edge.runner

/** What a seat returns. A seat signals failure by throwing; the run then stops (no retries until spec v1.4). */
data class SeatResult(val output: String, val tokens: Long = 0, val costUsd: Double = 0.0)

/** Who does a transmitting node's job. Real seats (Router, ToolRunner, Decision) come in a later round. */
fun interface Seat {
    fun run(node: RunnerNode, input: String): SeatResult

    /** Called by the runner with the dispatch caps (T04, T35). A seat that honours caps overrides this. */
    fun run(node: RunnerNode, input: String, caps: Caps): SeatResult = run(node, input)
}

/** Caps(v) handed to a seat: tokens it may spend (0 for non-spending nodes) and micro-USD it may spend. */
data class Caps(val tokens: Long, val costMicro: Long)

sealed class RunOutcome {
    data class Finished(val sinks: List<String>) : RunOutcome()
    data class Parked(val nodeId: String, val reason: String, val payload: GatePayload? = null) : RunOutcome()
    data class Stopped(val reason: String) : RunOutcome()
    data class Refused(val report: SimulationReport) : RunOutcome()
    /** An input that is not valid now (wrong node, stray input, action not valid for the wait): refused, no record (C9, T10, T34). */
    data class NoChange(val reason: String) : RunOutcome()
}

/**
 * Chi's answer at a parked step. For a gate or an ask: [approve] (optionally with [output] as the
 * edited value) or reject. For a hold step: [output] is what Chi pasted back after copying out.
 */
data class Answer(
    val nodeId: String,
    val approve: Boolean = true,
    val output: String? = null,
    val escalate: Boolean = false,
    /** Global stop (T34): ends the run from any non-final state; nodeId is ignored. */
    val stop: Boolean = false,
    /** confirmed(v, y, dtok, dc) after an interrupted send or a hold: what the step really spent (T29). */
    val tokens: Long = 0,
    val costUsd: Double = 0.0,
    /** edit(v, s) with edit_priv (T33). */
    val private: Boolean = false,
    /** Who made the words for a hold/inflight confirm, such as "Gemma/GPU". Null = Chi pasted them. */
    val attribution: String? = null,
) {
    companion object { fun stop() = Answer(Fold.RUN_ID, stop = true) }
}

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
/**
 * Runs a validated graph by spec v1.3.1 (PETE-MATH-SUMMARY.md, "State transitions"). Every transition
 * is one record appended to the hash-chained log Λ before the run moves on. The state S is never kept
 * on the side: it is fold(apply, Λ) ([Fold]), updated by applying each record as it is appended, and
 * rebuilt the same way on resume, so a replay of the log gives S bit for bit (Wave 2).
 *
 * A step whose SENT record has no result was interrupted mid-send. The runner never sends it again:
 * it parks as parked(v, inflight), and only confirmed or failed can move it (T29).
 */
class GraphRunner(
    private val graph: RunnerGraph,
    private val seats: Map<String, Seat>,
    private val store: CheckpointStore,
    private val rules: AdvocateRules = AdvocateRules(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val fold = Fold(graph)
    private val rank: Map<String, Int> = requireNotNull(GraphValidator.minHeapOrder(graph)) { "Graph ${graph.id} has a cycle." }
        .withIndex().associate { it.value to it.index }
    private val incoming = graph.forwardEdges.groupBy { it.to }
    private val advice = Advocate.simulate(graph, rules)
    private val maxCostMicro: Long = requireNotNull(Money.micro(graph.limits.maxCostUsd)) { "max_cost_usd must be finite and >= 0." }

    /** Pins a thread to the exact graph file it started with (canonical JSON), so a resume can never continue it with another one. */
    val graphSha256: String = graph.canonicalSha256.also { require(it.isNotEmpty()) { "Load graphs with GraphLoader so they carry their canonical hash." } }

    /** S = fold(apply, Λ) for a thread, read only from its log (the replay gate compares this with the live state). */
    fun replay(threadId: String): SpecState = fold.fold(store.read(threadId))

    /** The state the engine itself reached on the last call for [threadId] (applied record by record as it wrote). */
    fun liveState(threadId: String): SpecState? = live[threadId]
    private val live = HashMap<String, SpecState>()

    fun start(threadId: String, input: String): RunOutcome {
        require(store.read(threadId).isEmpty()) { "Thread $threadId already has a log; resume it instead." }
        if (advice.verdict == Verdict.REFUSE) return RunOutcome.Refused(advice)
        val t = RunThread(threadId, mutableListOf(), fold.empty())
        if (!t.write(RUN, NodeState.READY, input, "graph=${graph.id} v${graph.version} sha=$graphSha256 started=${clock()} ${LogMeta.V2}")) return storeFailed(RUN)
        return drive(t)
    }

    fun resume(threadId: String, answer: Answer? = null): RunOutcome {
        val records = try { store.read(threadId) } catch (e: CorruptLogException) {
            return RunOutcome.Stopped("The log failed its check: ${e.message} Nothing was run.")
        }
        if (records.isEmpty()) return RunOutcome.Stopped("No log for thread $threadId.")
        LogVerifier.verify(records)?.let { return RunOutcome.Stopped("The log failed its check: $it Nothing was run.") }
        pinProblem(records)?.let { return RunOutcome.Stopped(it) }
        if (LogMeta.V2 !in LogMeta.body(records.first().note).split(" ")) {
            return RunOutcome.Stopped("This thread was started under log v1. It stays readable and verifiable, but it cannot be resumed. Start a new --thread.")
        }
        val t = RunThread(threadId, records.toMutableList(), fold.fold(records))
        if (t.s.absorbing) return ended(t)
        if (answer != null) input(t, answer)?.let { return it }
        return drive(t)
    }

    /** Steps 1 to 4 for an input x ≠ ⊥. Returns an outcome when the input ends the call, else null (drive on). */
    private fun input(t: RunThread, a: Answer): RunOutcome? {
        val s = t.s
        if (s.absorbing) return ended(t) // Step 1: identity, no record
        if (a.stop) { // Step 2
            if (!t.write(RUN, NodeState.ERROR, null, "stopped: user_stop")) return storeFailed(RUN)
            return RunOutcome.Stopped("Chi stopped the run. The log is sealed.")
        }
        val parked = s.sigma as? SpecState.Status.Parked
            ?: return RunOutcome.NoChange("Nothing is waiting for an answer, so ${a.nodeId} was not changed.") // Step 4
        val v = parked.v
        if (a.nodeId != v) return RunOutcome.NoChange("Step ${a.nodeId} is not waiting; $v is. Nothing changed.")
        val node = graph.nodeById.getValue(v)
        val ok = when (parked.reason) {
            SpecState.ParkReason.GATE -> when {
                a.escalate -> t.write(v, NodeState.AWAITING_APPROVAL, null, ESCALATED)
                !a.approve -> t.write(v, NodeState.ERROR, null, REJECTED)
                node.kind == NodeKind.BRANCH -> {
                    val pick = a.output ?: return RunOutcome.NoChange("Pick a condition for $v; nothing was changed.")
                    // A loop edge uses the loop reset path; a forward path records the chosen edge directly.
                    val loop = graph.edges.firstOrNull { it.from == v && it.isLoop && it.condition == pick }
                    if (loop != null) return branch(t, node, pick)
                    t.write(v, NodeState.DONE, pick, PICKED)
                }
                a.output != null -> t.write(v, NodeState.DONE, a.output, EDITED + if (a.private) Fold.PRIV_FLAG else "")
                else -> t.write(v, NodeState.DONE, t.inputFor(v), APPROVED)
            }
            SpecState.ParkReason.ASK -> when {
                a.escalate -> t.write(v, NodeState.AWAITING_APPROVAL, null, ESCALATED)
                !a.approve -> t.write(v, NodeState.ERROR, null, REJECTED)
                else -> t.write(v, NodeState.READY, null, APPROVED)
            }
            // T29 (and the Sprint 4 High finding): an interrupted send or a hold can never be escalated
            // back into a wait that runs the seat again. Only confirmed (with what it spent) or failed.
            SpecState.ParkReason.INFLIGHT, SpecState.ParkReason.HOLD -> when {
                a.escalate -> return RunOutcome.NoChange("$v was already sent or is held; it cannot be escalated. Answer with its result or reject it.")
                !a.approve -> t.write(v, NodeState.ERROR, null, if (parked.reason == SpecState.ParkReason.INFLIGHT) FAILED else REJECTED)
                a.output == null -> return RunOutcome.NoChange("Paste $v's result to confirm it; nothing was changed.")
                else -> {
                    val micro = Money.micro(a.costUsd)
                    if (a.tokens < 0 || micro == null) return RunOutcome.NoChange("The spend for $v must be a whole number of tokens and a finite cost >= 0.")
                    val drafted = a.attribution?.replace(Regex("[\\r\\n\u00a6]+"), " ")?.trim()?.take(48)?.takeIf { it.isNotEmpty() }
                    val origin = if (drafted == null) Fold.PASTED else "drafted by $drafted; accepted by Chi"
                    t.write(v, NodeState.DONE, a.output, "$origin tokens=${a.tokens} cost_micro=$micro" + if (a.private) Fold.PRIV_FLAG else "")
                }
            }
        }
        if (!ok) return storeFailed(v)
        if (t.s.sigma is SpecState.Status.Parked) return RunOutcome.Parked(v, "Escalated: $v waits for Chi with a closer look. Nothing ran.", payload(t, v))
        return null
    }

    /** Every log must carry the graph's sha256 in its first record; there is no fallback to id and version. */
    private val PIN = Regex("(?:^| )sha=(\\S*)")
    private val SHA_HEX = Regex("^[0-9a-f]{64}$")

    private fun pinProblem(records: List<LogRecord>): String? {
        val first = records.first()
        if (first.nodeId != RUN || first.seq != 0) return "The log has no start record. Nothing was run."
        // SD-03 v2 guard: exactly one sha= token in the start note, and it must be 64 lowercase hex.
        val pins = PIN.findAll(first.note).map { it.groupValues[1] }.toList()
        if (pins.isEmpty()) return "The log has no graph pin (sha=). Nothing was run. Start a new --thread."
        if (pins.size > 1) return "The log's start record has ${pins.size} graph pins (sha=); it must have one. Nothing was run."
        val sha = pins.single()
        if (!SHA_HEX.matches(sha)) return "The log's graph pin is not 64 lowercase hex characters. Nothing was run."
        return if (sha == graphSha256) null else "This thread was started with a different graph. Nothing was run. Use a new --thread for this graph."
    }

    /** The outcome for a run whose state is already final (Step 1). */
    private fun ended(t: RunThread): RunOutcome = when (val sg = t.s.sigma) {
        SpecState.Status.Done -> RunOutcome.Finished(sinksDone(t.s))
        is SpecState.Status.Stopped -> {
            val last = t.records.last()
            RunOutcome.Stopped("This thread ended (${sg.why}) at ${last.nodeId}: ${LogMeta.body(last.note)}. Nothing was run. Start a new --thread to run again.")
        }
        else -> error("not final")
    }

    private fun sinksDone(s: SpecState) = graph.nodes.filter { it.kind == NodeKind.SINK && s.d[it.id] == SpecState.Resolution.DONE }.map { it.id }

    private fun storeFailed(v: String) = RunOutcome.Stopped("The log could not be written durably at $v, so nothing was sent. Stopped.")

    private fun drive(t: RunThread): RunOutcome {
        while (true) {
            val s = t.s
            when (val sg = s.sigma) {
                SpecState.Status.Done -> return RunOutcome.Finished(sinksDone(s))
                is SpecState.Status.Stopped -> return stoppedOutcome(t, sg)
                is SpecState.Status.Parked -> return parkedOutcome(t, sg)
                SpecState.Status.Running -> Unit
            }
            // Resume after a crash between SENT and its result: park, never resend (T29).
            s.f.firstOrNull()?.let { v ->
                if (!t.write(v, NodeState.HELD, null, INTERRUPTED)) return storeFailed(v)
                return RunOutcome.Parked(v, "Step $v was interrupted mid-send. It will not be sent again on its own.")
            }
            // Step 5: termination.
            if (s.q.isEmpty()) {
                val ok = if (sinksDone(s).isNotEmpty()) t.write(RUN, NodeState.DONE, null, "done")
                else t.write(RUN, NodeState.ERROR, null, "stopped: exhausted")
                if (!ok) return storeFailed(RUN)
                continue
            }
            // Step 6: next node, dead-path elimination.
            val v = s.q.minBy { rank[it] ?: Int.MAX_VALUE }
            val node = graph.nodeById.getValue(v)
            val ins = incoming[v].orEmpty()
            if (ins.isNotEmpty() && ins.all { s.lv[it.key()] == SpecState.Liveness.DEAD }) {
                if (!t.write(v, NodeState.SKIPPED, null, "all inputs dead")) return storeFailed(v)
                continue
            }
            val input = if (node.kind == NodeKind.INPUT) t.runInput() else t.inputFor(v)
            // Step 7: A(G, S)(v), refuse first; P never overrides refuse.
            val (verdict, reasons) = verdict(s, node)
            if (verdict == Verdict.REFUSE) {
                if (!t.write(v, NodeState.ERROR, null, "refused: " + reasons.joinToString(" "))) return storeFailed(v)
                continue
            }
            if ((node.kind == NodeKind.GATE || node.kind == NodeKind.HUMAN || node.kind == NodeKind.BRANCH) && v !in s.p) {
                if (!t.write(v, NodeState.AWAITING_APPROVAL, null, node.params["ask"] ?: if (node.kind == NodeKind.BRANCH) "pick a path" else "gate")) return storeFailed(v)
                continue
            }
            // C6: bypass and mute come only after refuse and the gate check, and never apply to a gate,
            // so neither can skip a refusal, a gate, or (checked above) an in-flight send.
            if (node.kind != NodeKind.GATE && node.kind != NodeKind.HUMAN && node.kind != NodeKind.BRANCH) when (node.bypass) {
                Bypass.MUTED -> { if (!t.write(v, NodeState.MUTED, null, "muted")) return storeFailed(v); continue }
                Bypass.BYPASS -> { if (!t.write(v, NodeState.BYPASSED, input, "bypassed")) return storeFailed(v); continue }
                Bypass.NONE -> Unit
            }
            // Step 8: ask, then every budget, before anything runs.
            if (verdict == Verdict.ASK && v !in s.p) {
                if (!t.write(v, NodeState.AWAITING_APPROVAL, null, "advocate asks: " + reasons.joinToString(" "))) return storeFailed(v)
                continue
            }
            budgetProblem(s, node)?.let { why ->
                if (!t.write(v, NodeState.ERROR, null, why)) return storeFailed(v)
                continue
            }
            // Step 9: execution.
            val done = when (node.kind) {
                NodeKind.INPUT -> t.write(v, NodeState.DONE, input, "input")
                NodeKind.PROMPT -> t.write(v, NodeState.DONE, node.params["template"]?.replace("{{input}}", input) ?: input, "prompt")
                NodeKind.SINK -> t.write(v, NodeState.DONE, input, "sink: ${node.params["reason"] ?: "terminated"}")
                NodeKind.GATE, NodeKind.HUMAN -> t.write(v, NodeState.DONE, input, APPROVED) // already in P: passes
                NodeKind.BRANCH -> { branch(t, node, input.trim())?.let { return it }; true }
                NodeKind.MODEL, NodeKind.TOOL, NodeKind.DECIDE, NodeKind.SUBGRAPH -> { work(t, node, input)?.let { return it }; true }
            }
            if (!done) return storeFailed(v)
        }
    }

    /** A branch: the matching out-edge is live, the others dead (unmatched = all dead, C7 now per spec). Loops are C5. */
    private fun branch(t: RunThread, node: RunnerNode, choice: String): RunOutcome? {
        val id = node.id
        val loop = graph.edges.firstOrNull { it.from == id && it.isLoop && it.condition == choice }
        if (loop == null) return if (t.write(id, NodeState.DONE, choice, "branch")) null else storeFailed(id)
        val used = t.loopsUsed(loop)
        val max = loop.budget?.maxIterations ?: 0
        if (used >= max) {
            if (!t.write(id, NodeState.AWAITING_APPROVAL, choice, "${Fold.LOOP_SPENT} ($max); escalated to Chi")) return storeFailed(id)
            return null
        }
        for (u in Advocate.loopBody(graph, loop).sortedBy { rank[it] ?: 0 }) if (u != id && !t.write(u, NodeState.IDLE, null, "loop reset")) return storeFailed(u)
        return if (t.write(id, NodeState.READY, choice, loopNote(loop))) null else storeFailed(id)
    }

    /** Two-phase dispatch for a seat node. Returns an outcome only when the call must end now. */
    private fun work(t: RunThread, node: RunnerNode, input: String): RunOutcome? {
        val id = node.id
        if (node.mode == NodeMode.HOLD) {
            return if (t.write(id, NodeState.HELD, input, "hold: copy the prompt out")) null else storeFailed(id)
        }
        val seat = seats[node.seat]
            ?: return if (t.write(id, NodeState.HELD, input, "seat ${node.seat} unreachable; dropped back to hold")) null else storeFailed(id)
        val (tokCap, costCap) = fold.caps(id, t.s.b)
        val nodeCap = node.limits.maxTokens?.let { minOf(it, tokCap) } ?: tokCap
        // SENT is durable (fsync) before the seat is called (T12); if it cannot be written, nothing is sent.
        if (!t.write(id, NodeState.RUNNING, null, "key=${t.threadId}:$id:${Money.satAdd(t.s.b.n, 1)}")) return storeFailed(id)
        val result = runCatching { seat.run(node, input, Caps(nodeCap, costCap)) }
        val ok = result.getOrElse { e ->
            // Runtime error: stopped(error) at once, no retries until v1.4 (C1).
            return if (t.write(id, NodeState.ERROR, null, "error: ${e.message ?: e.javaClass.simpleName}")) null else storeFailed(id)
        }
        val micro = Money.micro(ok.costUsd)
        if (ok.tokens < 0 || micro == null) {
            return if (t.write(id, NodeState.ERROR, null, "error: seat ${node.seat} reported spend that is negative or not a finite number")) null else storeFailed(id)
        }
        val overflow = Money.satAdd(t.s.b.tok, ok.tokens) == Long.MAX_VALUE || Money.satAdd(t.s.b.c, micro) == Long.MAX_VALUE
        val over = overflow || ok.tokens > nodeCap || micro > costCap
        val written = if (over) t.write(id, NodeState.ERROR, null, "budget spent tokens=${ok.tokens} cost_micro=$micro" + if (overflow) " (count overflowed)" else "") // true spend logged (T05, T35)
        else t.write(id, NodeState.DONE, ok.output, "tokens=${ok.tokens} cost_micro=$micro")
        return if (written) null else storeFailed(id)
    }

    /** Step 8 budgets, overflow-safe. Null when all hold. */
    private fun budgetProblem(s: SpecState, node: RunnerNode): String? {
        val b = s.b
        val usesTokens = node.kind in SPENDING
        if (if (usesTokens) b.tok >= graph.limits.maxTokens else b.tok > graph.limits.maxTokens) return "stopped: budget tokens spent before the call"
        val kappa = node.limits.maxCostUsd?.let { Money.micro(it) ?: return "node cost limit is not a finite micro-USD amount (fail closed)" } ?: 0L
        if (b.c > maxCostMicro || kappa > maxCostMicro - b.c) return "cost budget too small before the call (kappa_micro=$kappa left_micro=${maxOf(0L, maxCostMicro - b.c)})"
        if (b.n >= graph.limits.maxNodeRuns) return "stopped: budget max_node_runs spent"
        val wall = maxOf(0L, Clock.span(s.clkStart, clock()) - s.clkParked)
        if (wall > Clock.ms(graph.limits.totalWallSeconds)) return "stopped: budget total_wall_seconds spent"
        return null
    }

    /** A(G, S)(v) (T19): the static verdict plus what only the state shows (I7: private input to a seat off the device). */
    private fun verdict(s: SpecState, node: RunnerNode): Pair<Verdict, List<String>> {
        val step = advice.steps.firstOrNull { it.nodeId == node.id }
        var v = step?.verdict ?: Verdict.ALLOW
        val reasons = step?.reasons.orEmpty().toMutableList()
        val privateIn = node.id in s.priv || incoming[node.id].orEmpty().any { s.lv[it.key()] == SpecState.Liveness.LIVE && it.from in s.priv }
        if (rules.privateStaysOnDevice && privateIn && node.kind in WORKERS && node.mode == NodeMode.TRANSMIT && node.seat !in rules.onDeviceSeats) {
            v = Verdict.REFUSE
            reasons += "Private data reaches this step at run time and it would go to seat ${node.seat}, which is not on this device."
        }
        return v to reasons
    }

    private fun stoppedOutcome(t: RunThread, sg: SpecState.Status.Stopped): RunOutcome {
        val last = t.records.last()
        val body = LogMeta.body(last.note)
        return RunOutcome.Stopped(when (sg.why) {
            "rejected" -> "Chi rejected ${last.nodeId}. The run ends here; the log is sealed."
            "exhausted" -> "The run reached no end step (every path was skipped or dead). It did not finish."
            "budget_exceeded" -> "Step ${last.nodeId} went over the token or cost budget ($body). Stopped."
            "budget" -> "Step ${last.nodeId} was not called: $body. Stopped."
            "refused" -> "The advocate refused ${last.nodeId} at run time: ${body.removePrefix("refused: ")} Stopped."
            "user_stop" -> "Chi stopped the run. The log is sealed."
            "inflight_failed" -> "Chi marked ${last.nodeId} as failed. Stopped."
            else -> "Step ${last.nodeId} failed: ${body.removePrefix("error: ")}. Stopped (no retries)."
        })
    }

    private fun parkedOutcome(t: RunThread, sg: SpecState.Status.Parked): RunOutcome {
        val v = sg.v
        return when (sg.reason) {
            SpecState.ParkReason.GATE -> RunOutcome.Parked(v, waitReason(t, v), payload(t, v))
            SpecState.ParkReason.ASK -> RunOutcome.Parked(v, "The advocate asks Chi before $v.", payload(t, v))
            SpecState.ParkReason.HOLD -> RunOutcome.Parked(v,
                if (LogMeta.body(t.records.last().note).startsWith("seat ")) "Seat ${graph.nodeById.getValue(v).seat} is unreachable, so $v is on hold." else "Holding $v for copy-out.")
            SpecState.ParkReason.INFLIGHT -> RunOutcome.Parked(v, "Step $v was interrupted mid-send. It will not be sent again on its own.")
        }
    }

    /** A gate never times out into a yes. Past `timeout_s` the reason says it timed out, and it stays parked. */
    private fun waitReason(t: RunThread, id: String): String {
        val node = graph.nodeById.getValue(id)
        val timeout = node.params["timeout_s"]?.toLongOrNull()
        val since = t.s.clk0[id]
        return if (timeout != null && since != null && Clock.span(since, clock()) > Clock.ms(timeout))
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
        val b = t.s.b
        return GatePayload(
            proposedAction = action,
            diff = node.params["diff"] ?: t.inputFor(id),
            maxTokens = workers.fold(0L) { a, w -> Money.satAdd(a, w.limits.maxTokens ?: graph.limits.maxTokens) }.coerceAtMost(maxOf(0L, graph.limits.maxTokens - b.tok)),
            maxCostUsd = Money.usd(workers.fold(0L) { a, w -> Money.satAdd(a, w.limits.maxCostUsd?.let { Money.micro(it) } ?: maxCostMicro) }.coerceAtMost(maxOf(0L, maxCostMicro - b.c))),
            fatTail = fat,
            sideEffects = workers.filter { Advocate.isSideEffect(it, rules) }.map { it.id },
            escalated = t.escalated(id),
        )
    }

    /** One thread: its log Λ and S = fold(apply, Λ), advanced record by record. */
    private inner class RunThread(val threadId: String, val records: MutableList<LogRecord>, var s: SpecState) {
        /** Appends one record durably and applies it. False when the store refused (T12): S is unchanged. */
        fun write(nodeId: String, state: NodeState, output: String?, rawNote: String): Boolean {
            val noteText = LogMeta.escape(rawNote)
            val now = clock()
            val body = if (state == NodeState.AWAITING_APPROVAL) "$noteText $SINCE$now" else noteText
            val note = "$body${LogMeta.SEP}${eventFor(nodeId, state, noteText)} clk=$now"
            val r = LogRecord.make(threadId, records.size, nodeId, state, output, note, records.lastOrNull()?.hash ?: LogRecord.GENESIS)
            try { store.append(r) } catch (e: java.io.IOException) { return false }
            records += r
            s = fold.apply(s, r)
            live[threadId] = s
            return true
        }

        fun runInput(): String = records.first { it.nodeId == RUN }.output ?: ""
        fun escalated(nodeId: String) = records.lastOrNull { it.nodeId == nodeId }?.let { LogMeta.body(it.note).startsWith(ESCALATED) } == true
        fun loopsUsed(edge: RunnerEdge) = records.count { it.nodeId == edge.from && LogMeta.body(it.note) == loopNote(edge) }

        /** Π(v): outputs of live predecessors, in < order. */
        fun inputFor(nodeId: String): String =
            incoming[nodeId].orEmpty().filter { s.lv[it.key()] == SpecState.Liveness.LIVE }
                .sortedBy { rank[it.from] ?: 0 }.joinToString("\n") { s.m[it.from] ?: "" }
    }

    private fun loopNote(edge: RunnerEdge) = "loop ${edge.from}->${edge.to}"

    /** T36: the event name stored in every record, one fixed table. */
    private fun eventFor(nodeId: String, state: NodeState, body: String): String = when {
        nodeId == RUN -> when (state) {
            NodeState.DONE -> "DONE"
            NodeState.ERROR -> "STOPPED"
            else -> "RUN"
        }
        state == NodeState.RUNNING -> "SENT"
        state == NodeState.AWAITING_APPROVAL -> if (body.startsWith(ESCALATED)) "ESCALATED" else "PARKED"
        state == NodeState.DONE -> when {
            body == APPROVED -> "APPROVED"
            body.startsWith(EDITED) -> "EDITED"
            Fold.isConfirmed(body) -> "CONFIRMED"
            body == PICKED -> "PICKED"
            else -> "RESULT"
        }
        state == NodeState.READY -> when {
            body == APPROVED -> "APPROVED_ASK"
            body.startsWith("loop ") -> "LOOP"
            else -> "READY"
        }
        state == NodeState.HELD -> if (body == INTERRUPTED) "INFLIGHT" else "HELD"
        state == NodeState.ERROR -> when {
            body == REJECTED -> "REJECTED"
            body == FAILED -> "FAILED"
            body.startsWith("refused: ") -> "REFUSED"
            body.startsWith("budget spent") || body.startsWith("cost budget") || body.startsWith("stopped: ") -> "STOPPED"
            else -> "ERROR"
        }
        state == NodeState.IDLE -> "RESET"
        else -> state.name
    }

    private companion object {
        const val RUN = Fold.RUN_ID
        const val APPROVED = "approved by Chi"
        const val ESCALATED = "escalated to Chi"
        const val EDITED = "edited by Chi"
        const val PICKED = "path picked by Chi"
        const val REJECTED = "rejected by Chi"
        const val FAILED = "inflight failed"
        const val INTERRUPTED = "interrupted mid-send; check whether it went out, then paste the result"
        const val SINCE = "since="
        val WORKERS = setOf(NodeKind.MODEL, NodeKind.TOOL, NodeKind.DECIDE, NodeKind.SUBGRAPH)
        val SPENDING = Fold.SPENDING_KINDS
    }
}
