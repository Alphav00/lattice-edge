package dev.lattice.edge.runner

import java.util.SortedMap
import java.util.SortedSet
import java.util.TreeMap
import java.util.TreeSet

/**
 * Spec v1.3.1 state S (PETE-MATH-SUMMARY.md, "Variables"): the 12 derived fields. Λ is the log itself.
 * S is never stored: it is rebuilt only by [Fold.fold] over Λ, and the engine keeps it current by
 * applying each record it appends with the same [Fold.apply] (T14, T31, T37). Collections are
 * sorted so two states compare, and print ([canonical]), bit for bit.
 */
data class SpecState(
    val sigma: Status,
    val p: SortedSet<String>,
    val d: SortedMap<String, Resolution>,
    val lv: SortedMap<String, Liveness>,
    val q: SortedSet<String>,
    val m: SortedMap<String, String>,
    val b: Budget,
    val f: SortedSet<String>,
    val priv: SortedSet<String>,
    val clkStart: Long,
    val clkParked: Long,
    val clk0: SortedMap<String, Long>,
) {
    enum class Resolution { PENDING, DONE, SKIPPED }
    enum class Liveness { UNKNOWN, LIVE, DEAD }
    enum class ParkReason { GATE, ASK, INFLIGHT, HOLD }

    sealed class Status {
        object Running : Status() { override fun toString() = "running" }
        data class Parked(val v: String, val reason: ParkReason) : Status() { override fun toString() = "parked($v,${reason.name.lowercase()})" }
        data class Stopped(val why: String) : Status() { override fun toString() = "stopped($why)" }
        object Done : Status() { override fun toString() = "done" }
    }

    data class Budget(val tok: Long, val c: Long, val n: Long)

    /** One line per field, stable order: the replay gate compares these strings. */
    fun canonical(): String = listOf(
        "sigma=$sigma", "P=$p", "D=$d", "Lv=$lv", "Q=$q", "M=$m", "B=$b", "F=$f", "Priv=$priv",
        "clk_start=$clkStart", "clk_parked=$clkParked", "clk0=$clk0",
    ).joinToString("\n")

    val absorbing: Boolean get() = sigma is Status.Stopped || sigma == Status.Done
}

/** Edge key in Lv: "from->to#condition". */
fun RunnerEdge.key(): String = "$from->$to#${condition ?: ""}"

/**
 * fold(apply, Λ). [apply] reads only the record (node, state, output, note body, event, clk) and the
 * graph G, never the clock or a seat, so replaying a log gives the same S every time.
 */
class Fold(private val graph: RunnerGraph) {
    private val ef = graph.forwardEdges
    private val ins = ef.groupBy { it.to }
    private val outs = ef.groupBy { it.from }
    private val staticPrivate = graph.nodes.filter { it.params["private"] == "true" }.map { it.id }

    private val maxCostMicro: Long = Money.micro(graph.limits.maxCostUsd) ?: 0L

    /** Caps(v) = (N_tok - tok if uses_tokens(v) else 0, C_max - c), never negative (T04, T35). */
    fun caps(v: String, b: SpecState.Budget): Pair<Long, Long> {
        val node = graph.nodeById[v]
        val uses = node?.kind in SPENDING_KINDS
        // W2-4: the node's own caps bound one run of v, inside what is left of the run's caps.
        val runTok = maxOf(0L, graph.limits.maxTokens - b.tok)
        val tok = if (uses) node?.limits?.maxTokens?.let { minOf(it, runTok) } ?: runTok else 0L
        val runCost = maxOf(0L, maxCostMicro - b.c)
        val nodeCost = node?.limits?.maxCostUsd?.let { Money.micro(it) }
        return tok to (nodeCost?.let { minOf(it, runCost) } ?: runCost)
    }

    fun empty(): SpecState = SpecState(
        SpecState.Status.Running, TreeSet(), TreeMap(), TreeMap(), TreeSet(), TreeMap(),
        SpecState.Budget(0, 0, 0), TreeSet(), TreeSet(), 0, 0, TreeMap(),
    )

    /** AR-2: a log must begin with the run's own start record. No log is not a running run, so it is refused. */
    fun fold(records: List<LogRecord>): SpecState {
        val first = records.firstOrNull() ?: throw CorruptLogException("The log is empty.")
        if (first.seq != 0 || first.nodeId != RUN_ID || (LogMeta.event(first.note) ?: "RUN") != "RUN") throw CorruptLogException("Record 0 is not the run's start record.")
        return records.fold(empty()) { s, r -> apply(s, r) }
    }

