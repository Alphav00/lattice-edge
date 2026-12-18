package dev.lattice.edge.runner

/** The only graph format this Runner reads. */
const val GRAPH_FORMAT = "lattice-runner/graph@1"

/**
 * The node kinds of graph format 1. The node life (prep, exec, post) and the labelled edges out of
 * a [BRANCH] node follow PocketFlow (github.com/the-pocket/PocketFlow), ported as an idea, not code.
 */
enum class NodeKind(val wire: String) {
    INPUT("input"),
    PROMPT("prompt"),
    MODEL("model"),
    TOOL("tool"),
    DECIDE("decide"),
    BRANCH("branch"),
    LOOP("loop"),
    HUMAN("human"),
    GATE("gate"),
    SUBGRAPH("subgraph"),
    OUTPUT("output"),
    ;

    companion object {
        fun of(wire: String): NodeKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * Hard limits for a run. Every field is required at graph level: there is no unbounded run.
 * Names match the Horus governed-agent-graphs contract (graph-contract.yaml).
 */
data class RunLimits(
    val maxRetries: Int,
    val maxDepth: Int,
    val maxFanOut: Int,
    val maxTokens: Long,
    val maxCostUsd: Double,
    val totalWallSeconds: Long,
    val maxNodeRuns: Int,
) {
    /** True when every value of [other] is at or below this one, so [other] only tightens. */
    fun allowsWithin(other: PartialLimits): Boolean =
        (other.maxRetries ?: maxRetries) <= maxRetries &&
            (other.maxDepth ?: maxDepth) <= maxDepth &&
            (other.maxFanOut ?: maxFanOut) <= maxFanOut &&
            (other.maxTokens ?: maxTokens) <= maxTokens &&
            (other.maxCostUsd ?: maxCostUsd) <= maxCostUsd &&
            (other.totalWallSeconds ?: totalWallSeconds) <= totalWallSeconds &&
            (other.maxNodeRuns ?: maxNodeRuns) <= maxNodeRuns

    companion object {
        val FIELDS = listOf(
            "max_retries",
            "max_depth",
            "max_fan_out",
            "max_tokens",
            "max_cost_usd",
            "total_wall_seconds",
            "max_node_runs",
        )
    }
}

/** Node-level limits: any field may be left out, and a given one may only tighten the graph's. */
data class PartialLimits(
    val maxRetries: Int? = null,
    val maxDepth: Int? = null,
    val maxFanOut: Int? = null,
    val maxTokens: Long? = null,
    val maxCostUsd: Double? = null,
    val totalWallSeconds: Long? = null,
    val maxNodeRuns: Int? = null,
)

/** One node. [params] holds kind-specific string values; [needs] lists host capabilities. */
data class RunnerNode(
    val id: String,
    val kind: NodeKind,
    val params: Map<String, String> = emptyMap(),
    val needs: Set<String> = emptySet(),
    val limits: PartialLimits = PartialLimits(),
)

/** An edge from [from] to [to]. Only edges out of a branch node carry a [label]. */
data class RunnerEdge(val from: String, val to: String, val label: String? = null)

/** A loaded graph. Load it with [GraphLoader] and check it with [GraphValidator] before running. */
data class RunnerGraph(
    val id: String,
    val version: Int,
    val title: String,
    val ownerGoal: String,
    val limits: RunLimits,
    val nodes: List<RunnerNode>,
    val edges: List<RunnerEdge>,
) {
    val nodeById: Map<String, RunnerNode> by lazy { nodes.associateBy { it.id } }
}
