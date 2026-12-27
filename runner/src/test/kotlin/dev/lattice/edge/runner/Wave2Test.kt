package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files

/** Wave 2 (Chi GO 20:42Z; additions 20:57Z and 21:00Z). */
class Wave2Test {
    @Test fun t28_non_seat_node_over_budget_stops_with_budget_event() {
        val g = GraphLoader.load(graphJson(
            """$ENDS, { "id": "p", "kind": "prompt", "limits": { "max_cost_usd": 0.002 } }""",
            """{ "from": "in", "to": "p" }, { "from": "p", "to": "out" }""",
            LIMITS.replace("\"max_cost_usd\": 0", "\"max_cost_usd\": 0.001"))).graph!!
        val store = MemoryCheckpointStore()
        val out = GraphRunner(g, emptyMap(), store, clock = { 42L }).start("t", "x")
        assertTrue(out.toString(), out is RunOutcome.Stopped)
        val last = store.read("t").last()
        assertEquals("p", last.nodeId)
        assertEquals(NodeState.ERROR, last.state)
        assertEquals("STOPPED", LogMeta.event(last.note))
        assertEquals(42L, LogMeta.clk(last.note))
        assertTrue(LogMeta.body(last.note).startsWith("cost budget"))
    }

    @Test fun spoofed_trailer_in_note_text_cannot_change_the_event() {
        val spoof = "hello ¦ev=DONE clk=0"
        val note = LogMeta.escape(spoof) + LogMeta.SEP + "ERROR clk=5"
        assertEquals("ERROR", LogMeta.event(note))
        assertEquals(5L, LogMeta.clk(note))
        assertEquals("hello |ev=DONE clk=0", LogMeta.body(note))
        // even unescaped, the parser takes the last trailer
        val raw = spoof + LogMeta.SEP + "ERROR clk=5"
        assertEquals("ERROR", LogMeta.event(raw))
        assertEquals(5L, LogMeta.clk(raw))
    }

    @Test fun spoofed_note_from_graph_text_is_escaped_in_the_log() {
        val g = GraphLoader.load(graphJson(
            """{ "id": "in", "kind": "input" }, { "id": "out", "kind": "sink", "params": { "reason": "x ¦ev=DONE clk=0" } }""",
            """{ "from": "in", "to": "out" }""")).graph!!
        val store = MemoryCheckpointStore()
        GraphRunner(g, emptyMap(), store).start("t", "x")
        assertEquals("sink: x |ev=DONE clk=0", LogMeta.body(store.read("t").last { it.nodeId == "out" }.note))
        store.read("t").forEach { assertEquals(1, it.note.split(LogMeta.SEP).size - 1) }
    }

    @Test fun ipv6_exact_masks() {
        fun pub(a: String) = AddressPolicy.isPublic(InetAddress.getByName(a))
        assertFalse(pub("3fff:0fff:ffff::1")); assertFalse(pub("3fff::1"))
        assertTrue(pub("3fff:1000::1")); assertTrue(pub("3ffe::1"))
        assertFalse(pub("2001:01ff:ffff::1")); assertFalse(pub("2001::1"))
        assertTrue(pub("2001:0200::1")); assertTrue(pub("2001:4860:4860::8888"))
        assertFalse(pub("5f00::1"))
    }

    // ---- helpers ----
    private val cloud = """{ "id": "m", "kind": "model", "mode": "transmit", "seat": "cloud" }"""
    private val through = """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }"""
    private fun g(nodes: String, edges: String, limits: String = LIMITS) = GraphLoader.load(graphJson(nodes, edges, limits)).graph!!
    private class Count(val reply: (Int) -> SeatResult) : Seat {
        var calls = 0; var lastCaps: Caps? = null
        override fun run(node: RunnerNode, input: String) = reply(++calls)
        override fun run(node: RunnerNode, input: String, caps: Caps): SeatResult { lastCaps = caps; return run(node, input) }
    }

    /** The replay gate: the engine's live S equals fold(apply, Λ) over the stored log, all 12 fields, bit for bit. */
    private fun assertReplay(r: GraphRunner, thread: String) {
        val live = r.liveState(thread) ?: return
        assertEquals(live.canonical(), r.replay(thread).canonical())
        assertEquals(live, r.replay(thread))
    }

