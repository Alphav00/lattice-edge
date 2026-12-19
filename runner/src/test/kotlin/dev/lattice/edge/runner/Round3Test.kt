package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Round 3 (Chi 23:59Z 12-18): SD-03 v2 guards, T40 closed params + meta, T39 guardian A12. Every rule has a paired negative and positive test. */
class Round3Test {
    private val through = """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }"""
    private fun codes(text: String) = GraphLoader.load(text).problems.map { it.code }
    private fun model(params: String = "", extra: String = "") =
        """$ENDS, { "id": "m", "kind": "model", "seat": "cloud"$extra${if (params.isEmpty()) "" else ", \"params\": { $params }"} }"""

    // ---- SD-03 v2 guard 1: graph id charset ----
    @Test fun sd03_graph_id_charset_refused_and_allowed() {
        for (bad in listOf("a b", "x sha=y", "g\u00a6", "")) {
            val text = graphJson(ENDS, IN_OUT).replace("\"id\": \"g\"", "\"id\": \"$bad\"")
            assertTrue(bad, GraphLoader.load(text).graph == null)
        }
        for (ok in listOf("a.b-c_1", "release-2026-12-17", "G9")) {
            val text = graphJson(ENDS, IN_OUT).replace("\"id\": \"g\"", "\"id\": \"$ok\"")
            assertTrue(ok, GraphLoader.load(text).problems.isEmpty())
        }
    }

    // ---- SD-03 v2 guard 2: exactly one 64-hex sha= in λ0 ----
    private fun rewriteFirst(store: MemoryCheckpointStore, edit: (String) -> String): MemoryCheckpointStore {
        val old = store.read("t")
        val out = MemoryCheckpointStore()
        var prev = LogRecord.GENESIS
        old.forEachIndexed { i, r ->
            val rec = LogRecord.make(r.threadId, r.seq, r.nodeId, r.state, r.output, if (i == 0) edit(r.note) else r.note, prev)
            out.append(rec); prev = rec.hash
        }
        return out
    }

    @Test fun sd03_pin_must_be_single_and_64_hex() {
        val g = GraphLoader.load(graphJson(model(), through)).graph!!
        val store = MemoryCheckpointStore()
        GraphRunner(g, emptyMap(), store).start("t", "x")
        val sha = g.canonicalSha256
        val cases = mapOf(
            "duplicate" to { n: String -> n.replace(" sha=$sha", " sha=$sha sha=$sha") },
            "spoof first" to { n: String -> n.replace(" sha=$sha", " sha=${"0".repeat(64)} sha=$sha") },
            "63 hex" to { n: String -> n.replace(" sha=$sha", " sha=${sha.drop(1)}") },
            "upper" to { n: String -> n.replace(" sha=$sha", " sha=${sha.uppercase()}") },
            "missing" to { n: String -> n.replace(" sha=$sha", "") },
        )
        for ((name, edit) in cases) {
            val r = GraphRunner(g, emptyMap(), rewriteFirst(store, edit)).resume("t", Answer("m", output = "p"))
            assertTrue("$name: $r", r is RunOutcome.Stopped && r.reason.contains("pin"))
        }
        // positive: a re-hashed but unchanged note still resumes
        assertEquals(RunOutcome.Finished(listOf("out")), GraphRunner(g, emptyMap(), rewriteFirst(store) { it }).resume("t", Answer("m", output = "p")))
    }

    // ---- T40: closed params per kind + meta ----
    @Test fun t40_typo_params_are_load_errors_and_real_keys_load() {
        val tool = { p: String -> """$ENDS, { "id": "m", "kind": "tool", "seat": "github", "params": { "name": "post", $p } }""" }
        assertTrue(ProblemCode.UNKNOWN_PARAM in codes(graphJson(tool("\"side_efect\": \"true\""), through)))
        assertFalse(ProblemCode.UNKNOWN_PARAM in codes(graphJson(tool("\"side_effect\": \"true\""), through)))
        assertTrue(ProblemCode.UNKNOWN_PARAM in codes(graphJson(model("\"privte\": \"true\""), through)))
        assertFalse(ProblemCode.UNKNOWN_PARAM in codes(graphJson(model("\"private\": \"true\""), through)))
        // a key valid on one kind is refused on another
        assertTrue(ProblemCode.UNKNOWN_PARAM in codes(graphJson(model("\"reason\": \"x\""), through)))
    }

    @Test fun t40_meta_takes_only_step_evidence_rule_as_strings() {
        assertTrue(codes(graphJson(model(extra = ", \"meta\": { \"step\": \"1\", \"evidence\": \"e\", \"rule\": \"r\" }"), through)).isEmpty())
        assertTrue(ProblemCode.UNKNOWN_PARAM in codes(graphJson(model(extra = ", \"meta\": { \"foo\": \"x\" }"), through)))
        assertTrue(ProblemCode.BAD_VALUE in codes(graphJson(model(extra = ", \"meta\": { \"step\": 3 }"), through)))
        assertTrue(ProblemCode.BAD_VALUE in codes(graphJson(model(extra = ", \"meta\": \"x\""), through)))
    }

    @Test fun t40_every_sample_loads_clean() {
        File("samples").listFiles { f -> f.name.endsWith(".json") }!!.sorted().forEach { f ->
            assertEquals(f.name, emptyList<GraphProblem>(), GraphLoader.load(f.readText()).problems)
        }
    }

    // ---- T39: A12 guardian at a $0 cap ----
    private fun a12(g: RunnerGraph, rules: AdvocateRules = AdvocateRules()) = Advocate.simulate(g, rules)

    @Test fun t39_unmetered_cloud_at_zero_cap_asks_and_metered_refuses() {
        val g = GraphLoader.load(graphJson(model(), through)).graph!!
        val ask = a12(g)
        assertEquals(Verdict.ASK, ask.graphVerdict)
        assertTrue(ask.graphFindings.any { it.startsWith("A12") })
        val refuse = a12(g, AdvocateRules(meteredSeats = setOf("cloud")))
        assertEquals(Verdict.REFUSE, refuse.graphVerdict)
        assertTrue(GraphRunner(g, emptyMap(), MemoryCheckpointStore(), AdvocateRules(meteredSeats = setOf("cloud"))).start("t", "x") is RunOutcome.Refused)
    }

    @Test fun t39_cap_above_zero_or_on_device_seat_has_no_a12() {
        val paid = GraphLoader.load(graphJson(model(), through, LIMITS.replace("\"max_cost_usd\": 0", "\"max_cost_usd\": 2"))).graph!!
        assertFalse(a12(paid, AdvocateRules(meteredSeats = setOf("cloud"))).graphFindings.any { it.startsWith("A12") })
        val local = GraphLoader.load(graphJson(model().replace("\"cloud\"", "\"on_device\""), through)).graph!!
        assertFalse(a12(local).graphFindings.any { it.startsWith("A12") })
    }

    @Test fun t39_release_templates_are_never_refused_by_a12() {
        for (name in listOf("release-loop.template.json", "release-2026-12-17.replay.json")) {
            val g = GraphLoader.load(File("samples/$name").readText()).graph!!
            val r = a12(g)
            assertTrue(name, r.graphFindings.any { it.startsWith("A12") })
            assertFalse(name, r.graphFindings.filter { it.startsWith("A12") }.any { it.contains("paid per call") })
        }
    }
}
