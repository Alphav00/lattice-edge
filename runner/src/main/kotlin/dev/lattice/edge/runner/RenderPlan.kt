package dev.lattice.edge.runner

/**
 * Sprint 5 (render), model part only: decides what the canvas may draw.
 * Pure Kotlin so the phone UI (Sprint 6) and tests share one rule set.
 * fps is measured on a phone later; this only enforces the node caps.
 */
enum class Detail { DETAIL, SIMPLE, MAP_ONLY }

data class Viewport(val x: Double, val y: Double, val width: Double, val height: Double, val zoom: Double)

data class Placed(val id: String, val stratum: Int, val x: Double, val y: Double)

data class RenderPlan(
    val detail: Detail,
    val visible: List<Placed>,
    val drawEdges: Boolean,
    val showMinimap: Boolean,
    /** True when the canvas has too many nodes: edit in the List view instead. */
    val listEditing: Boolean,
    val reason: String,
)

object RenderPlanner {
    const val MAX_DETAILED = 60
    const val MAX_SIMPLIFIED = 200
    const val SIMPLE_BELOW_ZOOM = 1.0
    const val MAP_BELOW_ZOOM = 0.5
    const val COLUMN = 240.0
    const val ROW = 120.0
    /** Strata offset: odd depths shift down a little (alternating, so same-row nodes are not collinear and deep graphs do not drift). */
    const val STRATUM_OFFSET = 18.0

    /** Stratum = longest forward path from an entry; back edges (loops, rumination) are ignored. */
    fun strata(graph: RunnerGraph): Map<String, Int> {
        val forward = graph.forwardEdges
        val ids = graph.nodes.map { it.id }
        val known = ids.toHashSet()
        // Fail closed: an edge to or from a node that is not in the graph would stall Kahn (Sprint 5 audit).
        forward.firstOrNull { it.from !in known || it.to !in known }?.let { throw IllegalArgumentException("Dangling edge ${it.from} -> ${it.to}: both ends must be nodes of the graph.") }
        val incoming = ids.associateWith { id -> forward.count { it.to == id } }.toMutableMap()
        val depth = ids.associateWith { 0 }.toMutableMap()
        val queue = ArrayDeque(ids.filter { incoming[it] == 0 })
        val done = HashSet<String>()
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            done += id
            for (e in forward.filter { it.from == id }) {
                if (e.to !in depth) continue
                depth[e.to] = maxOf(depth.getValue(e.to), depth.getValue(id) + 1)
                incoming[e.to] = incoming.getValue(e.to) - 1
                if (incoming[e.to] == 0) queue.addLast(e.to)
            }
        }
        // Nodes left in a cycle of forward edges keep the deepest depth seen so far.
        return depth
    }

    fun layout(graph: RunnerGraph): List<Placed> {
        val s = strata(graph)
        // row(v) = rank of v among nodes of equal depth, in the spec's "<" order (T24, T27).
        val order = requireNotNull(GraphValidator.minHeapOrder(graph)) { "Graph ${graph.id} has a cycle or a dangling edge; it has no layout." }
        val rank = HashMap<String, Int>()
        val rows = HashMap<Int, Int>()
        order.forEach { id -> rank[id] = rows.merge(s.getValue(id), 1, Int::plus)!! - 1 }
        return graph.nodes.map { n ->
            val st = s.getValue(n.id)
            Placed(n.id, st, st * COLUMN, rank.getValue(n.id) * ROW + (st % 2) * STRATUM_OFFSET)
        }
    }

    fun plan(graph: RunnerGraph, view: Viewport, panning: Boolean = false): RenderPlan {
        require(view.zoom.isFinite() && view.zoom > 0) { "zoom must be a positive number" }
        require(view.x.isFinite() && view.y.isFinite()) { "viewport x and y must be finite numbers" }
        require(view.width.isFinite() && view.width > 0 && view.height.isFinite() && view.height > 0) { "viewport width and height must be finite numbers above 0" }
        val all = layout(graph)
        val w = view.width / view.zoom
        val h = view.height / view.zoom
        val visible = all.filter { it.x >= view.x - COLUMN && it.x <= view.x + w && it.y >= view.y - ROW && it.y <= view.y + h }
        val big = all.size > MAX_SIMPLIFIED
        if (visible.size > MAX_SIMPLIFIED || (big && view.zoom < SIMPLE_BELOW_ZOOM)) {
            return RenderPlan(Detail.MAP_ONLY, visible, false, true, big,
                "${visible.size} visible of ${all.size}: map only, edit in the list or zoom in.")
        }
        val (detail, reason) = when {
            view.zoom < MAP_BELOW_ZOOM -> Detail.MAP_ONLY to "zoomed out: map"
            view.zoom < SIMPLE_BELOW_ZOOM -> Detail.SIMPLE to "zoomed out: simple cards"
            visible.size > MAX_DETAILED -> Detail.SIMPLE to "${visible.size} visible is over $MAX_DETAILED: simple cards"
            else -> Detail.DETAIL to "detail"
        }
        return RenderPlan(detail, visible, detail != Detail.MAP_ONLY, panning || detail == Detail.MAP_ONLY, big, reason)
    }
}
