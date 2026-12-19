package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Wave 1 (Chi's per-ID GO 20:42Z): golden vectors, micro-USD (T06/T28), named records (T36), paused W (T37), uses_tokens (T35 engine). */
class Wave1Test {
    private fun res(name: String) = File(listOf("src/test/resources/golden", "runner/src/test/resources/golden").first { File(it).isDirectory }, name)
    private val goldenGraph get() = GraphLoader.load(res("v1-graph.json").readText()).graph!!
    private val seat = Seat { _, i -> SeatResult("y:$i", tokens = 7, costUsd = 0.0) }

    @Test fun v1_golden_log_still_verifies_but_cannot_be_resumed() {
        val dir = Files.createTempDirectory("v1").toFile()
        res("v1-run.log").copyTo(File(dir, LogRecord.sha256("golden").take(16) + ".log"))
        val records = FileCheckpointStore(dir).read("golden")
        assertEquals(7, records.size)
        assertNull(LogVerifier.verify(records))
        val out = GraphRunner(goldenGraph, mapOf("s" to seat), FileCheckpointStore(dir)).resume("golden")
        assertTrue(out.toString(), out is RunOutcome.Stopped && "log v1" in out.reason)
    }

    @Test fun v2_golden_log_is_byte_identical() {
        val dir = Files.createTempDirectory("v2").toFile()
        val r = GraphRunner(goldenGraph, mapOf("s" to seat), FileCheckpointStore(dir), clock = { 1_700_000_000_000L })
        r.start("golden", "hello"); r.resume("golden", Answer("g", output = "edited"))
        val actual = dir.listFiles()!!.single().readText()
        val expected = res("v2-run.log")
        if (System.getenv("GOLDEN_WRITE") == "1") expected.writeText(actual) // regenerate only on purpose (Wave 2: n counts every node, DONE(⊥) appended)
        assertTrue("golden v2-run.log missing", expected.isFile)
        assertEquals(expected.readText(), actual)
    }

    @Test fun t36_every_record_names_its_event_and_clock() {
        val store = MemoryCheckpointStore()
        val r = GraphRunner(goldenGraph, mapOf("s" to seat), store, clock = { 5L })
        r.start("t", "hello"); r.resume("t", Answer("g", output = "edited"))
        val evs = store.read("t").map { LogMeta.event(it.note) }
        assertEquals(listOf("RUN", "RESULT", "PARKED", "EDITED", "SENT", "RESULT", "RESULT", "DONE"), evs)
        assertTrue(store.read("t").all { LogMeta.clk(it.note) == 5L })
    }

    @Test fun t06_money_is_integer_micro_usd() {
        assertEquals(100_000L, Money.micro(0.1))
        assertEquals(0L, Money.micro(0.0))
        assertNull(Money.micro(Double.NaN)); assertNull(Money.micro(-0.01)); assertNull(Money.micro(1e300))
        assertEquals(Long.MAX_VALUE, Money.satAdd(Long.MAX_VALUE - 1, 5))
    }

    @Test fun t28_declared_cost_is_checked_before_every_node() {
        var calls = 0
        val g = GraphLoader.load(graphJson(
            """$ENDS, { "id": "a", "kind": "model", "mode": "transmit", "seat": "s", "limits": { "max_cost_usd": 0.001 } },
               { "id": "b", "kind": "model", "mode": "transmit", "seat": "s", "limits": { "max_cost_usd": 0.001 } }""",
            """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "out" }""",
            LIMITS.replace("\"max_cost_usd\": 0", "\"max_cost_usd\": 0.001"))).graph!!
        val out = GraphRunner(g, mapOf("s" to Seat { _, _ -> calls++; SeatResult("ok", 1, 0.0005) }), MemoryCheckpointStore()).start("t", "x")
        assertTrue(out.toString(), out is RunOutcome.Stopped)
        assertEquals(1, calls)
    }

    @Test fun t35_a_zero_token_tool_that_spends_tokens_stops_with_true_spend_logged() {
        val g = GraphLoader.load(graphJson("""$ENDS, { "id": "t", "kind": "tool", "mode": "transmit", "seat": "s" }""",
            """{ "from": "in", "to": "t" }, { "from": "t", "to": "out" }""")).graph!!
        val store = MemoryCheckpointStore()
        val r = GraphRunner(g, mapOf("s" to Seat { _, _ -> SeatResult("ok", tokens = 4) }), store)
        r.start("r", "x") // a tool is a side effect, so the advocate asks first
        val out = r.resume("r", Answer("t"))
        assertTrue(out.toString(), out is RunOutcome.Stopped)
        val last = store.read("r").last()
        assertEquals("STOPPED", LogMeta.event(last.note))
        assertTrue(LogMeta.body(last.note).startsWith("budget spent tokens=4"))
    }

    @Test fun t37_time_parked_at_a_gate_does_not_count_against_the_wall_budget() {
        var now = 0L
        val store = MemoryCheckpointStore()
        val r = GraphRunner(goldenGraph, mapOf("s" to seat), store, clock = { now })
        r.start("w", "hello")
        now += 3_600_000 // an hour parked, W is 10 s
        assertEquals(RunOutcome.Finished(listOf("out")), r.resume("w", Answer("g")))
    }
}
