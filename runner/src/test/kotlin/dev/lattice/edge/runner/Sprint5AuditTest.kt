package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sprint 5 audit fixes (Chi GO 21:15Z) and the C5 / C6 / priv checks asked for in the same receipt. */
class Sprint5AuditTest {
    private fun g(nodes: String, edges: String, limits: String = LIMITS) = GraphLoader.load(graphJson(nodes, edges, limits)).graph!!
    private val chain = g("""$ENDS, { "id": "a", "kind": "prompt" }""", """{ "from": "in", "to": "a" }, { "from": "a", "to": "out" }""")
    private val dangling = chain.copy(edges = chain.edges + chain.edges.first().copy(to = "ghost"))
    private val view = Viewport(0.0, 0.0, 400.0, 800.0, 1.0)

    @Test fun viewport_must_be_finite_with_positive_size() {
        assertTrue(RenderPlanner.plan(chain, view).visible.isNotEmpty()) // positive case
        val bad = listOf(
            view.copy(width = 0.0), view.copy(height = 0.0), view.copy(width = -1.0), view.copy(height = -5.0),
            view.copy(width = Double.NaN), view.copy(height = Double.POSITIVE_INFINITY),
            view.copy(x = Double.NaN), view.copy(y = Double.NEGATIVE_INFINITY),
        )
        for (v in bad) assertTrue("$v", runCatching { RenderPlanner.plan(chain, v) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun dangling_forward_edge_fails_closed_in_strata_and_min_heap_kahn() {
        assertEquals(listOf("in", "a", "out"), GraphValidator.minHeapOrder(chain)) // positive case
        assertEquals(mapOf("in" to 0, "a" to 1, "out" to 2), RenderPlanner.strata(chain).toSortedMap().let { it.toMap() })
        assertNull(GraphValidator.minHeapOrder(dangling))
        assertTrue(runCatching { RenderPlanner.strata(dangling) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { RenderPlanner.layout(dangling) }.exceptionOrNull() is IllegalArgumentException)
    }

    // C5: re-entering a loop clears P for the re-entered nodes (a gate in the loop asks again, I6) and keeps Priv.
    @Test fun c5_loop_reentry_clears_p_but_keeps_priv() {
        val graph = g(
            """$ENDS, { "id": "gate", "kind": "gate" }, { "id": "p", "kind": "prompt", "params": { "private": "true" } }, { "id": "b", "kind": "branch" }""",
            """{ "from": "in", "to": "gate" }, { "from": "gate", "to": "p" }, { "from": "p", "to": "b" },
               { "from": "b", "to": "out", "condition": "pass" },
               { "from": "b", "to": "gate", "type": "loopBack", "condition": "fail", "budget": { "max_iterations": 2 } }""",
            LIMITS.replace("\"max_node_runs\": 10", "\"max_node_runs\": 20"))
        val store = MemoryCheckpointStore()
        val r = GraphRunner(graph, emptyMap(), store)
        assertTrue(r.start("t", "x") is RunOutcome.Parked)
        val atBranch = r.resume("t", Answer("gate", output = "fail"))
        assertTrue(atBranch.toString(), atBranch is RunOutcome.Parked && (atBranch as RunOutcome.Parked).nodeId == "b")
        val again = r.resume("t", Answer("b", output = "fail")) // branch picks the loop back to the gate
        assertTrue(again.toString(), again is RunOutcome.Parked && (again as RunOutcome.Parked).nodeId == "gate")
        val s = r.replay("t")
        assertFalse("gate" in s.p)
        assertTrue("p" in s.priv)
        assertEquals(SpecState.Status.Parked("gate", SpecState.ParkReason.GATE), s.sigma)
        assertEquals(r.liveState("t"), s)
    }

    // C6: bypass and mute cannot skip a gate or a refusal.
    @Test fun c6_bypass_and_mute_cannot_skip_a_gate_or_a_refusal() {
        for (mode in listOf("bypass", "muted")) {
            val gated = g("""$ENDS, { "id": "g", "kind": "gate", "bypass": "$mode" }""", """{ "from": "in", "to": "g" }, { "from": "g", "to": "out" }""")
            val out = GraphRunner(gated, emptyMap(), MemoryCheckpointStore()).start("t", "x")
            assertTrue("$mode: $out", out is RunOutcome.Parked && out.nodeId == "g")
        }
        // a private value edited in at a gate reaches a bypassed cloud step: refused, never bypassed
        val graph = g("""$ENDS, { "id": "g", "kind": "gate" }, { "id": "m", "kind": "model", "mode": "transmit", "seat": "cloud", "bypass": "bypass" }""",
            """{ "from": "in", "to": "g" }, { "from": "g", "to": "m" }, { "from": "m", "to": "out" }""")
        val r = GraphRunner(graph, emptyMap(), MemoryCheckpointStore())
        r.start("t", "x")
        val out = r.resume("t", Answer("g", output = "secret", private = true))
        assertTrue(out.toString(), out is RunOutcome.Stopped && out.reason.contains("refused"))
        // positive case: the same bypass on a non-private run passes through
        val ok = GraphRunner(graph, emptyMap(), MemoryCheckpointStore())
        ok.start("u", "x")
        assertEquals(RunOutcome.Finished(listOf("out")), ok.resume("u", Answer("g", output = "public")))
    }

    // " priv=true" is note metadata only: M(v) is exactly the edited text.
    @Test fun priv_flag_lives_in_the_note_and_never_in_m() {
        val graph = g("""$ENDS, { "id": "g", "kind": "gate" }""", """{ "from": "in", "to": "g" }, { "from": "g", "to": "out" }""")
        val store = MemoryCheckpointStore()
        val r = GraphRunner(graph, emptyMap(), store)
        r.start("t", "x")
        r.resume("t", Answer("g", output = "my text", private = true))
        val edited = store.read("t").single { LogMeta.event(it.note) == "EDITED" }
        assertEquals("my text", edited.output)
        assertTrue(LogMeta.body(edited.note).endsWith(Fold.PRIV_FLAG))
        val s = r.replay("t")
        assertEquals("my text", s.m["g"]); assertEquals("my text", s.m["out"])
        assertTrue("g" in s.priv)
    }
}