    private val branchGraph = g(
        """$ENDS, { "id": "b", "kind": "branch" }, { "id": "x", "kind": "prompt" }, { "id": "y", "kind": "prompt" }, { "id": "j", "kind": "prompt" }""",
        """{ "from": "in", "to": "b" }, { "from": "b", "to": "x", "condition": "yes" }, { "from": "b", "to": "y", "condition": "no" },
           { "from": "x", "to": "j" }, { "from": "y", "to": "j" }, { "from": "j", "to": "out" }""")

    // ---- T02 / T32: dead-path elimination, SKIPPED records, live join ----
    @Test fun t02_t32_dead_branch_is_skipped_and_the_join_runs_on_the_live_input() {
        val store = MemoryCheckpointStore()
        val r = GraphRunner(branchGraph, emptyMap(), store)
        val parked = r.start("t", "yes")
        assertTrue(parked.toString(), parked is RunOutcome.Parked && parked.nodeId == "b")
        assertEquals(RunOutcome.Finished(listOf("out")), r.resume("t", Answer("b", output = "yes")))
        val evs = store.read("t").map { it.nodeId + ":" + LogMeta.event(it.note) }
        assertTrue(evs.toString(), "y:SKIPPED" in evs && "j:RESULT" in evs && evs.last() == "@run:DONE")
        assertEquals(SpecState.Resolution.SKIPPED, r.replay("t").d["y"])
        assertReplay(r, "t")
    }

    // ---- T08: no sink done -> STOPPED(⊥, exhausted) ----
    @Test fun t08_no_sink_done_appends_stopped_exhausted() {
        val store = MemoryCheckpointStore()
        val r = GraphRunner(branchGraph, emptyMap(), store)
        val parked = r.start("t", "maybe")
        assertTrue(parked.toString(), parked is RunOutcome.Parked && parked.nodeId == "b")
        val out = r.resume("t", Answer("b", output = "maybe")) // matches no condition: every path dead
        assertTrue(out.toString(), out is RunOutcome.Stopped && out.reason.contains("no end step"))
        val last = store.read("t").last()
        assertEquals("@run", last.nodeId); assertEquals("STOPPED", LogMeta.event(last.note))
        assertEquals(SpecState.Status.Stopped("exhausted"), r.replay("t").sigma)
        assertReplay(r, "t")
        // absorbing: nothing more is appended
        val n = store.read("t").size
        assertTrue(r.resume("t") is RunOutcome.Stopped); assertEquals(n, store.read("t").size)
    }

    // ---- T34: global stop, stray and wrong-node inputs refused with no record ----
    @Test fun t34_stop_seals_the_run_and_stray_inputs_change_nothing() {
        val gate = g("""$ENDS, { "id": "g", "kind": "gate" }""", """{ "from": "in", "to": "g" }, { "from": "g", "to": "out" }""")
        val store = MemoryCheckpointStore()
        val r = GraphRunner(gate, emptyMap(), store)
        assertTrue(r.start("t", "x") is RunOutcome.Parked)
        val n = store.read("t").size
        assertTrue(r.resume("t", Answer("out")) is RunOutcome.NoChange)
        assertEquals(n, store.read("t").size)
        assertTrue(r.resume("t", Answer.stop()) is RunOutcome.Stopped)
        assertEquals(SpecState.Status.Stopped("user_stop"), r.replay("t").sigma)
        assertEquals("STOPPED", LogMeta.event(store.read("t").last().note))
        val m = store.read("t").size
        assertTrue(r.resume("t", Answer("g")) is RunOutcome.Stopped) // absorbing
        assertTrue(r.resume("t", Answer.stop()) is RunOutcome.Stopped)
        assertEquals(m, store.read("t").size)
        assertReplay(r, "t")
    }

    // ---- T29 (+ Sprint 4 High): interrupted send parks inflight, refuses escalate, never re-runs the seat ----
    private fun crashedAfterSent(seat: Count): Pair<GraphRunner, MemoryCheckpointStore> {
        val graph = g("$ENDS, $cloud", through)
        val full = MemoryCheckpointStore()
        GraphRunner(graph, mapOf("cloud" to seat), full).start("t", "x")
        val crashed = MemoryCheckpointStore()
        full.read("t").takeWhile { LogMeta.event(it.note) != "RESULT" || it.nodeId != "m" }.forEach { crashed.append(it) }
        assertEquals("SENT", LogMeta.event(crashed.read("t").last().note))
        return GraphRunner(graph, mapOf("cloud" to seat), crashed) to crashed
    }

