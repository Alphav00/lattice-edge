package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress

/** Round governance-r1: Chi's 19:27Z audit findings on the Kotlin runner, plus the rules ported from Runner Studio. */
class GovernanceR1Test {
    @get:Rule val tmp = TemporaryFolder()

    private val echo = """{ "id": "m", "kind": "model", "mode": "transmit", "seat": "cloud" }"""
    private val through = """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }"""
    private fun load(text: String) = GraphLoader.load(text).graph!!
    private fun findings(nodes: String, edges: String) = Advocate.governance(load(graphJson(nodes, edges)))

    // --- graph pin ---
    @Test fun the_pin_ignores_key_order_and_spacing_but_not_content() {
        val a = load(graphJson("$ENDS, $echo", through))
        val reordered = load(graphJson("$ENDS, " + """{ "seat": "cloud", "mode": "transmit", "kind": "model", "id": "m" }""", through).replace("\n", " "))
        val changed = load(graphJson("$ENDS, " + echo.replace("cloud", "other"), through))
        assertEquals(a.canonicalSha256, reordered.canonicalSha256)
        assertNotEquals(a.canonicalSha256, changed.canonicalSha256)
    }

    @Test fun a_log_without_a_sha_pin_is_refused() {
        val g = load(graphJson("$ENDS, $echo", through))
        val store = MemoryCheckpointStore()
        store.append(LogRecord.make("t", 0, "@run", NodeState.READY, "hi", "graph=g v1 started=0", LogRecord.GENESIS))
        val out = GraphRunner(g, mapOf("cloud" to Seat { _, i -> SeatResult(i) }), store).resume("t")
        assertTrue(out is RunOutcome.Stopped && out.reason.contains("no graph pin"))
    }

    // --- cost ---
    @Test fun infinite_cost_limits_are_refused_on_load() {
        val text = graphJson(ENDS, IN_OUT, LIMITS.replace("\"max_cost_usd\": 0", "\"max_cost_usd\": 1e999"))
        assertNull(GraphLoader.load(text).graph)
    }

    @Test fun a_seat_reporting_nan_or_negative_spend_stops_the_run() {
        for (bad in listOf(SeatResult("x", costUsd = Double.NaN), SeatResult("x", costUsd = Double.POSITIVE_INFINITY), SeatResult("x", tokens = -5))) {
            val out = GraphRunner(load(graphJson("$ENDS, $echo", through)), mapOf("cloud" to Seat { _, _ -> bad }), MemoryCheckpointStore()).start("t", "hi")
            assertTrue("$bad", out is RunOutcome.Stopped && out.reason.contains("not a finite number"))
        }
    }

    // --- run log ---
    @Test fun an_output_that_looks_like_the_null_marker_does_not_collide() {
        val a = LogRecord.make("t", 1, "n", NodeState.DONE, null, "x", LogRecord.GENESIS)
        val b = LogRecord.make("t", 1, "n", NodeState.DONE, "-", "x", LogRecord.GENESIS)
        val c = LogRecord.make("t", 1, "n", NodeState.DONE, "\u0001", "x", LogRecord.GENESIS)
        assertEquals(3, setOf(a.hash, b.hash, c.hash).size)
        val store = FileCheckpointStore(tmp.newFolder())
        listOf(a, b, c).forEach { store.append(it.copy(threadId = "f")) }
        assertEquals(listOf(null, "-", "\u0001"), store.read("f").map { it.output })
    }

    @Test fun a_damaged_middle_line_is_refused_but_a_torn_last_line_is_dropped() {
        val dir = tmp.newFolder()
        val store = FileCheckpointStore(dir)
        val g = load(graphJson("$ENDS, $echo", through))
        GraphRunner(g, mapOf("cloud" to Seat { _, i -> SeatResult(i) }), store).start("t", "hi")
        val file = dir.listFiles()!!.single()
        val lines = file.readLines()
        file.writeText(lines.joinToString("\n") + "\npartial\tline")
        assertEquals(lines.size, store.read("t").size)
        file.writeText((listOf(lines[0], "garbage") + lines.drop(1)).joinToString("\n") + "\n")
        val out = GraphRunner(g, emptyMap(), store).resume("t")
        assertTrue(out is RunOutcome.Stopped && out.reason.contains("cannot be read"))
    }

    @Test fun a_receipt_catches_records_cut_from_the_end_and_an_empty_log() {
        val store = MemoryCheckpointStore()
        GraphRunner(load(graphJson("$ENDS, $echo", through)), mapOf("cloud" to Seat { _, i -> SeatResult(i) }), store).start("t", "hi")
        val all = store.read("t")
        assertNull(LogVerifier.verify(all, all.size, all.last().hash))
        assertNotNull(LogVerifier.verify(all.dropLast(1), all.size, all.last().hash))
        assertNotNull(LogVerifier.verify(emptyList()))
    }