    fun apply(s0: SpecState, r: LogRecord): SpecState {
        val e = Mut(s0)
        val v = r.nodeId
        val body = LogMeta.body(r.note)
        val clk = LogMeta.clk(r.note) ?: 0L
        when (LogMeta.event(r.note) ?: r.state.name) {
            "RUN" -> {
                e.clkStart = body.substringAfter("started=").substringBefore(" ").toLongOrNull() ?: clk
                graph.nodes.forEach { e.d[it.id] = SpecState.Resolution.PENDING }
                ef.forEach { e.lv[it.key()] = SpecState.Liveness.UNKNOWN }
                graph.nodes.filter { ins[it.id].isNullOrEmpty() }.forEach { e.q += it.id }
                e.priv += staticPrivate
                e.sigma = SpecState.Status.Running
            }
            "DONE" -> if (v == RUN_ID) e.sigma = SpecState.Status.Done
            "SENT" -> { e.f += v; e.clk0[v] = clk }
            "RESULT" -> {
                val spend = Spend.parse(body)
                if (spend != null) { e.f -= v; e.clk0.remove(v); e.spend(spend.first, spend.second) } else e.b = e.b.copy(n = Money.satAdd(e.b.n, 1))
                e.resolveDone(v, r.output ?: "", false)
            }
            "BYPASSED" -> e.resolveDone(v, r.output ?: "", false)
            "SKIPPED", "MUTED" -> e.resolveSkipped(v)
            "PARKED" -> {
                val node = graph.nodeById[v]
                val gate = node?.kind == NodeKind.GATE || node?.kind == NodeKind.HUMAN || node?.kind == NodeKind.BRANCH || body.startsWith(LOOP_SPENT)
                e.sigma = SpecState.Status.Parked(v, if (gate) SpecState.ParkReason.GATE else SpecState.ParkReason.ASK)
                e.clk0[v] = clk
            }
            "ESCALATED" -> Unit
            "HELD" -> { e.sigma = SpecState.Status.Parked(v, SpecState.ParkReason.HOLD); e.clk0[v] = clk }
            "INFLIGHT" -> e.sigma = SpecState.Status.Parked(v, SpecState.ParkReason.INFLIGHT)
            "APPROVED", "EDITED", "PICKED" -> {
                e.unpark(v, clk); e.p += v
                e.resolveDone(v, r.output ?: "", body.endsWith(PRIV_FLAG))
                e.sigma = SpecState.Status.Running
            }
            "APPROVED_ASK" -> { e.unpark(v, clk); e.p += v; e.sigma = SpecState.Status.Running }
            "CONFIRMED" -> {
                e.f -= v; e.unpark(v, clk)
                val spendText = body.substringAfter("tokens=", "").let { if (it.isEmpty()) "" else "tokens=$it" }
                val (dt, dc) = Spend.parse(spendText) ?: (0L to 0L)
                val (tokCap, cCap) = caps(v, e.b)
                val over = e.spend(dt, dc)
                if (over || dt > tokCap || dc > cCap) e.sigma = SpecState.Status.Stopped("budget_exceeded")
                else { e.resolveDone(v, r.output ?: "", body.endsWith(PRIV_FLAG)); e.sigma = SpecState.Status.Running }
            }
            "FAILED" -> { e.f -= v; e.clk0.remove(v); e.sigma = SpecState.Status.Stopped("inflight_failed") }
            "REJECTED" -> { e.clk0.remove(v); e.sigma = SpecState.Status.Stopped("rejected") }
            "REFUSED" -> e.sigma = SpecState.Status.Stopped("refused")
            "ERROR" -> { e.f -= v; e.clk0.remove(v); e.sigma = SpecState.Status.Stopped("error") }
            "STOPPED" -> {
                val spend = Spend.parse(body.removePrefix("budget spent "))
                if (spend != null && body.startsWith("budget spent tokens=")) {
                    e.f -= v; e.clk0.remove(v); e.spend(spend.first, spend.second)
                    e.sigma = SpecState.Status.Stopped("budget_exceeded")
                } else {
                    e.sigma = SpecState.Status.Stopped(body.substringAfter("stopped: ", "budget").substringBefore(" "))
                }
            }
            "RESET" -> e.reset(v)
            "LOOP" -> {
                val to = body.substringAfter("->", "")
                e.unpark(v, clk)
                e.reset(v)
                e.sigma = SpecState.Status.Running
                if (to.isNotEmpty() && e.d[to] == SpecState.Resolution.PENDING) e.q += to
            }
            else -> Unit // READY and other informational records change nothing
        }
        return e.freeze()
    }

