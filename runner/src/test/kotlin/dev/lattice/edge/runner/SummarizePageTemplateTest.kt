package dev.lattice.edge.runner

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SummarizePageTemplateTest {
    private fun sample(): RunnerGraph {
        val loaded = GraphLoader.load(File(samplesDir(), "summarize-page.pc.json").readText())
        assertNotNull(loaded.problems.toString(), loaded.graph)
        val graph = loaded.graph!!
        assertEquals(emptyList<GraphProblem>(), GraphValidator.validate(graph, HostProfile.PC))
        return graph
    }

    @Test fun ask_keeps_the_url_and_does_not_carry_the_summary_instruction() {
        val graph = sample()
        val seats = mapOf(
            "fetch_url" to Seat { _, _ -> SeatResult("Example Domain: This domain is for use in documentation examples.") },
            "cloud" to Seat { node, _ -> SeatResult(if (node.id == "summarize") "Summary of Example Domain." else "audit ok") },
            "decision_maker" to Seat { _, _ -> SeatResult("pass") },
        )
        val store = MemoryCheckpointStore()
        val runner = GraphRunner(graph, seats, store)
        val parked = runner.start("t-ask", "https://example.com") as RunOutcome.Parked
        assertEquals("check", parked.nodeId)
        val out = runner.resume("t-ask", Answer(nodeId = "check", approve = true, output = "pass"))
        assertEquals(RunOutcome.Finished(listOf("result")), out)
        val askOutput = store.read("t-ask").single { it.nodeId == "ask" }.output!!
        assertTrue(askOutput, askOutput.contains("https://example.com"))
        assertTrue(askOutput, askOutput.contains("Example Domain"))
        assertFalse(askOutput, askOutput.contains("Summarize this page in five short bullets"))
        assertEquals(
            "Summarize this page in five short bullets. Keep every number exact and end with the page address.",
            graph.nodeById.getValue("summarize").params["asks"],
        )
    }

    @Test fun decide_node_is_in_the_summarize_path_and_is_invoked() {
        val graph = sample()
        val decide = graph.nodeById.getValue("decide")
        assertEquals(NodeKind.DECIDE, decide.kind)
        assertEquals(NodeMode.TRANSMIT, decide.mode)
        assertEquals("decision_maker", decide.seat)
        assertEquals("decide", graph.nodeById.getValue("check").params["on"])
        assertEquals(listOf("decide"), graph.forwardEdges.filter { it.to == "check" }.map { it.from })

        var decideCalls = 0
        var decideInput = ""
        val seats = mapOf(
            "fetch_url" to Seat { _, _ -> SeatResult("Page text.") },
            "cloud" to Seat { node, _ -> SeatResult(if (node.id == "summarize") "Summary." else "audit ok") },
            "decision_maker" to Seat { _, input -> decideCalls++; decideInput = input; SeatResult("pass") },
        )
        val runner = GraphRunner(graph, seats, MemoryCheckpointStore())
        val parked = runner.start("t-decide", "https://example.com") as RunOutcome.Parked
        assertEquals("check", parked.nodeId)
        val out = runner.resume("t-decide", Answer(nodeId = "check", approve = true, output = "pass"))
        assertEquals(RunOutcome.Finished(listOf("result")), out)
        assertEquals(1, decideCalls)
        assertEquals("audit ok", decideInput)
    }
}
