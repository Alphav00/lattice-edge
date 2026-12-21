package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

internal const val LIMITS = """
    "limits": { "max_retries": 1, "max_depth": 1, "max_fan_out": 2, "max_tokens": 100,
                "max_cost_usd": 0, "total_wall_seconds": 10, "max_node_runs": 10 }
"""

internal fun graphJson(nodes: String, edges: String, limitsJson: String = LIMITS) = """
    { "format": "$GRAPH_FORMAT", "id": "g", "version": 1, "title": "t", "owner_goal": "o",
      $limitsJson, "nodes": [ $nodes ], "edges": [ $edges ] }
"""

internal const val ENDS = """{ "id": "in", "kind": "input" }, { "id": "out", "kind": "sink" }"""
internal const val IN_OUT = """{ "from": "in", "to": "out" }"""

internal fun samplesDir(): File = listOf(File("samples"), File("runner/samples")).first { it.isDirectory }

class GraphValidatorTest {
    private fun problems(text: String, host: HostProfile? = null): List<GraphProblem> {
        val loaded = GraphLoader.load(text)
        return loaded.graph?.let { GraphValidator.validate(it, host) } ?: loaded.problems
    }

    private fun codes(text: String, host: HostProfile? = null) = problems(text, host).map { it.code }

    @Test fun clean_graph_has_no_problems() {
        assertEquals(emptyList<ProblemCode>(), codes(graphJson(ENDS, IN_OUT)))
    }

    @Test fun not_json_is_refused() {
        assertEquals(listOf(ProblemCode.NOT_JSON), codes("{ nope"))
    }

    @Test fun wrong_format_is_refused() {
        assertTrue(ProblemCode.WRONG_FORMAT in codes(graphJson(ENDS, IN_OUT).replace(GRAPH_FORMAT, "other@9")))
    }

    @Test fun unknown_kind_mode_and_edge_type_are_refused() {
        assertTrue(ProblemCode.UNKNOWN_KIND in codes(graphJson("""$ENDS, { "id": "x", "kind": "teleport" }""", IN_OUT)))
        assertTrue(ProblemCode.BAD_VALUE in codes(graphJson("""{ "id": "in", "kind": "input", "mode": "shout" }, { "id": "out", "kind": "sink" }""", IN_OUT)))
        assertTrue(ProblemCode.BAD_VALUE in codes(graphJson(ENDS, """{ "from": "in", "to": "out", "type": "wormhole" }""")))
    }

    @Test fun every_missing_limit_is_named() {
        val missing = GraphLoader.load(graphJson(ENDS, IN_OUT, """"limits": { "max_retries": 1 }""")).problems
            .filter { it.code == ProblemCode.MISSING_LIMIT }
        assertEquals(RunLimits.FIELDS.size - 1, missing.size)
        assertTrue(ProblemCode.MISSING_LIMIT in codes(graphJson(ENDS, IN_OUT, """"no_limits": true""")))
    }

    @Test fun negative_or_text_limit_is_refused() {
        val bad = LIMITS.replace("\"max_tokens\": 100", "\"max_tokens\": \"lots\"").replace("\"max_retries\": 1", "\"max_retries\": -1")
        assertEquals(2, codes(graphJson(ENDS, IN_OUT, bad)).count { it == ProblemCode.BAD_VALUE })
    }

    @Test fun free_cycle_names_the_exact_path() {
        val nodes = """$ENDS, { "id": "a", "kind": "prompt" }, { "id": "b", "kind": "prompt" }"""
        val edges = """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "a" }, { "from": "b", "to": "out" }"""
        val cycle = problems(graphJson(nodes, edges)).single { it.code == ProblemCode.CYCLE }
        assertTrue(cycle.message, cycle.message.contains("a -> b -> a"))
    }

    @Test fun budgeted_loop_back_is_not_a_cycle() {
        val nodes = """$ENDS, { "id": "a", "kind": "prompt" }, { "id": "b", "kind": "branch" }"""
        val base = """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "out", "condition": "pass" }"""
        val loop = """{ "from": "b", "to": "a", "type": "loopBack", "condition": "fail", "budget": { "max_iterations": 3 } }"""
        assertEquals(emptyList<ProblemCode>(), codes(graphJson(nodes, "$base, $loop")))
        val noBudget = """{ "from": "b", "to": "a", "type": "loopBack", "condition": "fail" }"""
        assertTrue(ProblemCode.LOOP_UNBUDGETED in codes(graphJson(nodes, "$base, $noBudget")))
        val downstream = """{ "from": "a", "to": "b", "type": "loopBack", "condition": "x", "budget": { "max_iterations": 1 } }"""
        assertTrue(ProblemCode.BAD_VALUE in codes(graphJson(nodes, "$base, $downstream")))
    }