    private inner class Mut(s: SpecState) {
        var sigma = s.sigma
        val p = TreeSet(s.p); val d = TreeMap(s.d); val lv = TreeMap(s.lv); val q = TreeSet(s.q); val m = TreeMap(s.m)
        var b = s.b; val f = TreeSet(s.f); val priv = TreeSet(s.priv)
        var clkStart = s.clkStart; var clkParked = s.clkParked; val clk0 = TreeMap(s.clk0)

        fun freeze() = SpecState(sigma, p, d, lv, q, m, b, f, priv, clkStart, clkParked, clk0)

        /** B += (dt, dc, 1), saturating. True when the add saturated (overflow = stop, T05). */
        fun spend(dt: Long, dc: Long): Boolean {
            val t = Money.satAdd(b.tok, dt); val c = Money.satAdd(b.c, dc)
            b = SpecState.Budget(t, c, Money.satAdd(b.n, 1))
            return t == Long.MAX_VALUE || c == Long.MAX_VALUE
        }

        /** UnparkClock(v, clk), overflow-safe (T37). */
        fun unpark(v: String, clk: Long) {
            val since = clk0.remove(v) ?: return
            clkParked = Money.satAdd(clkParked, Clock.span(since, clk))
        }

        fun resolveDone(v: String, y: String, editPriv: Boolean) {
            m[v] = y; d[v] = SpecState.Resolution.DONE
            val node = graph.nodeById[v]
            if (v in staticPrivate || editPriv || ins[v].orEmpty().any { lv[it.key()] == SpecState.Liveness.LIVE && it.from in priv }) priv += v
            outs[v].orEmpty().forEach {
                lv[it.key()] = if (node?.kind == NodeKind.BRANCH && it.condition != null && it.condition != y) SpecState.Liveness.DEAD else SpecState.Liveness.LIVE
            }
            advance(v)
        }

        fun resolveSkipped(v: String) {
            d[v] = SpecState.Resolution.SKIPPED
            outs[v].orEmpty().forEach { lv[it.key()] = SpecState.Liveness.DEAD }
            advance(v)
        }

        /** Advance(v): over live and dead out-edges alike (T02, T32). */
        fun advance(v: String) {
            q -= v
            outs[v].orEmpty().forEach { e ->
                val w = e.to
                if (d[w] == SpecState.Resolution.PENDING && ins[w].orEmpty().all { lv[it.key()] != SpecState.Liveness.UNKNOWN }) q += w
            }
        }

        /** A loop reset (C5): the node is pending again, its outputs unknown, and nothing downstream is ready. */
        fun reset(v: String) {
            // I6: re-entering a loop clears the node's human authorization, so a gate inside the loop
            // asks again. Priv is kept: a taint, once present, never washes out (I7).
            d[v] = SpecState.Resolution.PENDING; m.remove(v); q -= v; p -= v
            outs[v].orEmpty().forEach { lv[it.key()] = SpecState.Liveness.UNKNOWN; if (d[it.to] == SpecState.Resolution.PENDING) q -= it.to }
        }
    }

    companion object {
        const val RUN_ID = "@run"
        const val LOOP_SPENT = "loop budget spent"
        const val PASTED = "pasted by Chi"
        const val DRAFTED = "drafted by "
        /** True for a hold/inflight confirm, whether Chi pasted the words or accepted a draft. */
        fun isConfirmed(body: String): Boolean = body.startsWith(PASTED) || body.startsWith(DRAFTED)
        const val PRIV_FLAG = " priv=true"
        val SPENDING_KINDS = setOf(NodeKind.MODEL, NodeKind.DECIDE, NodeKind.SUBGRAPH)
    }
}

/** "tokens=N cost_micro=M" as written by the runner itself. */
object Spend {
    fun parse(body: String): Pair<Long, Long>? {
        val s = body.trim()
        if (!s.startsWith("tokens=")) return null
        val t = s.removePrefix("tokens=").substringBefore(" ").toLongOrNull() ?: return null
        val c = s.substringAfter(" cost_micro=", "").substringBefore(" ").toLongOrNull() ?: return null
        return t to c
    }
}

/** Overflow-safe clock and timeout math (T37 with T05; Sprint 4 audit). */
object Clock {
    /** max(0, b - a) without wrapping. */
    fun span(a: Long, b: Long): Long = if (b <= a) 0L else runCatching { Math.subtractExact(b, a) }.getOrDefault(Long.MAX_VALUE)
    /** seconds * 1000, saturating. */
    fun ms(seconds: Long): Long = if (seconds <= 0) 0L else runCatching { Math.multiplyExact(seconds, 1000L) }.getOrDefault(Long.MAX_VALUE)
}
