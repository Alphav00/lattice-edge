package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AdvocateVaultCliTest {
    private fun sim(nodes: String, edges: String, limits: String = LIMITS): SimulationReport {
        val graph = GraphLoader.load(graphJson(nodes, edges, limits)).graph!!
        assertEquals(emptyList<GraphProblem>(), GraphValidator.validate(graph))
        return Advocate.simulate(graph)
    }

    private fun step(r: SimulationReport, id: String) = r.steps.single { it.nodeId == id }

    @Test fun private_data_to_a_cloud_seat_is_refused() {
        val nodes = """{ "id": "in", "kind": "input", "params": { "private": "true" } }, { "id": "out", "kind": "sink" },
            { "id": "m", "kind": "model", "mode": "transmit", "seat": "cloud" }"""
        val r = sim(nodes, """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }""")
        assertEquals(Verdict.REFUSE, step(r, "m").verdict)
        assertEquals(Verdict.REFUSE, r.verdict)
        val onDevice = sim(nodes.replace("\"cloud\"", "\"on_device\""), """{ "from": "in", "to": "m" }, { "from": "m", "to": "out" }""")
        assertEquals(Verdict.ALLOW, onDevice.verdict)
    }

    @Test fun side_effect_without_a_gate_asks_and_with_a_gate_is_allowed() {
        val tool = """{ "id": "send", "kind": "tool", "mode": "transmit", "seat": "mail", "params": { "name": "send", "side_effect": "true" } }"""
        val bare = sim("$ENDS, $tool", """{ "from": "in", "to": "send" }, { "from": "send", "to": "out" }""")
        assertEquals(Verdict.ASK, step(bare, "send").verdict)
        val gated = sim(
            """$ENDS, $tool, { "id": "g", "kind": "gate" }""",
            """{ "from": "in", "to": "g" }, { "from": "g", "to": "send" }, { "from": "send", "to": "out" }""",
        )
        assertEquals(Verdict.ALLOW, step(gated, "send").verdict)
        assertEquals(SimState.AWAITING_APPROVAL, step(gated, "g").state)
    }

    @Test fun fat_tail_always_asks() {
        val r = sim(
            """$ENDS, { "id": "g", "kind": "gate" }""",
            """$IN_OUT, { "from": "in", "to": "g", "type": "fatTail", "condition": "wire money" }, { "from": "g", "to": "out" }""",
        )
        assertEquals(Verdict.ASK, step(r, "g").verdict)
    }

    @Test fun muted_starves_downstream_and_hold_waits_for_copy_out() {
        val nodes = """$ENDS, { "id": "a", "kind": "prompt", "bypass": "muted" }, { "id": "b", "kind": "model", "seat": "cloud" }"""
        val r = sim(nodes, """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "out" }""")
        assertEquals(SimState.MUTED, step(r, "a").state)
        assertEquals(SimState.SKIPPED, step(r, "b").state)
        val held = sim(nodes.replace(""", "bypass": "muted"""", ""), """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "out" }""")
        assertEquals(SimState.HELD_FOR_COPY_OUT, step(held, "b").state)
    }

    @Test fun worst_case_loop_runs_over_budget_are_refused() {
        val nodes = """$ENDS, { "id": "a", "kind": "prompt" }, { "id": "b", "kind": "branch" }"""
        val edges = """{ "from": "in", "to": "a" }, { "from": "a", "to": "b" }, { "from": "b", "to": "out", "condition": "pass" },
            { "from": "b", "to": "a", "type": "loopBack", "condition": "fail", "budget": { "max_iterations": 4 } }"""
        val r = sim(nodes, edges)
        assertEquals(Verdict.REFUSE, r.graphVerdict)
        assertTrue(r.graphFindings.single().contains("12 node runs"))
    }

    @Test fun vault_only_appends_and_rollback_moves_the_pointer() {
        val v1 = PromptVault.empty("n").append("first line", "chi", 1L)
        val v2 = v1.append("first line\nsecond line", "claude", 2L)
        assertEquals(2, v2.versions.size)
        assertEquals(v1.current, v2.versions[1].parent)
        assertEquals("+second line", v2.currentVersion!!.diff)
        val back = v2.pointTo(v1.current!!)
        assertEquals(2, back.versions.size)
        assertEquals("first line", back.currentVersion!!.text)
        assertEquals(v2.versions, back.versions)
    }

    @Test fun racing_edits_become_siblings_not_a_clobber() {
        val base = PromptVault.empty("n").append("base", "chi", 1L)
        val a = base.append("edit a", "chi", 2L)
        val both = a.append("edit b", "claude", 3L, parent = base.current)
        assertEquals(3, both.versions.size)
        assertEquals(both.versions[1].parent, both.versions[2].parent)
        assertNotEquals(both.versions[1].hash, both.versions[2].hash)
    }

    @Test fun a_run_must_name_its_vault_hash() {
        val failed = runCatching { PromptVault.empty("n").recordRun("r1") }
        assertTrue(failed.isFailure)
        val used = PromptVault.empty("n").append("p", "chi", 1L).recordRun("r1")
        assertEquals(listOf("r1"), used.currentVersion!!.runIds)
    }

    @Test fun cli_exit_codes() {
        val pc = File(samplesDir(), "summarize-page.pc.json").path
        val pixel = File(samplesDir(), "snap-decide.pixel.json").path
        val lines = mutableListOf<String>()
        assertEquals(0, runCli(listOf("check", pc, "--host", "pc"), lines::add))
        assertEquals(1, runCli(listOf("check", pc, "--host", "golden"), lines::add))
        assertEquals(0, runCli(listOf("simulate", pixel, "--host", "pixel"), lines::add))
        assertEquals(1, runCli(listOf("simulate", pixel, "--host", "pc"), lines::add))
        assertEquals(2, runCli(listOf("run"), lines::add))
        assertTrue(lines.any { it.contains("Nothing was run.") })
    }
}
