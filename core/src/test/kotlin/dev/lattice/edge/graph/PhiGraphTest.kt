@file:OptIn(dev.lattice.edge.graph.ExperimentalPhiApi::class)

package dev.lattice.edge.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Phi graph contract: seven fields, downstream deps, a wave-to-seed leak, seed-first ranks.
 *
 * Every test reads only the input fields. No test sets a derived value.
 */
class PhiGraphTest {
    private fun node(
        id: String,
        layer: String = "algebraic_seed",
        module: String = "core",
        deps: List<String> = emptyList(),
        heartbeats: Long = 10,
        exprBytes: Long = 100,
        name: String = "Node $id",
    ) = PhiNodeInput(id, name, module, layer, heartbeats, exprBytes, deps)

    private fun graph(vararg input: PhiNodeInput): PhiGraph {
        val parsed = PhiParser.parse(input.toList())
        assertTrue("parse failed: $parsed", parsed is PhiParse.Ok)
        return (parsed as PhiParse.Ok).graph
    }

    private fun codes(input: List<PhiNodeInput>): List<String> {
        val parsed = PhiParser.parse(input)
        assertTrue("parse should fail: $parsed", parsed is PhiParse.Failed)
        return (parsed as PhiParse.Failed).errors.map { it.code }
    }

    @Test fun a_wave_that_feeds_a_seed_is_the_only_kind_of_leak() {
        val g = graph(
            node("lemma-a", deps = listOf("wave-a")),
            node("wave-a", layer = "analytic_wave", deps = listOf("gate")),
            node("gate", module = "gate"),
        )
        assertEquals(1, g.leaks.size)
        assertEquals("wave-a" to "gate", g.leaks.single().from to g.leaks.single().to)
        assertEquals(1, g.boundaryLeak.getValue("wave-a"))
        assertEquals(1, g.boundaryLeak.getValue("gate"))
        assertEquals(0, g.boundaryLeak.getValue("lemma-a"))
    }

    @Test fun deps_are_downstream_so_the_edge_leaves_the_node() {
        val g = graph(node("lemma-a", deps = listOf("wave-a")), node("wave-a", layer = "analytic_wave"))
        val edge = g.edges.single()
        assertEquals("lemma-a", edge.from)
        assertEquals("wave-a", edge.to)
        assertEquals(1, g.nodeById.getValue("lemma-a").fanOut)
        assertEquals(1, g.fanIn.getValue("wave-a"))
        assertEquals(0, g.fanIn.getValue("lemma-a"))
    }

    @Test fun every_seed_ranks_before_every_wave() {
        val g = graph(
            node("seed-root", deps = listOf("seed-next")),
            node("seed-next", deps = listOf("wave-a")),
            node("wave-a", layer = "analytic_wave", deps = listOf("wave-b")),
            node("wave-b", layer = "analytic_wave"),
        )
        assertEquals(1, g.maxSeedRank)
        assertEquals(0, g.rank.getValue("seed-root"))
        assertEquals(1, g.rank.getValue("seed-next"))
        assertEquals(2, g.rank.getValue("wave-a"))
        assertEquals(3, g.rank.getValue("wave-b"))
        assertTrue("seed band must sit above the wave band", g.rank.getValue("seed-next") < g.rank.getValue("wave-a"))
    }

    @Test fun a_leak_does_not_change_any_rank() {
        val withLeak = graph(
            node("lemma-a", deps = listOf("wave-a")),
            node("wave-a", layer = "analytic_wave", deps = listOf("gate")),
            node("gate", module = "gate"),
        )
        val withoutLeak = graph(
            node("lemma-a", deps = listOf("wave-a")),
            node("wave-a", layer = "analytic_wave"),
            node("gate", module = "gate"),
        )
        assertEquals(withoutLeak.rank, withLeak.rank)
    }