    @Test fun rumination_needs_all_four_budgets() {
        val nodes = """$ENDS, { "id": "a", "kind": "prompt" }"""
        val base = """{ "from": "in", "to": "a" }, { "from": "a", "to": "out" }"""
        val full = """{ "from": "a", "to": "a", "type": "rumination", "budget": { "max_iterations": 2, "max_tokens": 50, "max_seconds": 5, "no_progress_delta": 0.05 } }"""
        assertEquals(emptyList<ProblemCode>(), codes(graphJson(nodes, "$base, $full")))
        val partial = """{ "from": "a", "to": "a", "type": "rumination", "budget": { "max_iterations": 2 } }"""
        assertTrue(ProblemCode.LOOP_UNBUDGETED in codes(graphJson(nodes, "$base, $partial")))
    }

    @Test fun drop_off_must_end_at_a_sink_and_sinks_have_no_output() {
        val nodes = """$ENDS, { "id": "a", "kind": "prompt" }"""
        val bad = """{ "from": "in", "to": "a", "type": "dropOff" }, { "from": "a", "to": "out" }"""
        assertTrue(ProblemCode.DROP_OFF_NOT_SINK in codes(graphJson(nodes, bad)))
        val leaky = """$IN_OUT, { "from": "out", "to": "a" }, { "from": "in", "to": "a" }, { "from": "a", "to": "out" }"""
        assertTrue(ProblemCode.SINK_HAS_OUTPUT in codes(graphJson(nodes, leaky)))
    }

    @Test fun every_path_reaches_a_sink_or_a_gate() {
        val nodes = """$ENDS, { "id": "a", "kind": "prompt" }, { "id": "g", "kind": "gate" }"""
        val dead = codes(graphJson(nodes, """$IN_OUT, { "from": "in", "to": "a" }"""))
        assertTrue(ProblemCode.DEAD_END in dead)
        val parked = codes(graphJson(nodes, """$IN_OUT, { "from": "in", "to": "a" }, { "from": "a", "to": "g" }"""))
        assertEquals(emptyList<ProblemCode>(), parked)
    }

    @Test fun fat_tail_needs_a_trigger_and_a_gate() {
        val nodes = """$ENDS, { "id": "g", "kind": "gate" }, { "id": "p", "kind": "prompt" }"""
        val good = """$IN_OUT, { "from": "in", "to": "g", "type": "fatTail", "probability": 0.02 }, { "from": "g", "to": "out" }"""
        assertEquals(emptyList<ProblemCode>(), codes(graphJson(nodes.replace(""", { "id": "p", "kind": "prompt" }""", ""), good)))
        val ungated = """$IN_OUT, { "from": "in", "to": "p", "type": "fatTail", "probability": 0.02 }, { "from": "p", "to": "out" }"""
        assertTrue(ProblemCode.FAT_TAIL_UNGUARDED in codes(graphJson(nodes.replace(""", { "id": "g", "kind": "gate" }""", ""), ungated)))
    }

    @Test fun custom_edge_needs_a_name() {
        assertTrue(ProblemCode.CUSTOM_UNNAMED in codes(graphJson(ENDS, """{ "from": "in", "to": "out", "type": "custom" }""")))
        assertEquals(emptyList<ProblemCode>(), codes(graphJson(ENDS, """{ "from": "in", "to": "out", "type": "custom", "custom_name": "whisper" }""")))
    }

    @Test fun dangling_and_duplicate_are_refused() {
        assertTrue(ProblemCode.DANGLING_EDGE in codes(graphJson(ENDS, """$IN_OUT, { "from": "in", "to": "ghost" }""")))
        assertTrue(ProblemCode.DUPLICATE_NODE in codes(graphJson("""$ENDS, { "id": "out", "kind": "sink" }""", IN_OUT)))
    }

    @Test fun branch_edges_need_unique_conditions_and_flow_edges_none() {
        val nodes = """$ENDS, { "id": "br", "kind": "branch" }, { "id": "out2", "kind": "sink" }"""
        assertTrue(ProblemCode.BRANCH_EDGE_UNLABELLED in codes(graphJson(nodes, """{ "from": "in", "to": "br" }, { "from": "br", "to": "out" }, { "from": "br", "to": "out2", "condition": "n" }""")))
        assertTrue(ProblemCode.DUPLICATE_BRANCH_LABEL in codes(graphJson(nodes, """{ "from": "in", "to": "br" }, { "from": "br", "to": "out", "condition": "y" }, { "from": "br", "to": "out2", "condition": "y" }""")))
        assertTrue(ProblemCode.EDGE_LABEL_NOT_ON_BRANCH in codes(graphJson(ENDS, """{ "from": "in", "to": "out", "condition": "go" }""")))
    }

    @Test fun graph_needs_input_sink_and_reachable_nodes() {
        val found = codes(graphJson("""{ "id": "a", "kind": "gate" }""", ""))
        assertTrue(ProblemCode.NO_INPUT in found)
        assertTrue(ProblemCode.NO_SINK in found)
        assertTrue(ProblemCode.UNREACHABLE in codes(graphJson("""$ENDS, { "id": "lost", "kind": "gate" }""", IN_OUT)))
    }

