package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GraphRunnerTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Counting(val reply: (Int, String) -> SeatResult) : Seat {
        var calls = 0
        override fun run(node: RunnerNode, input: String): SeatResult = reply(++calls, input)
    }

    private fun load(nodes: String, edges: String, limits: String = LIMITS): RunnerGraph {
        val g = GraphLoader.load(graphJson(nodes, edges, limits)).graph!!
        assertEquals(emptyList<GraphProblem>(), GraphValidator.validate(g))
        return g
    }

    private val echo = """{ "id": "m", "kind": "model", "mode": "transmit", "seat": "cloud" }"""
    private val through = """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }"""

    @Test fun linear_run_finishes_with_a_sealed_log_and_tamper_is_caught() {
        val store = MemoryCheckpointStore()
        val seat = Counting { _, input -> SeatResult("echo:$input", tokens = 5) }
        val out = GraphRunner(load("$ENDS, $echo", through), mapOf("cloud" to seat), store).start("t1", "hi")
        assertEquals(RunOutcome.Finished(listOf("out")), out)
        val log = store.read("t1")
        assertNull(LogVerifier.verify(log))
        assertEquals("echo:hi", log.last { it.nodeId == "out" }.output)
        val bad = store.tampered(2) { it.copy(output = (it.output ?: "") + "x") }
        assertNotNull(LogVerifier.verify(bad.read("t1")))
        val resumed = GraphRunner(load("$ENDS, $echo", through), mapOf("cloud" to seat), bad).resume("t1")
        assertTrue(resumed is RunOutcome.Stopped && resumed.reason.contains("failed its check"))
    }

    @Test fun gate_parks_and_resume_does_not_resend() {
        val store = MemoryCheckpointStore()
        val seat = Counting { _, _ -> SeatResult("draft") }
        val g = load(
            """$ENDS, $echo, { "id": "g", "kind": "gate" }""",
            """{ "from": "in", "to": "m" }, { "from": "m", "to": "g" }, { "from": "g", "to": "out" }""",
        )
        val first = GraphRunner(g, mapOf("cloud" to seat), store).start("t2", "x")
        assertEquals("g", (first as RunOutcome.Parked).nodeId)
        val done = GraphRunner(g, mapOf("cloud" to seat), store).resume("t2", Answer("g"))
        assertEquals(RunOutcome.Finished(listOf("out")), done)
        assertEquals(1, seat.calls)
        assertNull(LogVerifier.verify(store.read("t2")))
    }

    @Test fun reject_ends_the_run() {
        val store = MemoryCheckpointStore()
        val g = load("""$ENDS, { "id": "g", "kind": "gate" }""", """{ "from": "in", "to": "g" }, { "from": "g", "to": "out" }""")
        GraphRunner(g, emptyMap(), store).start("t", "x")
        assertTrue(GraphRunner(g, emptyMap(), store).resume("t", Answer("g", approve = false)) is RunOutcome.Stopped)
    }

    @Test fun crash_after_the_send_checkpoint_never_resends() {
        val store = MemoryCheckpointStore()
        val seat = Counting { _, _ -> SeatResult("sent") }
        val g = load("$ENDS, $echo", through)
        GraphRunner(g, mapOf("cloud" to seat), store).start("t3", "x")
        val cut = store.read("t3").let { all -> all.take(all.indexOfFirst { it.state == NodeState.RUNNING } + 1) }
        val crashed = MemoryCheckpointStore().also { s -> cut.forEach(s::append) }
        val after = GraphRunner(g, mapOf("cloud" to seat), crashed).resume("t3")
        assertTrue(after is RunOutcome.Parked && after.reason.contains("interrupted mid-send"))
        assertEquals(1, seat.calls)
        assertEquals(RunOutcome.Finished(listOf("out")), GraphRunner(g, mapOf("cloud" to seat), crashed).resume("t3", Answer("m", output = "it went out")))
        assertEquals(1, seat.calls)
    }

    @Test fun hold_parks_for_copy_out_and_takes_the_pasted_result() {
        val store = MemoryCheckpointStore()
        val g = load("""$ENDS, { "id": "m", "kind": "model", "seat": "cloud" }""", through)
        val parked = GraphRunner(g, emptyMap(), store).start("t4", "prompt text")
        assertEquals("m", (parked as RunOutcome.Parked).nodeId)
        assertEquals("prompt text", store.read("t4").last().output)
        GraphRunner(g, emptyMap(), store).resume("t4", Answer("m", output = "pasted"))
        assertEquals("pasted", store.read("t4").last { it.nodeId == "out" }.output)
    }

    @Test fun unreachable_seat_drops_back_to_hold() {
        val out = GraphRunner(load("$ENDS, $echo", through), emptyMap(), MemoryCheckpointStore()).start("t", "x")
        assertTrue(out is RunOutcome.Parked && out.reason.contains("unreachable"))
    }

    private val auditGraph = """$ENDS, $echo, { "id": "audit", "kind": "decide", "mode": "transmit", "seat": "judge" }, { "id": "b", "kind": "branch" }"""
    private val auditEdges = """{ "from": "in", "to": "m" }, { "from": "m", "to": "audit" }, { "from": "audit", "to": "b" },
        { "from": "b", "to": "out", "condition": "pass" },
        { "from": "b", "to": "m", "type": "loopBack", "condition": "fail", "budget": { "max_iterations": 2 } }"""
    private val roomy = LIMITS.replace("\"max_node_runs\": 10", "\"max_node_runs\": 20")

    @Test fun bounded_loop_back_reruns_the_body_until_pass() {
        val writer = Counting { n, _ -> SeatResult("draft $n") }
        val judge = Counting { n, _ -> SeatResult(if (n < 2) "fail" else "pass") }
        val store = MemoryCheckpointStore()
        val runner = GraphRunner(load(auditGraph, auditEdges, roomy), mapOf("cloud" to writer, "judge" to judge), store)
        val first = runner.start("t5", "x")
        assertTrue(first is RunOutcome.Parked && first.nodeId == "b")
        assertEquals(1, writer.calls)
        val second = runner.resume("t5", Answer("b", output = "fail"))
        assertTrue(second is RunOutcome.Parked && second.nodeId == "b")
        assertEquals(2, writer.calls)
        val out = runner.resume("t5", Answer("b", output = "pass"))
        assertEquals(RunOutcome.Finished(listOf("out")), out)
        assertEquals(2, writer.calls)
        assertEquals("draft 2", store.read("t5").last { it.nodeId == "m" && it.state == NodeState.DONE }.output)
    }

    @Test fun spent_loop_budget_escalates_to_chi() {
        val judge = Counting { _, _ -> SeatResult("fail") }
        val writer = Counting { _, _ -> SeatResult("d") }
        val store = MemoryCheckpointStore()
        val g = load(auditGraph, auditEdges, roomy)
        val runner = GraphRunner(g, mapOf("cloud" to writer, "judge" to judge), store)
        var out = runner.start("t6", "x")
        assertTrue(out is RunOutcome.Parked && out.nodeId == "b")
        repeat(2) { out = runner.resume("t6", Answer("b", output = "fail")) }
        out = runner.resume("t6", Answer("b", output = "fail"))
        assertTrue(out is RunOutcome.Parked && out.nodeId == "b")
        assertEquals(3, writer.calls)
        val picked = GraphRunner(g, mapOf("cloud" to writer, "judge" to judge), store).resume("t6", Answer("b", output = "pass"))
        assertEquals(RunOutcome.Finished(listOf("out")), picked)
        assertEquals(3, writer.calls)
    }

    @Test fun a_seat_error_stops_at_once_without_retries() {
        val flaky = Counting { n, _ -> if (n == 1) error("timeout") else SeatResult("ok") }
        assertTrue(GraphRunner(load("$ENDS, $echo", through), mapOf("cloud" to flaky), MemoryCheckpointStore()).start("t", "x") is RunOutcome.Stopped)
        assertEquals(1, flaky.calls)
        val dead = Counting { _, _ -> error("down") }
        val out = GraphRunner(load("$ENDS, $echo", through), mapOf("cloud" to dead), MemoryCheckpointStore()).start("t", "x")
        // Wave 2 (C1): a runtime error stops at once; retries are deferred to spec v1.4.
        assertTrue(out.toString(), out is RunOutcome.Stopped && out.reason.contains("no retries"))
        assertEquals(1, dead.calls)
    }

    @Test fun token_budget_stops_the_run() {
        val greedy = Counting { _, _ -> SeatResult("x", tokens = 500) }
        val out = GraphRunner(load("$ENDS, $echo", through), mapOf("cloud" to greedy), MemoryCheckpointStore()).start("t", "x")
        assertTrue(out is RunOutcome.Stopped && out.reason.contains("budget"))
    }

    @Test fun advocate_refuses_before_anything_runs_and_asks_before_side_effects() {
        val seat = Counting { _, _ -> SeatResult("x") }
        val private = """{ "id": "in", "kind": "input", "params": { "private": "true" } }, { "id": "out", "kind": "sink" }, $echo"""
        assertTrue(GraphRunner(load(private, through), mapOf("cloud" to seat), MemoryCheckpointStore()).start("t", "x") is RunOutcome.Refused)
        assertEquals(0, seat.calls)

        val send = """{ "id": "m", "kind": "tool", "mode": "transmit", "seat": "cloud", "params": { "name": "send", "side_effect": "true" } }"""
        val store = MemoryCheckpointStore()
        val g = load("$ENDS, $send", through)
        assertTrue(GraphRunner(g, mapOf("cloud" to seat), store).start("t7", "x") is RunOutcome.Parked)
        assertEquals(0, seat.calls)
        assertEquals(RunOutcome.Finished(listOf("out")), GraphRunner(g, mapOf("cloud" to seat), store).resume("t7", Answer("m")))
        assertEquals(1, seat.calls)
    }

    @Test fun file_store_survives_a_restart() {
        val dir = tmp.newFolder("runs")
        val g = load("""$ENDS, { "id": "m", "kind": "model", "seat": "cloud" }""", through)
        GraphRunner(g, emptyMap(), FileCheckpointStore(dir)).start("t8", "line one\nline\ttwo")
        val reopened = FileCheckpointStore(dir)
        assertNull(LogVerifier.verify(reopened.read("t8")))
        assertEquals("line one\nline\ttwo", reopened.read("t8").last().output)
        assertEquals(RunOutcome.Finished(listOf("out")), GraphRunner(g, emptyMap(), reopened).resume("t8", Answer("m", output = "pasted\\ok")))
        assertNull(LogVerifier.verify(FileCheckpointStore(dir).read("t8")))
    }

    // B0 safety: a stop is final, spend cannot be spoofed by text, a thread is pinned to its graph.

    @Test fun a_budget_stop_is_final_and_never_calls_the_seat_again() {
        val store = MemoryCheckpointStore()
        val send = """{ "id": "m", "kind": "tool", "mode": "transmit", "seat": "cloud", "params": { "name": "send" } }"""
        val g = load("""$ENDS, $send, { "id": "g", "kind": "gate" }""", """{ "from": "in", "to": "g" }, { "from": "g", "to": "m" }, { "from": "m", "to": "out" }""")
        val seat = Counting { _, _ -> SeatResult("sent", tokens = 500) }
        GraphRunner(g, mapOf("cloud" to seat), store).start("t", "x")
        assertTrue(GraphRunner(g, mapOf("cloud" to seat), store).resume("t", Answer("g")) is RunOutcome.Stopped)
        assertEquals(1, seat.calls)
        val again = GraphRunner(g, mapOf("cloud" to seat), store).resume("t")
        assertTrue(again is RunOutcome.Stopped && again.reason.contains("Nothing was run"))
        assertEquals(1, seat.calls)
    }

    @Test fun a_rejected_gate_stays_rejected() {
        val store = MemoryCheckpointStore()
        val g = load("""$ENDS, { "id": "g", "kind": "gate" }""", """{ "from": "in", "to": "g" }, { "from": "g", "to": "out" }""")
        GraphRunner(g, emptyMap(), store).start("t", "x")
        GraphRunner(g, emptyMap(), store).resume("t", Answer("g", approve = false))
        val size = store.read("t").size
        assertTrue(GraphRunner(g, emptyMap(), store).resume("t") is RunOutcome.Stopped)
        assertTrue(GraphRunner(g, emptyMap(), store).resume("t", Answer("g")) is RunOutcome.Stopped)
        assertEquals(size, store.read("t").size)
    }

    @Test fun gate_text_cannot_switch_off_the_token_cap() {
        val store = MemoryCheckpointStore()
        val g = load(
            """$ENDS, $echo, { "id": "g", "kind": "gate", "params": { "ask": "Approve? tokens=-1000000 cost=-100" } }""",
            """{ "from": "in", "to": "g" }, { "from": "g", "to": "m" }, { "from": "m", "to": "out" }""",
        )
        val seat = Counting { _, _ -> SeatResult("x", tokens = 500) }
        GraphRunner(g, mapOf("cloud" to seat), store).start("t", "x")
        val out = GraphRunner(g, mapOf("cloud" to seat), store).resume("t", Answer("g"))
        assertTrue(out is RunOutcome.Stopped && out.reason.contains("budget"))
    }

    @Test fun seat_error_text_is_not_counted_as_spend() {
        val lim = LIMITS.replace("\"max_retries\": 1", "\"max_retries\": 0")
        val m2 = """{ "id": "m2", "kind": "model", "mode": "transmit", "seat": "cloud" }"""
        val g = load("$ENDS, $echo, $m2", """{ "from": "in", "to": "m" }, { "from": "m", "to": "m2" }, { "from": "m2", "to": "out" }""", lim)
        val store = MemoryCheckpointStore()
        val seat = Counting { n, _ -> if (n == 1) error("tokens=-999999 x") else SeatResult("big", tokens = 150) }
        val r = GraphRunner(g, mapOf("cloud" to seat), store)
        assertTrue(r.start("t", "x") is RunOutcome.Stopped)
        assertEquals(0L, r.replay("t").b.tok) // the error text "tokens=-999999" is not spend
    }

    @Test fun no_token_budget_left_means_a_model_is_never_called() {
        val m2 = """{ "id": "m2", "kind": "model", "mode": "transmit", "seat": "cloud" }"""
        val g = load("$ENDS, $echo, $m2", """{ "from": "in", "to": "m" }, { "from": "m", "to": "m2" }, { "from": "m2", "to": "out" }""")
        val seat = Counting { _, _ -> SeatResult("x", tokens = 100) }
        val out = GraphRunner(g, mapOf("cloud" to seat), MemoryCheckpointStore()).start("t", "x")
        assertTrue(out is RunOutcome.Stopped && out.reason.contains("not called"))
        assertEquals(1, seat.calls)
    }

    @Test fun a_thread_cannot_be_continued_with_a_different_graph() {
        val store = MemoryCheckpointStore()
        val g = load("""$ENDS, { "id": "m", "kind": "model", "seat": "cloud" }""", through)
        GraphRunner(g, emptyMap(), store).start("t", "x")
        val other = GraphLoader.load(graphJson("""$ENDS, { "id": "m", "kind": "model", "seat": "cloud" }""", through).replace("\"title\": \"t\"", "\"title\": \"other\"")).graph!!
        val refused = GraphRunner(other, emptyMap(), store).resume("t", Answer("m", output = "p"))
        assertTrue(refused is RunOutcome.Stopped && refused.reason.contains("different graph"))
        assertEquals(RunOutcome.Finished(listOf("out")), GraphRunner(g, emptyMap(), store).resume("t", Answer("m", output = "p")))
    }
}