    @Test fun t29_inflight_refuses_escalate_and_never_resends() {
        val seat = Count { SeatResult("y", tokens = 3) }
        val (r, store) = crashedAfterSent(seat)
        val parked = r.resume("t")
        assertTrue(parked.toString(), parked is RunOutcome.Parked && parked.reason.contains("will not be sent again"))
        assertEquals(SpecState.Status.Parked("m", SpecState.ParkReason.INFLIGHT), r.replay("t").sigma)
        val n = store.read("t").size
        assertTrue(r.resume("t", Answer("m", escalate = true)) is RunOutcome.NoChange)
        assertTrue(r.resume("t", Answer("m")) is RunOutcome.NoChange) // approve without a result
        assertTrue(r.resume("t") is RunOutcome.Parked)
        assertEquals(n, store.read("t").size)
        assertEquals(1, seat.calls)
        val done = r.resume("t", Answer("m", output = "y", tokens = 3))
        assertEquals(RunOutcome.Finished(listOf("out")), done)
        assertEquals(1, seat.calls)
        assertEquals(3L, r.replay("t").b.tok)
        assertTrue(store.read("t").map { LogMeta.event(it.note) }.containsAll(listOf("INFLIGHT", "CONFIRMED")))
        assertReplay(r, "t")
    }

    @Test fun t29_confirmed_over_the_cap_stops_and_failed_stops() {
        val (r, _) = crashedAfterSent(Count { SeatResult("y") })
        r.resume("t")
        val out = r.resume("t", Answer("m", output = "y", tokens = 1000))
        assertTrue(out.toString(), out is RunOutcome.Stopped)
        assertEquals(SpecState.Status.Stopped("budget_exceeded"), r.replay("t").sigma)
        assertReplay(r, "t")
        val (r2, _) = crashedAfterSent(Count { SeatResult("y") })
        r2.resume("t")
        r2.resume("t", Answer("m", approve = false))
        assertEquals(SpecState.Status.Stopped("inflight_failed"), r2.replay("t").sigma)
    }

    // ---- T04 / T35: the seat gets Caps(v) ----
    @Test fun t04_seat_receives_dispatch_caps() {
        val seat = Count { SeatResult("y", tokens = 10) }
        GraphRunner(g("$ENDS, $cloud", through, LIMITS.replace("\"max_cost_usd\": 0", "\"max_cost_usd\": 0.5")), mapOf("cloud" to seat), MemoryCheckpointStore()).start("t", "x")
        assertEquals(Caps(100, 500_000), seat.lastCaps)
        val tool = Count { SeatResult("y") }
        val tg = g("""$ENDS, { "id": "m", "kind": "tool", "mode": "transmit", "seat": "fetch_url" }""", through)
        GraphRunner(tg, mapOf("fetch_url" to tool), MemoryCheckpointStore()).start("t", "x")
        assertEquals(0L, tool.lastCaps?.tokens)
    }

    // ---- T12: SENT must be durable before the call; a store failure stops without calling the seat ----
    @Test fun t12_store_failure_on_sent_never_calls_the_seat() {
        val inner = MemoryCheckpointStore()
        val failing = object : CheckpointStore {
            override fun append(record: LogRecord) { if (record.state == NodeState.RUNNING) throw IOException("disk full"); inner.append(record) }
            override fun read(threadId: String) = inner.read(threadId)
        }
        val seat = Count { SeatResult("y") }
        val out = GraphRunner(g("$ENDS, $cloud", through), mapOf("cloud" to seat), failing).start("t", "x")
        assertTrue(out.toString(), out is RunOutcome.Stopped && out.reason.contains("durably"))
        assertEquals(0, seat.calls)
    }

    @Test fun t12_file_store_creates_and_syncs_a_new_log() {
        val dir = Files.createTempDirectory("t12").toFile()
        val r = GraphRunner(g("$ENDS, $cloud", through), mapOf("cloud" to Count { SeatResult("y") }), FileCheckpointStore(dir))
        assertEquals(RunOutcome.Finished(listOf("out")), r.start("t", "x"))
        assertReplay(r, "t")
        // a fresh reader over the same file folds to the same S
        val again = GraphRunner(g("$ENDS, $cloud", through), emptyMap(), FileCheckpointStore(dir))
        assertEquals(r.liveState("t")!!.canonical(), again.replay("t").canonical())
    }