    @Test fun limits_fan_out_and_node_count_hold() {
        val fan = """$ENDS, { "id": "a", "kind": "sink" }, { "id": "b", "kind": "sink" }"""
        assertTrue(ProblemCode.FAN_OUT in codes(graphJson(fan, """$IN_OUT, { "from": "in", "to": "a" }, { "from": "in", "to": "b" }""")))
        val looser = """{ "id": "in", "kind": "input", "limits": { "max_tokens": 999 } }, { "id": "out", "kind": "sink" }"""
        assertTrue(ProblemCode.NODE_LIMIT_LOOSER in codes(graphJson(looser, IN_OUT)))
        assertTrue(ProblemCode.TOO_MANY_NODES in codes(graphJson(ENDS, IN_OUT, LIMITS.replace("\"max_node_runs\": 10", "\"max_node_runs\": 1"))))
    }

    @Test fun seats_pins_and_transmit_are_checked() {
        val m = """$ENDS, { "id": "m", "kind": "model", "mode": "transmit", "seat": "anywhere" }"""
        val through = """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }"""
        assertTrue(ProblemCode.BAD_SEAT in codes(graphJson(m, through)))
        val t = """$ENDS, { "id": "m", "kind": "tool", "mode": "transmit", "params": { "name": "x" } }"""
        assertTrue(ProblemCode.TRANSMIT_NO_SEAT in codes(graphJson(t, through)))
        val sha = "a".repeat(64)
        val s = """$ENDS, { "id": "m", "kind": "subgraph", "params": { "graph_id": "x", "sha256": "$sha" } }"""
        assertEquals(emptyList<ProblemCode>(), codes(graphJson(s, through)))
        assertTrue(ProblemCode.SUBGRAPH_UNPINNED in codes(graphJson(s.replace(sha, "abc"), through)))
    }

    @Test fun transmit_never_swaps_seats_but_hold_is_portable() {
        val transmit = """$ENDS, { "id": "m", "kind": "model", "mode": "transmit", "seat": "on_device" }"""
        val through = """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }"""
        assertEquals(emptyList<ProblemCode>(), codes(graphJson(transmit, through), HostProfile.PIXEL))
        val pc = problems(graphJson(transmit, through), HostProfile.PC).single()
        assertEquals(ProblemCode.MISSING_CAPABILITY, pc.code)
        assertTrue(pc.message, pc.message.contains(HostProfile.MODEL_ON_DEVICE))
        val hold = transmit.replace("\"mode\": \"transmit\"", "\"mode\": \"hold\"")
        assertEquals(emptyList<ProblemCode>(), codes(graphJson(hold, through), HostProfile.PC))
    }

    @Test fun sample_graphs_are_clean_on_their_hosts() {
        val pc = GraphLoader.load(File(samplesDir(), "summarize-page.pc.json").readText())
        assertNotNull(pc.problems.toString(), pc.graph)
        assertEquals(emptyList<GraphProblem>(), GraphValidator.validate(pc.graph!!, HostProfile.PC))
        val pixel = GraphLoader.load(File(samplesDir(), "snap-decide.pixel.json").readText())
        assertEquals(emptyList<GraphProblem>(), GraphValidator.validate(pixel.graph!!, HostProfile.PIXEL))
        assertTrue(GraphValidator.validate(pixel.graph!!, HostProfile.PC).any { it.code == ProblemCode.MISSING_CAPABILITY })
    }
    @Test fun release_replay_and_template_are_clean_and_always_ask_before_push() {
        for (name in listOf("release-2026-12-17.replay.json", "release-loop.template.json")) {
            val loaded = GraphLoader.load(File(samplesDir(), name).readText())
            assertNotNull(name + loaded.problems, loaded.graph)
            assertEquals(name, emptyList<GraphProblem>(), GraphValidator.validate(loaded.graph!!, HostProfile.PC))
            val report = Advocate.simulate(loaded.graph!!)
            // The push gate sits behind a fat-tail edge, so a dry run must stop and ask Chi.
            assertEquals(name, Verdict.ASK, report.verdict)
        }
    }

    @Test fun ship_an_app_or_game_template_launches_only_through_chi() {
        val loaded = GraphLoader.load(File(samplesDir(), "ship-app-or-game.template.json").readText())
        val g = assertNotNull(loaded.problems.toString(), loaded.graph).let { loaded.graph!! }
        assertEquals(emptyList<GraphProblem>(), GraphValidator.validate(g, HostProfile.PC))
        val report = Advocate.simulate(g)
        assertEquals(Verdict.ASK, report.verdict)
        // The store submission is reached only through the launch gate, and that gate only by a fat-tail edge.
        assertEquals(listOf("launch_gate"), g.forwardEdges.filter { it.to == "submit" }.map { it.from })
        assertEquals(listOf(EdgeType.FAT_TAIL), g.edges.filter { it.to == "launch_gate" }.map { it.type })
        assertEquals(SimState.AWAITING_APPROVAL, report.steps.first { it.nodeId == "launch_gate" }.state)
        // Every step with side effects has a gate or Chi before it on every path, so none needs an extra ask.
        g.nodes.filter { it.params["side_effect"] == "true" }.forEach { n ->
            assertEquals(n.id, Verdict.ALLOW, report.steps.first { it.nodeId == n.id }.verdict)
        }
    }
}