    // --- advocate ---
    @Test fun private_data_to_any_off_device_seat_is_refused() {
        val nodes = """{ "id": "in", "kind": "input", "params": { "private": "true" } }, { "id": "out", "kind": "sink" },
            { "id": "m", "kind": "tool", "mode": "transmit", "seat": "github" }, { "id": "g", "kind": "gate" }"""
        val r = Advocate.simulate(load(graphJson(nodes, """{ "from": "in", "to": "g" }, { "from": "g", "to": "m" }, { "from": "m", "to": "out" }""")))
        assertEquals(Verdict.REFUSE, r.steps.first { it.nodeId == "m" }.verdict)
    }

    @Test fun a_tool_is_a_side_effect_even_when_its_flag_says_false() {
        val tool = """{ "id": "m", "kind": "tool", "mode": "transmit", "seat": "github", "params": { "side_effect": "false" } }"""
        val r = Advocate.simulate(load(graphJson("$ENDS, $tool", through)))
        assertEquals(Verdict.ASK, r.steps.first { it.nodeId == "m" }.verdict)
        val read = """{ "id": "m", "kind": "tool", "mode": "transmit", "seat": "fetch_url" }"""
        assertEquals(Verdict.ALLOW, Advocate.simulate(load(graphJson("$ENDS, $read", through))).steps.first { it.nodeId == "m" }.verdict)
    }

    @Test fun fetch_url_refuses_private_and_local_addresses() {
        for (ip in listOf("127.0.0.1", "10.1.2.3", "172.20.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "0.0.0.0", "::1", "fc00::1", "fe80::1", "::ffff:10.0.0.1")) {
            assertFalse(ip, RunnerSession.isPublic(InetAddress.getByName(ip)))
        }
        assertTrue(RunnerSession.isPublic(InetAddress.getByName("93.184.216.34")))
        for (url in listOf("http://127.0.0.1/", "http://localhost:8080/", "file:///etc/passwd", "https://user:pw@example.com/", "http://[::1]/")) {
            assertTrue(url, runCatching { RunnerSession.publicWebAddress(url) }.isFailure)
        }
    }

    // --- governance ported from Studio ---
    @Test fun a6_builder_and_auditor_must_be_different_seats_and_in_order() {
        val nodes = """$ENDS, { "id": "b", "kind": "model", "seat": "cloud" }, { "id": "a", "kind": "model", "seat": "cloud", "params": { "audits": "b" } }"""
        val edges = """{ "from": "in", "to": "b" }, { "from": "b", "to": "a" }, { "from": "a", "to": "out" }"""
        assertTrue(findings(nodes, edges).any { it.first == Verdict.REFUSE && it.second.startsWith("A6") })
        assertTrue(findings(nodes.replace("\"seat\": \"cloud\", \"params\"", "\"seat\": \"gemini\", \"params\""), edges).none { it.second.startsWith("A6") })
    }

    @Test fun a7_a_graph_cannot_certify_its_own_work() {
        val nodes = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { "status": "Verified" } }"""
        assertTrue(findings(nodes, through).any { it.second.startsWith("A7") })
    }

    @Test fun a8_claims_need_an_https_source() {
        val nodes = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { "claim": "market is 5bn" } }"""
        assertTrue(findings(nodes, through).any { it.second.startsWith("A8") })
        assertTrue(findings(nodes.replace("\"claim\"", "\"source\": \"https://x.test/r\", \"claim\""), through).none { it.second.startsWith("A8") })
    }

    @Test fun a9_spend_and_deploy_are_refused() {
        val nodes = """$ENDS, { "id": "m", "kind": "tool", "seat": "store", "params": { "action": "Deploy" } }"""
        assertEquals(Verdict.REFUSE, Advocate.simulate(load(graphJson(nodes, through))).verdict)
    }

