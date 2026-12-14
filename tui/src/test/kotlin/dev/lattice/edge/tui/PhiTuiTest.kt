@file:OptIn(dev.lattice.edge.graph.ExperimentalPhiApi::class)

package dev.lattice.edge.tui

import dev.lattice.edge.graph.PhiParse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The terminal view must show the band order, the tier badge and the leak, and nothing invented. */
class PhiTuiTest {
    private fun render(): String {
        val parsed = PhiTui.sample()
        assertTrue("sample must parse: $parsed", parsed is PhiParse.Ok)
        return PhiTui.render((parsed as PhiParse.Ok).graph)
    }

    @Test fun the_sample_has_six_nodes_and_one_leak() {
        val text = render()
        assertTrue(text, text.startsWith("Phi graph: 6 nodes, 4 edges, 1 leak"))
        assertTrue(text, text.contains("Leaks: 1"))
        assertTrue(text, text.contains("wave-a -> gate"))
    }

    @Test fun seed_bands_come_before_wave_bands() {
        val text = render()
        val seed = text.indexOf("Rank 0  (seed band)")
        val wave = text.indexOf("Rank 1  (wave band)")
        assertTrue("both bands must be drawn:\n$text", seed in 0..<wave)
        assertEquals(1, Regex("Rank 1  \\(wave band\\)").findAll(text).count())
    }

    @Test fun every_node_has_a_tier_badge_and_a_module_cluster() {
        val text = render()
        for (id in listOf("lemma-a", "lemma-b", "wave-a", "wave-b", "gate", "core")) {
            assertTrue("$id is missing:\n$text", text.contains(" " + id.padEnd(16)))
        }
        for (module in listOf("proofs", "analysis", "gate")) {
            assertTrue("cluster $module is missing:\n$text", text.contains("[$module]"))
        }
        assertTrue(text, text.contains("T2  lemma-a"))
    }

    @Test fun only_a_leak_endpoint_carries_the_leak_mark() {
        val text = render()
        val marked = text.lines().filter { it.endsWith("LEAK") }
        assertEquals(2, marked.size)
        assertTrue(marked.any { it.contains("wave-a") })
        assertTrue(marked.any { it.contains("gate") })
        assertFalse(marked.any { it.contains("lemma-a") })
    }
}
