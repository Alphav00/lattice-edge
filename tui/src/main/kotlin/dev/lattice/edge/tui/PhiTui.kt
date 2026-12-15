@file:OptIn(dev.lattice.edge.graph.ExperimentalPhiApi::class)

package dev.lattice.edge.tui

import dev.lattice.edge.graph.PhiEdge
import dev.lattice.edge.graph.PhiGraph
import dev.lattice.edge.graph.PhiLane
import dev.lattice.edge.graph.PhiLayer
import dev.lattice.edge.graph.PhiNodeInput
import dev.lattice.edge.graph.PhiParse
import dev.lattice.edge.graph.PhiParser

/**
 * A terminal view of a Phi graph. It draws the same lanes the graph app draws: seed bands first,
 * then wave bands, with module clusters in order and a fixed tier badge on every node.
 *
 * The view shows derived values only, so a reader can check the contract without a browser. A leak
 * is marked on both endpoints and listed again below the lanes. Text only: no colour is needed to
 * read a tier or a leak.
 */
object PhiTui {
    fun render(graph: PhiGraph): String = buildString {
        val leaks = graph.leaks
        appendLine(
            "Phi graph: " + graph.nodes.size + " nodes, " + graph.edges.size + " edges, " +
                leaks.size + (if (leaks.size == 1) " leak" else " leaks"),
        )
        appendLine("R_seed = " + graph.maxSeedRank)
        appendLine()

        for (lane in graph.lanes()) {
            appendLine(band(lane))
            for (cluster in lane.clusters) {
                appendLine("  [" + cluster.module + "]")
                for (node in cluster.nodes) {
                    val density = String.format(java.util.Locale.US, "%.2f", node.proofDensity)
                    val mark = if (graph.boundaryLeak.getValue(node.id) > 0) "  LEAK" else ""
                    appendLine(
                        "    " + node.tier.name.take(2) + "  " + node.id.padEnd(16) +
                            " in " + graph.fanIn.getValue(node.id) + "  out " + node.fanOut +
                            "  pd " + density + "  " + node.name + mark,
                    )
                }
            }
            appendLine()
        }

        appendLine(if (leaks.isEmpty()) "Leaks: none" else "Leaks: " + leaks.size)
        for (leak in leaks) appendLine("  " + leak.from + " -> " + leak.to + "  (wave feeds seed)")
    }

    private fun band(lane: PhiLane): String {
        val word = if (lane.layer == PhiLayer.ALGEBRAIC_SEED) "seed band" else "wave band"
        return "Rank " + lane.rank + "  (" + word + ")"
    }

    /** The sample graph: two proofs feeding a wave, the wave feeding a gate (a leak), and a core seed. */
    fun sample(): PhiParse = PhiParser.parse(
        listOf(
            PhiNodeInput("lemma-a", "Lexical lemma", "proofs", "algebraic_seed", 50, 100, listOf("wave-a")),
            PhiNodeInput("lemma-b", "Type lemma", "proofs", "algebraic_seed", 80, 100, listOf("wave-a")),
            PhiNodeInput("wave-a", "Tightening wave", "analysis", "analytic_wave", 40, 200, listOf("gate")),
            PhiNodeInput("wave-b", "Polish wave", "analysis", "analytic_wave", 12, 400, emptyList()),
            PhiNodeInput("gate", "Macro gate", "gate", "algebraic_seed", 200, 100, emptyList()),
            PhiNodeInput("core", "Core seed", "gate", "algebraic_seed", 5, 100, listOf("wave-b")),
        ),
    )
}

/** Prints the sample graph. Start it with `./gradlew :tui:run`. */
fun main() {
    when (val parsed = PhiTui.sample()) {
        is PhiParse.Ok -> print(PhiTui.render(parsed.graph))
        is PhiParse.Failed -> parsed.errors.forEach { println(it.code + " at " + it.path + ": " + it.message) }
    }
}
