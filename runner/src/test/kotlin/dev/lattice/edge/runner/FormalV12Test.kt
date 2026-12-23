package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Formalization v1.2 fixes from the outside audit triage (T04, T05, T08, T12, T24, T25). */
class FormalV12Test {
    private class Spend(val tokens: Long, val cost: Double = 0.0) : Seat {
        var calls = 0
        override fun run(node: RunnerNode, input: String) = SeatResult("ok", tokens = tokens, costUsd = cost).also { calls++ }
    }

    private fun one(limits: String = "") = GraphLoader.load(graphJson(
        """$ENDS, { "id": "m", "kind": "model", "mode": "transmit", "seat": "s"$limits }""",
        """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }""")).graph!!

    @Test fun t04_cost_is_checked_before_the_call() {
        val seat = Spend(1)
        val out = GraphRunner(one(""", "limits": { "max_cost_usd": 1000.0 }"""), mapOf("s" to seat), MemoryCheckpointStore()).start("t", "x")
        assertTrue(out is RunOutcome.Stopped)
        assertEquals(0, seat.calls)
    }

    @Test fun t05_token_overflow_stops_instead_of_saturating() {
        val g = one().let { it.copy(limits = it.limits.copy(maxTokens = Long.MAX_VALUE)) }
        val store = MemoryCheckpointStore()
        val r = GraphRunner(g, mapOf("s" to Spend(Long.MAX_VALUE)), store)
        r.start("t", "x")
        // A second spend on a new thread cannot overflow; check the adder directly on a two-step graph.
        val two = GraphLoader.load(graphJson(
            """$ENDS, { "id": "a", "kind": "model", "mode": "transmit", "seat": "s" }, { "id": "b", "kind": "model", "mode": "transmit", "seat": "s" }""",
            """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "out" }""")).graph!!
        val big = two.copy(limits = two.limits.copy(maxTokens = Long.MAX_VALUE))
        val out = GraphRunner(big, mapOf("s" to Spend(Long.MAX_VALUE - 1)), MemoryCheckpointStore()).start("u", "x")
        assertTrue(out.toString(), out is RunOutcome.Stopped && "overflowed" in out.reason)
    }

    @Test fun t08_a_run_that_reaches_no_sink_does_not_finish() {
        val g = GraphLoader.load(graphJson(
            """$ENDS, { "id": "b", "kind": "branch" }""",
            """{ "from": "in", "to": "b" }, { "from": "b", "to": "out", "condition": "yes" }""")).graph!!
        val store = MemoryCheckpointStore()
        val runner = GraphRunner(g, emptyMap(), store)
        val parked = runner.start("t", "no")
        assertTrue(parked.toString(), parked is RunOutcome.Parked && parked.nodeId == "b")
        val out = runner.resume("t", Answer("b", output = "no"))
        assertTrue(out.toString(), out is RunOutcome.Stopped)
    }

    @Test fun t12_file_store_round_trips_after_durable_append() {
        val dir = Files.createTempDirectory("rl").toFile()
        val r = GraphRunner(one(), mapOf("s" to Spend(2)), FileCheckpointStore(dir))
        assertEquals(RunOutcome.Finished(listOf("out")), r.start("t", "x"))
        assertTrue(FileCheckpointStore(dir).read("t").any { it.nodeId == "m" && it.state == NodeState.RUNNING })
    }

    @Test fun t24_stagger_alternates_so_same_row_nodes_are_not_collinear() {
        val g = GraphLoader.load(graphJson(
            """$ENDS, { "id": "a", "kind": "prompt" }, { "id": "b", "kind": "prompt" }""",
            """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "out" }""")).graph!!
        val p = RenderPlanner.layout(g).associateBy { it.id }
        assertEquals(p.getValue("in").y, p.getValue("b").y, 0.0)
        assertTrue(p.getValue("a").y > p.getValue("in").y)
    }

    @Test fun t25_big_graph_shows_detail_when_zoomed_in() {
        val g = RunnerGraph("big", 1, "t", "o", RunLimits(1, 1, 300, 100, 0.0, 10, 400),
            (0 until 250).map { RunnerNode("n$it", NodeKind.PROMPT) }, emptyList())
        val close = RenderPlanner.plan(g, Viewport(0.0, 0.0, 400.0, 400.0, 2.0))
        assertFalse(close.detail == Detail.MAP_ONLY)
        assertTrue(close.listEditing)
        assertEquals(Detail.MAP_ONLY, RenderPlanner.plan(g, Viewport(0.0, 0.0, 400.0, 400.0, 0.8)).detail)
    }
}

class T24RowOrderTest {
    // File order z, q, a, y, b. FIFO Kahn would give z, y, a, q, b; the min-heap by file index gives z, a, y, q, b.
    @Test fun rows_follow_min_heap_kahn_order() {
        val g = RunnerGraph("g", 1, "t", "o", RunLimits(1, 1, 3, 100, 0.0, 10, 10),
            listOf(RunnerNode("z", NodeKind.INPUT), RunnerNode("q", NodeKind.PROMPT), RunnerNode("a", NodeKind.PROMPT), RunnerNode("y", NodeKind.INPUT), RunnerNode("b", NodeKind.PROMPT)),
            listOf(RunnerEdge("z", "a"), RunnerEdge("y", "b"), RunnerEdge("y", "q")))
        assertEquals(listOf("z", "a", "y", "q", "b"), GraphValidator.minHeapOrder(g))
        val p = RenderPlanner.layout(g).associateBy { it.id }
        // depth 1 nodes in "<" order: a, q, b
        assertEquals(listOf("a", "q", "b"), listOf("q", "a", "b").sortedBy { p.getValue(it).y })
    }
}
