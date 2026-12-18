package dev.lattice.edge.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Sprint5RenderTest {
    private val limits = RunLimits(1, 10, 10, 1000, 1.0, 600, 100)

    private fun chain(n: Int, loop: Boolean = false): RunnerGraph {
        val nodes = (0 until n).map { RunnerNode("n$it", NodeKind.PROMPT) }
        val edges = (1 until n).map { RunnerEdge("n${it - 1}", "n$it") } +
            if (loop) listOf(RunnerEdge("n${n - 1}", "n0", EdgeType.LOOP_BACK)) else emptyList()
        return RunnerGraph("g", 1, "t", "goal", limits, nodes, edges)
    }

    private fun wide(n: Int): RunnerGraph =
        RunnerGraph("w", 1, "t", "goal", limits, (0 until n).map { RunnerNode("n$it", NodeKind.PROMPT) }, emptyList())

    private val big = Viewport(0.0, 0.0, 1e7, 1e7, 1.0)

    @Test fun strataFollowLongestPathAndIgnoreLoops() {
        val s = RenderPlanner.strata(chain(4, loop = true))
        assertEquals(listOf(0, 1, 2, 3), (0 until 4).map { s.getValue("n$it") })
    }

    @Test fun deeperStrataAreOffsetDown() {
        val p = RenderPlanner.layout(chain(3)).associateBy { it.id }
        assertTrue(p.getValue("n1").y > p.getValue("n0").y)
        assertEquals(p.getValue("n0").y, p.getValue("n2").y, 0.0)
        assertTrue(p.getValue("n2").x > p.getValue("n1").x)
    }

    @Test fun semanticZoomTiers() {
        val g = chain(5)
        assertEquals(Detail.DETAIL, RenderPlanner.plan(g, big).detail)
        assertEquals(Detail.SIMPLE, RenderPlanner.plan(g, big.copy(zoom = 0.7)).detail)
        val map = RenderPlanner.plan(g, big.copy(zoom = 0.3))
        assertEquals(Detail.MAP_ONLY, map.detail)
        assertFalse(map.drawEdges)
    }

    @Test fun moreThanSixtyVisibleDropsToSimple() {
        assertEquals(Detail.DETAIL, RenderPlanner.plan(wide(60), big).detail)
        assertEquals(Detail.SIMPLE, RenderPlanner.plan(wide(61), big).detail)
    }

    @Test fun overTwoHundredIsMapOnlyWithListEditing() {
        assertFalse(RenderPlanner.plan(wide(200), big).listEditing)
        val p = RenderPlanner.plan(wide(201), big)
        assertEquals(Detail.MAP_ONLY, p.detail)
        assertTrue(p.listEditing)
    }

    @Test fun minimapIsTransientWhilePanning() {
        assertFalse(RenderPlanner.plan(chain(3), big).showMinimap)
        assertTrue(RenderPlanner.plan(chain(3), big, panning = true).showMinimap)
    }

    @Test fun offscreenNodesAreCulled() {
        val p = RenderPlanner.plan(chain(10), Viewport(0.0, 0.0, 300.0, 2000.0, 1.0))
        assertTrue(p.visible.size < 10)
        assertTrue(p.visible.any { it.id == "n0" })
    }

    @Test fun badZoomIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { RenderPlanner.plan(chain(2), big.copy(zoom = Double.NaN)) }
        assertThrows(IllegalArgumentException::class.java) { RenderPlanner.plan(chain(2), big.copy(zoom = 0.0)) }
    }
}
