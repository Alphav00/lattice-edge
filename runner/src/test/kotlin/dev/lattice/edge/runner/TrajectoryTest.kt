package dev.lattice.edge.runner

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * AR-5: the path a run takes, not only where it ends. AR-2: what a replay may start from.
 * Both follow runner-architecture-under-skin v0.2.
 */
class TrajectoryTest {
    private fun sample(name: String) = requireNotNull(GraphLoader.load(File("samples/$name").readText()).graph)
    private val loop = sample("release-loop.template.json")

    private class Walk(val graph: RunnerGraph, seats: Map<String, Seat> = emptyMap()) {
        val store = MemoryCheckpointStore()
        var now = 1_000L
        val runner = GraphRunner(graph, seats, store, clock = { now += 10; now })
        var last: RunOutcome = runner.start("t", "the plan")
        fun log() = store.read("t")
        fun answer(vararg steps: Pair<String, String?>) = apply { steps.forEach { (id, out) -> last = runner.resume("t", Answer(id, output = out)) } }
        fun path() = log().map { "${it.nodeId}:${LogMeta.event(it.note)}" }
    }

    private fun shipped() = Walk(loop).answer(
        "work_orders" to "orders", "plan_gate" to null, "build" to "built", "audit" to "audit notes", "verdict" to "AUDIT_PASS",
        "integrate" to "merged", "local_gates" to "gates notes", "gates_verdict" to "green",
        "test_build" to "apk", "device_run" to "clean", "review" to "review notes", "round_verdict" to "clean",
        "push_gate" to null, "ship" to "pr",
    )

    @Test fun ar5_release_loop_takes_the_expected_path() {
        val w = shipped()
        assertEquals(RunOutcome.Finished(listOf("done")), w.last)
        assertEquals(
            listOf(
                "@run:RUN", "plan_doc:RESULT", "work_orders:HELD", "work_orders:CONFIRMED", "plan_gate:PARKED", "plan_gate:APPROVED",
                "build:HELD", "build:CONFIRMED", "audit:HELD", "audit:CONFIRMED", "verdict:PARKED", "verdict:PICKED", "integrate:HELD", "integrate:CONFIRMED",
                "local_gates:HELD", "local_gates:CONFIRMED", "gates_verdict:PARKED", "gates_verdict:PICKED", "test_build:HELD", "test_build:CONFIRMED",
                "device_run:PARKED", "device_run:EDITED", "review:HELD", "review:CONFIRMED", "round_verdict:PARKED", "round_verdict:PICKED",
                "push_gate:PARKED", "push_gate:APPROVED", "ship:HELD", "ship:CONFIRMED", "done:RESULT", "@run:DONE",
            ),
            w.path().filterNot { it.endsWith(":SKIPPED") },
        )
        assertEquals(listOf("paused:SKIPPED"), w.path().filter { it.endsWith(":SKIPPED") })
    }

    @Test fun ar5_an_answer_for_another_step_changes_nothing() {
        val w = Walk(loop); val before = w.log()
        w.answer("push_gate" to null)
        assertTrue(w.last is RunOutcome.NoChange); assertEquals(before, w.log())
    }

    @Test fun ar5_a_rejected_audit_goes_back_to_build_and_the_gate_budget_holds() {
        val w = Walk(loop).answer("work_orders" to "o", "plan_gate" to null)
        repeat(3) {
            w.answer("build" to "b", "audit" to "a", "verdict" to "REJECTED")
            assertEquals("build", (w.last as RunOutcome.Parked).nodeId)
        }
        w.answer("build" to "b", "audit" to "a", "verdict" to "REJECTED")
        assertEquals("verdict", (w.last as RunOutcome.Parked).nodeId)
        assertEquals(3, w.path().count { it == "verdict:LOOP" })
    }

    @Test fun ar5_a_crash_after_sent_is_never_resent() {
        var calls = 0
        val w = Walk(loop, mapOf("cloud" to Seat { _, _ -> calls++; SeatResult("o") }))
        val sent = w.log().take(w.path().indexOf("work_orders:SENT") + 1)
        val cut = MemoryCheckpointStore().also { s -> sent.forEach(s::append) }
        val before = calls
        val out = GraphRunner(loop, mapOf("cloud" to Seat { _, _ -> calls++; SeatResult("o") }), cut).resume("t")
        assertEquals("work_orders", (out as RunOutcome.Parked).nodeId); assertEquals(before, calls)
    }

    @Test fun ar5_private_input_to_a_cloud_seat_is_refused_before_any_record() {
        val json = File("samples/snap-decide.pixel.json").readText().replace("\"on_device\"", "\"cloud\"")
        val g = requireNotNull(GraphLoader.load(json).graph)
        val store = MemoryCheckpointStore()
        assertTrue(GraphRunner(g, emptyMap(), store).start("t", "photo") is RunOutcome.Refused)
        assertTrue(store.read("t").isEmpty())
    }

    private fun refused(records: List<LogRecord>) {
        try { Fold(loop).fold(records) } catch (e: CorruptLogException) { return }
        fail("The fold accepted a log that does not begin with the run's start record.")
    }

    @Test fun ar2a_an_empty_log_is_refused_by_the_fold() = refused(emptyList())
    @Test fun ar2a_a_log_without_its_start_record_is_refused_by_the_fold() = refused(shipped().log().drop(1))
    @Test fun ar2a_replaying_an_unknown_thread_is_refused() {
        try { Walk(loop).runner.replay("nobody") } catch (e: CorruptLogException) { return }
        fail("An unknown thread replayed as a running one.")
    }

    @Test fun ar2b_the_start_record_alone_gives_exactly_s0() {
        val first = Walk(loop).log().take(1)
        val started = LogMeta.body(first.single().note).substringAfter("started=").substringBefore(" ").toLong()
        val s = Fold(loop).fold(first)
        val expected = Fold(loop).empty().copy(
            d = java.util.TreeMap(loop.nodes.associate { it.id to SpecState.Resolution.PENDING }),
            lv = java.util.TreeMap(loop.forwardEdges.associate { it.key() to SpecState.Liveness.UNKNOWN }),
            q = java.util.TreeSet(listOf("plan_doc")), clkStart = started,
        )
        assertEquals(expected.canonical(), s.canonical())
    }

    @Test fun ar2c_the_golden_log_folds_to_the_golden_state() {
        val w = shipped()
        val golden = checkNotNull(javaClass.getResource("/golden/release-loop-shipped.state.txt")).readText().trimEnd()
        assertEquals(golden, Fold(loop).fold(w.log()).canonical())
        assertEquals(w.runner.liveState("t"), w.runner.replay("t"))
    }

    /** v0.2 says every other node is Fog; the canvas draws a gate that is not reached yet as Gate. Neither is ready. */
    @Test fun ar2d_s0_shows_only_the_sources_as_ready() {
        val v = RunnerProjection.project(loop, Walk(loop).log().take(1)) as RunnerView.Ready
        assertEquals(listOf("plan_doc"), v.board.tiles.filter { it.mark == TileMark.WAIT }.map { it.nodeId })
        assertTrue(v.board.tiles.filter { it.nodeId != "plan_doc" }.all { it.mark == TileMark.FOG || it.mark == TileMark.GATE })
    }
}
