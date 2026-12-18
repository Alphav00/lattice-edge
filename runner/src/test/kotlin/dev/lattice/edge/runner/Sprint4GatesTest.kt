package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sprint 4: gate payloads, approve / edit / reject / escalate, timeouts never approve, no double send. */
class Sprint4GatesTest {
    private val nodes = """$ENDS, { "id": "g", "kind": "gate", "params": { "ask": "Post it?", "timeout_s": "5" } },
        { "id": "post", "kind": "tool", "mode": "transmit", "seat": "github", "limits": { "max_tokens": 40 } }"""
    private val edges = """{ "from": "in", "to": "g" }, { "from": "g", "to": "post" }, { "from": "post", "to": "out" }"""
    private fun graph() = GraphLoader.load(graphJson(nodes, edges)).graph!!

    private class Count : Seat {
        var calls = 0
        override fun run(node: RunnerNode, input: String) = SeatResult("sent:$input", tokens = 3).also { calls++ }
    }

    @Test fun a_gate_parks_with_a_payload_naming_what_would_run() {
        val out = GraphRunner(graph(), mapOf("github" to Count()), MemoryCheckpointStore()).start("t", "hello")
        out as RunOutcome.Parked
        val p = out.payload!!
        assertEquals("g", out.nodeId)
        assertEquals("tool post on github", p.proposedAction)
        assertEquals("hello", p.diff)
        assertEquals(40L, p.maxTokens)
        assertEquals(listOf("post"), p.sideEffects)
        assertFalse(p.fatTail)
    }

    @Test fun edit_passes_the_edited_value_and_the_side_effect_runs_once_across_resumes() {
        val seat = Count()
        val store = MemoryCheckpointStore()
        val r = GraphRunner(graph(), mapOf("github" to seat), store)
        r.start("t", "hello")
        val done = r.resume("t", Answer("g", output = "edited"))
        assertEquals(RunOutcome.Finished(listOf("out")), done)
        assertEquals("sent:edited", store.read("t").last { it.nodeId == "out" }.output)
        r.resume("t")
        assertEquals(1, seat.calls)
    }

    @Test fun escalate_stays_parked_and_nothing_runs() {
        val seat = Count()
        val r = GraphRunner(graph(), mapOf("github" to seat), MemoryCheckpointStore())
        r.start("t", "hello")
        val out = r.resume("t", Answer("g", escalate = true))
        assertTrue(out is RunOutcome.Parked && out.payload!!.escalated)
        assertTrue((r.resume("t") as RunOutcome.Parked).payload!!.escalated)
        assertEquals(0, seat.calls)
    }

    @Test fun a_timed_out_gate_never_approves_even_after_a_restart() {
        var now = 1_000L
        val store = MemoryCheckpointStore()
        val seat = Count()
        GraphRunner(graph(), mapOf("github" to seat), store, clock = { now }).start("t", "hello")
        now += 60_000
        val out = GraphRunner(graph(), mapOf("github" to seat), store, clock = { now }).resume("t")
        assertTrue(out.toString(), out is RunOutcome.Parked && out.reason.contains("never approves"))
        assertEquals(0, seat.calls)
    }

    @Test fun reject_seals_the_thread() {
        val seat = Count()
        val r = GraphRunner(graph(), mapOf("github" to seat), MemoryCheckpointStore())
        r.start("t", "hello")
        assertTrue(r.resume("t", Answer("g", approve = false)) is RunOutcome.Stopped)
        assertTrue(r.resume("t", Answer("g")) is RunOutcome.Stopped)
        assertEquals(0, seat.calls)
    }

    @Test fun a_fat_tail_path_is_flagged_in_the_payload() {
        val n = """$ENDS, { "id": "b", "kind": "branch" }, { "id": "g", "kind": "gate" }, { "id": "m", "kind": "model", "mode": "transmit", "seat": "cloud" }"""
        val e = """{ "from": "in", "to": "b" }, { "from": "b", "to": "g", "type": "fatTail", "condition": "rare", "probability": 0.01 },
            { "from": "b", "to": "out", "condition": "usual" }, { "from": "g", "to": "m" }, { "from": "m", "to": "out" }"""
        val loaded = GraphLoader.load(graphJson(n, e))
        val g = loaded.graph ?: error(loaded.problems.toString())
        val out = GraphRunner(g, mapOf("cloud" to Count()), MemoryCheckpointStore()).start("t", "rare")
        assertTrue(out.toString(), out is RunOutcome.Parked && out.payload!!.fatTail)
    }
}