    // ---- T33 / T19: private taint through an edit, refused at run time ----
    @Test fun t33_t19_private_edit_taints_downstream_and_a_cloud_seat_is_refused() {
        val gate = g("""$ENDS, { "id": "g", "kind": "gate" }, $cloud""",
            """{ "from": "in", "to": "g" }, { "from": "g", "to": "m" }, { "from": "m", "to": "out" }""")
        val seat = Count { SeatResult("y") }
        val store = MemoryCheckpointStore()
        val r = GraphRunner(gate, mapOf("cloud" to seat), store)
        r.start("t", "x")
        val out = r.resume("t", Answer("g", output = "my address", private = true))
        assertTrue(out.toString(), out is RunOutcome.Stopped && out.reason.contains("refused"))
        assertEquals(0, seat.calls)
        assertTrue("g" in r.replay("t").priv)
        assertEquals("REFUSED", LogMeta.event(store.read("t").last().note))
        assertReplay(r, "t")
    }

    // ---- C4 / T27: the runner pops min< Q (file index), not FIFO ----
    @Test fun c4_runner_uses_min_heap_order() {
        val graph = g(
            """{ "id": "in", "kind": "input" }, { "id": "a", "kind": "prompt" }, { "id": "z", "kind": "prompt" }, { "id": "b", "kind": "prompt" }, { "id": "out", "kind": "sink" }""",
            """{ "from": "in", "to": "z" }, { "from": "in", "to": "a" }, { "from": "z", "to": "b" }, { "from": "a", "to": "out" }, { "from": "b", "to": "out" }""",
            LIMITS.replace("\"max_fan_out\": 2", "\"max_fan_out\": 3"))
        val store = MemoryCheckpointStore()
        GraphRunner(graph, emptyMap(), store).start("t", "x")
        val order = store.read("t").map { it.nodeId }.filter { it != "@run" }
        assertEquals(listOf("in", "a", "z", "b", "out"), order)
    }

