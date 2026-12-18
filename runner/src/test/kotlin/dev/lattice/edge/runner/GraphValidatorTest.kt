package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GraphValidatorTest {
    private val limits = """
        "limits": { "max_retries": 1, "max_depth": 1, "max_fan_out": 2, "max_tokens": 100,
                    "max_cost_usd": 0, "total_wall_seconds": 10, "max_node_runs": 10 }
    """.trimIndent()

    private fun graph(nodes: String, edges: String, limitsJson: String = limits) = """
        { "format": "$GRAPH_FORMAT", "id": "g", "version": 1, "title": "t", "owner_goal": "o",
          $limitsJson, "nodes": [ $nodes ], "edges": [ $edges ] }
    """.trimIndent()

    private val ends = """{ "id": "in", "kind": "input" }, { "id": "out", "kind": "output" }"""

    private fun codes(text: String, host: HostProfile? = null): List<ProblemCode> {
        val loaded = GraphLoader.load(text)
        val problems = loaded.graph?.let { GraphValidator.validate(it, host) } ?: loaded.problems
        return problems.map { it.code }
    }

    @Test fun clean_graph_has_no_problems() {
        assertEquals(emptyList<ProblemCode>(), codes(graph(ends, """{ "from": "in", "to": "out" }""")))
    }

    @Test fun not_json_is_refused() {
        assertEquals(listOf(ProblemCode.NOT_JSON), codes("{ nope"))
    }

    @Test fun wrong_format_is_refused() {
        val text = graph(ends, """{ "from": "in", "to": "out" }""").replace(GRAPH_FORMAT, "other@9")
        assertTrue(ProblemCode.WRONG_FORMAT in codes(text))
    }

    @Test fun unknown_kind_is_refused() {
        val text = graph("""$ends, { "id": "x", "kind": "teleport" }""", """{ "from": "in", "to": "out" }""")
        assertTrue(ProblemCode.UNKNOWN_KIND in codes(text))
    }

    @Test fun every_missing_limit_is_named() {
        val text = graph(ends, """{ "from": "in", "to": "out" }""", """"limits": { "max_retries": 1 }""")
        val missing = GraphLoader.load(text).problems.filter { it.code == ProblemCode.MISSING_LIMIT }
        assertEquals(RunLimits.FIELDS.size - 1, missing.size)
    }

    @Test fun absent_limits_block_is_refused() {
        val text = graph(ends, """{ "from": "in", "to": "out" }""", """"no_limits": true""")
        assertTrue(ProblemCode.MISSING_LIMIT in codes(text))
    }

    @Test fun negative_or_text_limit_is_refused() {
        val bad = limits.replace("\"max_tokens\": 100", "\"max_tokens\": \"lots\"").replace("\"max_retries\": 1", "\"max_retries\": -1")
        val found = codes(graph(ends, """{ "from": "in", "to": "out" }""", bad))
        assertEquals(2, found.count { it == ProblemCode.BAD_VALUE })
    }

    @Test fun cycle_outside_a_loop_is_refused() {
        val nodes = """$ends, { "id": "a", "kind": "prompt" }, { "id": "b", "kind": "prompt" }"""
        val edges = """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "a" }, { "from": "b", "to": "out" }"""
        val problems = GraphValidator.validate(GraphLoader.load(graph(nodes, edges)).graph!!)
        val cycle = problems.single { it.code == ProblemCode.CYCLE }
        assertTrue(cycle.message, cycle.message.contains("a -> b -> a"))
    }

    @Test fun dangling_edge_is_refused() {
        assertTrue(ProblemCode.DANGLING_EDGE in codes(graph(ends, """{ "from": "in", "to": "out" }, { "from": "in", "to": "ghost" }""")))
    }

    @Test fun duplicate_node_is_refused() {
        assertTrue(ProblemCode.DUPLICATE_NODE in codes(graph("""$ends, { "id": "out", "kind": "output" }""", """{ "from": "in", "to": "out" }""")))
    }

    @Test fun branch_edges_need_unique_labels() {
        val nodes = """$ends, { "id": "br", "kind": "branch" }"""
        val unlabelled = codes(graph(nodes, """{ "from": "in", "to": "br" }, { "from": "br", "to": "out" }"""))
        assertTrue(ProblemCode.BRANCH_EDGE_UNLABELLED in unlabelled)
        val twice = codes(
            graph(
                """$ends, { "id": "br", "kind": "branch" }, { "id": "out2", "kind": "output" }""",
                """{ "from": "in", "to": "br" }, { "from": "br", "to": "out", "label": "y" }, { "from": "br", "to": "out2", "label": "y" }""",
            ),
        )
        assertTrue(ProblemCode.DUPLICATE_BRANCH_LABEL in twice)
    }

    @Test fun label_on_a_plain_edge_is_refused() {
        assertTrue(ProblemCode.EDGE_LABEL_NOT_ON_BRANCH in codes(graph(ends, """{ "from": "in", "to": "out", "label": "go" }""")))
    }

    @Test fun graph_needs_input_and_output_and_reachable_nodes() {
        val found = codes(graph("""{ "id": "a", "kind": "prompt" }""", ""))
        assertTrue(ProblemCode.NO_INPUT in found)
        assertTrue(ProblemCode.NO_OUTPUT in found)
        val orphan = codes(graph("""$ends, { "id": "lost", "kind": "prompt" }""", """{ "from": "in", "to": "out" }"""))
        assertTrue(ProblemCode.UNREACHABLE in orphan)
    }

    @Test fun fan_out_above_limit_is_refused() {
        val nodes = """$ends, { "id": "a", "kind": "output" }, { "id": "b", "kind": "output" }"""
        val edges = """{ "from": "in", "to": "out" }, { "from": "in", "to": "a" }, { "from": "in", "to": "b" }"""
        assertTrue(ProblemCode.FAN_OUT in codes(graph(nodes, edges)))
    }

    @Test fun node_limit_may_only_tighten() {
        val nodes = """{ "id": "in", "kind": "input", "limits": { "max_tokens": 999 } }, { "id": "out", "kind": "output" }"""
        assertTrue(ProblemCode.NODE_LIMIT_LOOSER in codes(graph(nodes, """{ "from": "in", "to": "out" }""")))
    }

    @Test fun loop_needs_a_bound_and_a_pinned_body() {
        val nodes = """$ends, { "id": "l", "kind": "loop", "params": { "body": "inner" } }"""
        val found = codes(graph(nodes, """{ "from": "in", "to": "l" }, { "from": "l", "to": "out" }"""))
        assertTrue(ProblemCode.LOOP_UNBOUNDED in found)
        assertTrue(ProblemCode.SUBGRAPH_UNPINNED in found)
    }

    @Test fun subgraph_must_be_pinned_by_sha256() {
        val sha = "a".repeat(64)
        val ok = """$ends, { "id": "s", "kind": "subgraph", "params": { "graph_id": "x", "sha256": "$sha" } }"""
        val edges = """{ "from": "in", "to": "s" }, { "from": "s", "to": "out" }"""
        assertEquals(emptyList<ProblemCode>(), codes(graph(ok, edges)))
        assertTrue(ProblemCode.SUBGRAPH_UNPINNED in codes(graph(ok.replace(sha, "abc"), edges)))
    }

    @Test fun model_route_must_be_known() {
        val nodes = """$ends, { "id": "m", "kind": "model", "params": { "route": "anywhere" } }"""
        assertTrue(ProblemCode.BAD_ROUTE in codes(graph(nodes, """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }""")))
    }

    @Test fun host_without_capability_is_refused_and_never_swapped() {
        val nodes = """$ends, { "id": "m", "kind": "model", "params": { "route": "on_device" } }"""
        val text = graph(nodes, """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }""")
        assertEquals(emptyList<ProblemCode>(), codes(text, HostProfile.PIXEL))
        val pc = GraphValidator.validate(GraphLoader.load(text).graph!!, HostProfile.PC)
        val problem = pc.single()
        assertEquals(ProblemCode.MISSING_CAPABILITY, problem.code)
        assertTrue(problem.message, problem.message.contains(HostProfile.MODEL_ON_DEVICE))
    }

    @Test fun too_many_nodes_for_max_node_runs_is_refused() {
        val tight = limits.replace("\"max_node_runs\": 10", "\"max_node_runs\": 1")
        assertTrue(ProblemCode.TOO_MANY_NODES in codes(graph(ends, """{ "from": "in", "to": "out" }""", tight)))
    }

    @Test fun sample_graphs_are_clean_on_their_hosts() {
        val dir = listOf(File("samples"), File("runner/samples")).first { it.isDirectory }
        val pc = GraphLoader.load(File(dir, "summarize-page.pc.json").readText())
        assertNotNull(pc.problems.toString(), pc.graph)
        assertEquals(emptyList<GraphProblem>(), GraphValidator.validate(pc.graph!!, HostProfile.PC))
        val pixel = GraphLoader.load(File(dir, "snap-decide.pixel.json").readText())
        assertEquals(emptyList<GraphProblem>(), GraphValidator.validate(pixel.graph!!, HostProfile.PIXEL))
        assertTrue(GraphValidator.validate(pixel.graph!!, HostProfile.GOLDEN).any { it.code == ProblemCode.MISSING_CAPABILITY })
    }

    @Test fun cli_reports_exit_codes() {
        val dir = listOf(File("samples"), File("runner/samples")).first { it.isDirectory }
        val lines = mutableListOf<String>()
        assertEquals(0, runCli(listOf("check", File(dir, "summarize-page.pc.json").path, "--host", "pc"), lines::add))
        assertEquals(1, runCli(listOf("check", File(dir, "summarize-page.pc.json").path, "--host", "golden"), lines::add))
        assertEquals(2, runCli(listOf("run"), lines::add))
        assertNull(lines.firstOrNull { it.isBlank() })
    }
}
