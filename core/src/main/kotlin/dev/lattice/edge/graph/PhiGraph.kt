package dev.lattice.edge.graph

/** One module cluster at one rank. Nodes are ordered by id. */
data class PhiCluster(val module: String, val nodes: List<PhiNode>)

/** One rank band. Seed bands come first, then wave bands; no band mixes the two layers. */
data class PhiLane(val rank: Int, val layer: PhiLayer, val clusters: List<PhiCluster>) {
    val nodes: List<PhiNode> get() = clusters.flatMap { it.nodes }
}

/**
 * A validated Phi graph. Every derived value is computed from the seven input fields.
 *
 * Ranks keep the layers apart: `R_seed` is the longest seed path, a seed ranks by its longest path
 * from a seed source, and a wave ranks at `R_seed + 1` plus its longest wave-local path. Leak edges
 * (wave to seed) are excluded from the rank calculation, so a leak cannot pull a seed down or a
 * wave up.
 */
@ExperimentalPhiApi
class PhiGraph(val nodes: List<PhiNode>) {
    val nodeById: Map<String, PhiNode> = nodes.associateBy { it.id }

    /** Every edge, in node order then deps order. [PhiEdge.leak] is true for wave to seed only. */
    val edges: List<PhiEdge> = nodes.flatMap { node ->
        node.deps.mapNotNull { dep ->
            val target = nodeById[dep] ?: return@mapNotNull null
            PhiEdge(node.id, dep, node.layer == PhiLayer.ANALYTIC_WAVE && target.layer == PhiLayer.ALGEBRAIC_SEED)
        }
    }

    val leaks: List<PhiEdge> = edges.filter { it.leak }

    /** Number of upstream dependencies per node. */
    val fanIn: Map<String, Int> = nodes.associate { node -> node.id to edges.count { it.to == node.id } }

    /** Number of incident leak edges per node: a leak counts for both endpoints. */
    val boundaryLeak: Map<String, Int> =
        nodes.associate { node -> node.id to leaks.count { it.from == node.id || it.to == node.id } }

    private val predecessors: Map<String, List<String>> = edges.groupBy({ it.to }, { it.from })
    private val successors: Map<String, List<String>> = edges.groupBy({ it.from }, { it.to })

    /** `R_seed`: the longest seed path, or 0 when the graph has no seed. */
    val maxSeedRank: Int = nodes.filter { it.layer == PhiLayer.ALGEBRAIC_SEED }
        .maxOfOrNull { rankOf(it.id, PhiLayer.ALGEBRAIC_SEED) }
        ?: 0

    /** Rank per node. Seed bands start at 0; wave bands start after [maxSeedRank]. */
    val rank: Map<String, Int> = nodes.associate { node ->
        val local = rankOf(node.id, node.layer)
        node.id to if (node.layer == PhiLayer.ALGEBRAIC_SEED) local else maxSeedRank + 1 + local
    }

    /** Nodes reachable upstream of [id], not including [id]. Leak edges are followed. */
    fun ancestors(id: String): Set<String> = closure(id, predecessors)

    /** Nodes reachable downstream of [id], not including [id]. Leak edges are followed. */
    fun descendants(id: String): Set<String> = closure(id, successors)

    /** The selection cone: ancestors, descendants and the node itself. */
    fun cone(id: String): Set<String> = ancestors(id) + descendants(id) + id

    /**
     * The lanes of the drawing, top to bottom. Each lane holds module clusters. Clusters follow the
     * order (earliest rank in the cluster, module name); nodes inside a cluster follow their id.
     */
    fun lanes(): List<PhiLane> {
        val clusterRank = nodes.groupBy { it.module }
            .mapValues { (_, group) -> group.minOf { rank.getValue(it.id) } }
        val order = nodes.map { it.module }.distinct()
            .sortedWith(compareBy({ clusterRank.getValue(it) }, { it }))

        return nodes.map { rank.getValue(it.id) }.distinct().sorted().map { value ->
            val atRank = nodes.filter { rank.getValue(it.id) == value }
            val clusters = order.mapNotNull { module ->
                val inCluster = atRank.filter { it.module == module }
                if (inCluster.isEmpty()) null else PhiCluster(module, inCluster.sortedBy { it.id })
            }
            val layer = atRank.first().layer
            PhiLane(value, layer, clusters)
        }
    }

    /** Longest path from an upstream source inside one layer, leak edges excluded by construction. */
    private fun rankOf(id: String, layer: PhiLayer): Int {
        val memo = mutableMapOf<String, Int>()
        fun walk(current: String): Int = memo.getOrPut(current) {
            val upstream = predecessors[current].orEmpty().filter { nodeById[it]?.layer == layer }
            if (upstream.isEmpty()) 0 else 1 + upstream.maxOf { walk(it) }
        }
        return walk(id)
    }

    private fun closure(id: String, links: Map<String, List<String>>): Set<String> {
        val seen = linkedSetOf<String>()
        val queue = ArrayDeque(links[id].orEmpty())
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (next == id || !seen.add(next)) continue
            queue.addAll(links[next].orEmpty())
        }
        return seen
    }
}
