package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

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
        assertEquals("sink: x |ev=DONE clk=0", LogMeta.body(store.read("t").last().note))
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
}