    @Test fun tiers_use_half_open_bands() {
        assertEquals(PhiTier.T0_DORMANT, PhiTier.of(0.0))
        assertEquals(PhiTier.T0_DORMANT, PhiTier.of(0.009))
        assertEquals(PhiTier.T1_SPARSE, PhiTier.of(0.01))
        assertEquals(PhiTier.T1_SPARSE, PhiTier.of(0.099))
        assertEquals(PhiTier.T2_NOMINAL, PhiTier.of(0.10))
        assertEquals(PhiTier.T2_NOMINAL, PhiTier.of(0.999))
        assertEquals(PhiTier.T3_DENSE, PhiTier.of(1.0))
        assertEquals(PhiTier.T3_DENSE, PhiTier.of(20.0))
    }

    @Test fun a_zero_byte_node_keeps_unit_division_and_stays_one_node() {
        val g = graph(node("quiet", heartbeats = 0, exprBytes = 0))
        val only = g.nodes.single()
        assertEquals(0.0, only.proofDensity, 0.0)
        assertEquals(PhiTier.T0_DORMANT, only.tier)
        assertEquals(1, g.nodes.size)
    }

    @Test fun the_cone_holds_both_directions_and_leaves_unrelated_nodes_out() {
        val g = graph(
            node("lemma-a", deps = listOf("wave-a")),
            node("lemma-b", deps = listOf("wave-a")),
            node("wave-a", layer = "analytic_wave", deps = listOf("gate")),
            node("gate", module = "gate"),
            node("island", module = "island"),
        )
        assertEquals(setOf("lemma-a", "lemma-b", "wave-a", "gate"), g.cone("wave-a"))
        assertEquals(setOf("lemma-a", "lemma-b", "wave-a"), g.ancestors("gate"))
        assertEquals(setOf("wave-a", "gate"), g.descendants("lemma-a"))
        assertTrue("island must not be in the cone", "island" !in g.cone("wave-a"))
    }

    @Test fun lanes_keep_seed_and_wave_bands_apart() {
        val g = graph(
            node("lemma-a", deps = listOf("wave-a")),
            node("wave-a", layer = "analytic_wave"),
        )
        val lanes = g.lanes()
        assertEquals(2, lanes.size)
        assertEquals(PhiLayer.ALGEBRAIC_SEED, lanes[0].layer)
        assertEquals(PhiLayer.ANALYTIC_WAVE, lanes[1].layer)
        assertEquals(listOf("lemma-a"), lanes[0].nodes.map { it.id })
        assertEquals(listOf("wave-a"), lanes[1].nodes.map { it.id })
    }

    @Test fun an_underscore_in_a_module_is_a_schema_error() {
        val errors = codes(listOf(node("a", module = "algebraic_seed")))
        assertEquals(listOf(PhiError.SCHEMA), errors)
    }

    @Test fun bad_ids_counts_and_layers_are_schema_errors() {
        assertEquals(listOf(PhiError.SCHEMA), codes(listOf(node("Bad Id"))))
        assertEquals(listOf(PhiError.SCHEMA), codes(listOf(node("-lead"))))
        assertEquals(listOf(PhiError.SCHEMA), codes(listOf(node("a", heartbeats = -1))))
        assertEquals(listOf(PhiError.SCHEMA), codes(listOf(node("a", exprBytes = 1_000_000_001))))
        assertEquals(listOf(PhiError.SCHEMA), codes(listOf(node("a", layer = "seed"))))
        assertTrue(PhiError.SCHEMA in codes(listOf(node("a", deps = listOf("b", "b")))))
    }

    @Test fun duplicate_unknown_and_self_deps_get_their_own_codes() {
        assertEquals(listOf(PhiError.DUPLICATE_ID), codes(listOf(node("a"), node("a"))))
        assertEquals(listOf(PhiError.UNKNOWN_DEP), codes(listOf(node("a", deps = listOf("ghost")))))
        assertEquals(listOf(PhiError.SELF_DEP), codes(listOf(node("a", deps = listOf("a")))))
    }

    @Test fun a_cycle_is_reported_and_no_graph_is_built() {
        val parsed = PhiParser.parse(
            listOf(node("a", deps = listOf("b")), node("b", deps = listOf("a"))),
        )
        assertTrue(parsed is PhiParse.Failed)
        assertEquals(listOf(PhiError.CYCLE), (parsed as PhiParse.Failed).errors.map { it.code })
    }
}