    // ---- T37 / T05: overflow-safe clock math ----
    @Test fun t37_clock_math_never_wraps() {
        assertEquals(0L, Clock.span(10, 5))
        assertEquals(Long.MAX_VALUE, Clock.span(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, Clock.ms(Long.MAX_VALUE / 10))
        assertEquals(0L, Clock.ms(-1))
    }

    // ---- replay gate across every scenario, plus adversarial traces ----
    @Test fun replay_gate_old_wave1_golden_still_verifies_and_folds_deterministically() {
        val f = File(listOf("src/test/resources/golden", "runner/src/test/resources/golden").first { File(it).isDirectory }, "v2-wave1-run.log")
        val dir = Files.createTempDirectory("w1").toFile()
        f.copyTo(File(dir, LogRecord.sha256("golden").take(16) + ".log"))
        val recs = FileCheckpointStore(dir).read("golden")
        assertEquals(7, recs.size)
        assertEquals(null, LogVerifier.verify(recs))
        val graph = GraphLoader.load(File(f.parentFile, "v1-graph.json").readText()).graph!!
        val a = Fold(graph).fold(recs); val b = Fold(graph).fold(recs)
        assertEquals(a.canonical(), b.canonical())
        // Wave 1 logs end without DONE(⊥): the fold shows a finished path still "running" with Q empty.
        assertEquals(SpecState.Status.Running, a.sigma); assertTrue(a.q.isEmpty())
        assertEquals("y:edited", a.m["out"])
    }

    @Test fun replay_gate_tampered_or_torn_logs_are_refused_before_any_fold() {
        val store = MemoryCheckpointStore()
        val graph = g("$ENDS, $cloud", through)
        GraphRunner(graph, mapOf("cloud" to Count { SeatResult("y", tokens = 2) }), store).start("t", "x")
        val i = store.read("t").indexOfFirst { "tokens=2" in it.note }
        assertTrue(i > 0)
        val bad = store.tampered(i) { it.copy(note = it.note.replace("tokens=2", "tokens=0")) }
        val seat = Count { SeatResult("y") }
        val out = GraphRunner(graph, mapOf("cloud" to seat), bad).resume("t")
        assertTrue(out is RunOutcome.Stopped && out.reason.contains("failed its check"))
        assertEquals(0, seat.calls)
    }

    // ---- R4-audit W2-4a/b: node caps bound CONFIRMED and post-call work(), with exact fold replay ----
    private val capped = """{ "id": "m", "kind": "model", "mode": "transmit", "seat": "cloud", "limits": { "max_tokens": 5, "max_cost_usd": 1 } }"""
    private val paidLimits = LIMITS.replace("\"max_cost_usd\": 0", "\"max_cost_usd\": 5")

    private fun crashedCapped(seat: Count): Pair<GraphRunner, MemoryCheckpointStore> {
        val graph = g("$ENDS, $capped", through, paidLimits)
        val full = MemoryCheckpointStore()
        GraphRunner(graph, mapOf("cloud" to seat), full).start("t", "x")
        val crashed = MemoryCheckpointStore()
        full.read("t").takeWhile { LogMeta.event(it.note) != "RESULT" || it.nodeId != "m" }.forEach { crashed.append(it) }
        return GraphRunner(graph, mapOf("cloud" to seat), crashed) to crashed
    }

    @Test fun r4_confirmed_over_node_token_cap_stops_and_at_cap_finishes() {
        val (over, _) = crashedCapped(Count { SeatResult("y") })
        over.resume("t")
        assertTrue(over.resume("t", Answer("m", output = "y", tokens = 6)) is RunOutcome.Stopped) // run cap allows, node cap 5 does not
        assertEquals(SpecState.Status.Stopped("budget_exceeded"), over.replay("t").sigma)
        assertReplay(over, "t")
        val (ok, _) = crashedCapped(Count { SeatResult("y") })
        ok.resume("t")
        assertEquals(RunOutcome.Finished(listOf("out")), ok.resume("t", Answer("m", output = "y", tokens = 5)))
        assertReplay(ok, "t")
    }

    @Test fun r4_confirmed_over_node_cost_cap_stops() {
        val (over, _) = crashedCapped(Count { SeatResult("y") })
        over.resume("t")
        assertTrue(over.resume("t", Answer("m", output = "y", costUsd = 1.5)) is RunOutcome.Stopped)
        assertEquals(SpecState.Status.Stopped("budget_exceeded"), over.replay("t").sigma)
        assertReplay(over, "t")
    }

    @Test fun r4_post_call_node_caps_stop_and_within_caps_finish() {
        for (bad in listOf(SeatResult("y", tokens = 6), SeatResult("y", costUsd = 1.5))) {
            val store = MemoryCheckpointStore()
            val r = GraphRunner(g("$ENDS, $capped", through, paidLimits), mapOf("cloud" to Count { bad }), store)
            assertTrue(bad.toString(), r.start("t", "x") is RunOutcome.Stopped)
            assertTrue(store.read("t").any { it.note.startsWith("budget spent") })
            assertReplay(r, "t")
        }
        val r = GraphRunner(g("$ENDS, $capped", through, paidLimits), mapOf("cloud" to Count { SeatResult("y", tokens = 5, costUsd = 1.0) }), MemoryCheckpointStore())
        assertEquals(RunOutcome.Finished(listOf("out")), r.start("t", "x"))
        assertReplay(r, "t")
    }

    @Test fun r4_seat_caps_carry_the_node_caps() {
        val seat = Count { SeatResult("y") }
        GraphRunner(g("$ENDS, $capped", through, paidLimits), mapOf("cloud" to seat), MemoryCheckpointStore()).start("t", "x")
        assertEquals(5L, seat.lastCaps!!.tokens)
        assertEquals(1_000_000L, seat.lastCaps!!.costMicro)
    }

    // ---- R4-audit W1-2 / W1-n ----
    @Test fun r4_unrepresentable_cost_limits_are_load_errors() {
        for (where in listOf("graph", "node")) {
            val text = if (where == "graph") graphJson("$ENDS, $cloud", through, LIMITS.replace("\"max_cost_usd\": 0", "\"max_cost_usd\": 1e300"))
                else graphJson("$ENDS, " + cloud.replace("}", ", \"limits\": { \"max_cost_usd\": 1e300 } }"), through)
            assertTrue(where, GraphLoader.load(text).problems.any { it.code == ProblemCode.BAD_VALUE && it.message.contains("micro-USD") })
        }
        assertTrue(GraphLoader.load(graphJson("$ENDS, " + cloud.replace("}", ", \"limits\": { \"max_cost_usd\": 9000000000000 } }"), through, LIMITS.replace("\"max_cost_usd\": 0", "\"max_cost_usd\": 9000000000000"))).problems.isEmpty())
    }

    @Test fun r4_sat_add_refuses_negative_inputs_and_saturates_positive() {
        assertEquals(Long.MAX_VALUE, Money.satAdd(Long.MAX_VALUE, 1))
        assertEquals(3L, Money.satAdd(1, 2))
        assertTrue(runCatching { Money.satAdd(-1, 2) }.isFailure)
        assertTrue(runCatching { Money.satAdd(1, -2) }.isFailure)
    }
}