    @Test fun a10_a_build_step_must_reach_a_kill_gate() {
        val nodes = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { "role": "build" } }"""
        assertTrue(findings(nodes, through).any { it.second.startsWith("A10") })
        val gated = """$nodes, { "id": "g", "kind": "gate" }"""
        val edges = """{ "from": "in", "to": "m" }, { "from": "m", "to": "g" }, { "from": "g", "to": "out" }"""
        assertTrue(findings(gated, edges).none { it.second.startsWith("A10") })
    }

    @Test fun every_sample_still_loads_and_keeps_its_dry_run_verdict_class() {
        val samples = File(samplesDir(), ".").listFiles { f -> f.name.endsWith(".json") }!!
        for (f in samples) {
            val g = GraphLoader.load(f.readText()).graph
            assertNotNull(f.name, g)
            assertTrue(f.name, g!!.canonicalSha256.length == 64)
            assertTrue(f.name, Advocate.governance(g).isEmpty())
        }
    }

    // --- revenue ---
    @Test fun revenue_records_are_finite_sourced_and_reviewed_by_a_person() {
        val ok = RevenueRecord("r1", 120.0, "USD", "client audit #1", "2026-12-18")
        assertEquals(emptyList<String>(), RevenueRules.problems(ok))
        assertTrue(RevenueRules.problems(ok.copy(amount = Double.NaN)).isNotEmpty())
        assertTrue(RevenueRules.problems(ok.copy(amount = -1.0)).isNotEmpty())
        assertTrue(RevenueRules.problems(ok.copy(status = "accepted")).isNotEmpty())
        assertTrue(runCatching { RevenueRules.review(ok, "cloud", true, setOf("cloud")) }.isFailure)
        assertEquals("accepted", RevenueRules.review(ok, "Chi", true, setOf("cloud")).status)
    }

    // --- r2 (Gemini REJECTED f8e7f07) ---
    @Test fun r2_a6_self_audit_and_missing_seats_are_refused() {
        val self = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { "audits": "m" } }"""
        assertTrue(findings(self, through).any { it.second.contains("audit itself") })
        val noSeat = """$ENDS, { "id": "b", "kind": "prompt" }, { "id": "a", "kind": "prompt", "params": { "audits": "b" } }"""
        val e = """{ "from": "in", "to": "b" }, { "from": "b", "to": "a" }, { "from": "a", "to": "out" }"""
        assertTrue(findings(noSeat, e).any { it.second.contains("must both name a seat") })
        val sameCase = """$ENDS, { "id": "b", "kind": "model", "seat": "Cloud" }, { "id": "a", "kind": "model", "seat": "cloud", "params": { "audits": "b" } }"""
        assertTrue(findings(sameCase, e).any { it.second.contains("its own seat") })
    }

    @Test fun r2_a9_catches_flags_and_phrases_and_a10_needs_a_real_gate() {
        for (p in listOf(""""deployment": "true"""", """"Spending": "yes"""", """"action": "please deploy now"""")) {
            val n = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { $p } }"""
            assertTrue(p, findings(n, through).any { it.second.startsWith("A9") })
        }
        val upper = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { "role": "Build" } }"""
        assertTrue(findings(upper, through).any { it.second.startsWith("A10") })
    }

    @Test fun r2_a7_a8_tighter() {
        val rec = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { "reconciled": "true" } }"""
        assertTrue(findings(rec, through).any { it.second.startsWith("A7") })
        val phrase = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { "status": "all tests passed" } }"""
        assertTrue(findings(phrase, through).any { it.second.startsWith("A7") })
        val bare = """$ENDS, { "id": "m", "kind": "model", "seat": "cloud", "params": { "claim": "x", "source": "https://" } }"""
        assertTrue(findings(bare, through).any { it.second.startsWith("A8") })
    }

    @Test fun r2_more_non_public_ranges_are_refused() {
        for (ip in listOf("192.0.0.1", "192.0.2.5", "198.18.0.1", "198.19.255.1", "198.51.100.1", "203.0.113.9", "64:ff9b::a00:1", "2001::1", "2001:db8::1")) {
            assertFalse(ip, RunnerSession.isPublic(InetAddress.getByName(ip)))
        }
        assertTrue(RunnerSession.isPublic(InetAddress.getByName("2606:4700::1111")))
    }

    @Test fun r2_revenue_dates_are_real_and_seats_match_any_case() {
        val ok = RevenueRecord("r1", 1.0, "USD", "s", "2026-12-18")
        assertTrue(RevenueRules.problems(ok.copy(earnedOn = "2026-99-99")).isNotEmpty())
        assertTrue(runCatching { RevenueRules.review(ok, "CLOUD", true, setOf("cloud")) }.isFailure)
    }

    @Test fun r2_token_overflow_stops_instead_of_wrapping() {
        val out = GraphRunner(load(graphJson("$ENDS, $echo", through)), mapOf("cloud" to Seat { _, _ -> SeatResult("x", tokens = Long.MAX_VALUE) }), MemoryCheckpointStore()).start("t", "hi")
        assertTrue(out is RunOutcome.Stopped && out.reason.contains("budget"))
    }
}
