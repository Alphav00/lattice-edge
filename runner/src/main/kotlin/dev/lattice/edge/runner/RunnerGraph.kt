package dev.lattice.edge.runner

/** The only graph format this Runner reads. */
const val GRAPH_FORMAT = "lattice-runner/graph@1"

/**
 * The model follows Chi's "Lattice Runner Design Document v1.0" (section 9, data model): typed
 * edges, hold or transmit per node, an append-only prompt vault, and loops that are declared
 * constructs, never free cycles. Kinds are this Runner's addition so a host can tell what a node does.
 */
enum class NodeKind(val wire: String) {
    INPUT("input"),
    PROMPT("prompt"),
    MODEL("model"),
    TOOL("tool"),
    DECIDE("decide"),
    BRANCH("branch"),
    GATE("gate"),
    HUMAN("human"),
    SUBGRAPH("subgraph"),
    SINK("sink"),
    ;

    companion object {
        fun of(wire: String): NodeKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * Hold (default): the run pauses with the vault version ready and Chi copies it out. Transmit: the
 * node sends that version to its seat. A failed transmit drops back to hold; the vault is canonical.
 */
enum class NodeMode(val wire: String) {
    HOLD("hold"),
    TRANSMIT("transmit"),
    ;

    companion object {
        fun of(wire: String): NodeMode? = entries.firstOrNull { it.wire == wire }
    }
}

/** Bypass passes input through untouched; muted blocks downstream. Kept apart, as in ComfyUI. */
enum class Bypass(val wire: String) {
    NONE("none"),
    BYPASS("bypass"),
    MUTED("muted"),
    ;

    companion object {
        fun of(wire: String): Bypass? = entries.firstOrNull { it.wire == wire }
    }
}

/** The five typed signals plus custom (design doc 2.2). */
enum class EdgeType(val wire: String) {
    FLOW("flow"),
    LOOP_BACK("loopBack"),
    DROP_OFF("dropOff"),
    RUMINATION("rumination"),
    FAT_TAIL("fatTail"),
    CUSTOM("custom"),
    ;

    companion object {
        fun of(wire: String): EdgeType? = entries.firstOrNull { it.wire == wire }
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

/**
 * One node. [seat] is who does the job (a model route, a tool, a person). [vaultRef] is the sha256
 * of the vault version the node points at. [params] holds kind-specific string values.
 */
data class RunnerNode(
    val id: String,
    val kind: NodeKind,
    val name: String = id,
    val seat: String? = null,
    val mode: NodeMode = NodeMode.HOLD,
    val bypass: Bypass = Bypass.NONE,
    val vaultRef: String? = null,
    val params: Map<String, String> = emptyMap(),
    val needs: Set<String> = emptySet(),
    val limits: PartialLimits = PartialLimits(),
)

/**
 * Budget for a loop-back or rumination edge. Loop-back needs [maxIterations]; rumination needs all
 * four budgets (iterations, tokens, time, no-progress threshold), per design doc 3.2.
 */
data class EdgeBudget(
    val maxIterations: Int? = null,
    val maxTokens: Long? = null,
    val maxSeconds: Long? = null,
    val noProgressDelta: Double? = null,
)

/**
 * A typed edge. [condition] is the branch label, the loop exit condition or the fat-tail trigger.
 * [customName] names a custom edge type; [customLoop] gives it loop semantics (and loop guards).
 */
data class RunnerEdge(
    val from: String,
    val to: String,
    val type: EdgeType = EdgeType.FLOW,
    val condition: String? = null,
    val budget: EdgeBudget? = null,
    val probability: Double? = null,
    val customName: String? = null,
    val customLoop: Boolean = false,
) {
    /** Loop edges are iteration constructs over a loop header; they are left out of the DAG check. */
    val isLoop: Boolean get() = type == EdgeType.LOOP_BACK || type == EdgeType.RUMINATION || (type == EdgeType.CUSTOM && customLoop)
}

/** A loaded graph. Load it with [GraphLoader] and check it with [GraphValidator] before running. */
data class RunnerGraph(
    val id: String,
    val version: Int,
    val title: String,
    val ownerGoal: String,
    val limits: RunLimits,
    val nodes: List<RunnerNode>,
    val edges: List<RunnerEdge>,
    /** sha256 of the graph file as canonical JSON (keys sorted, no spaces), set by [GraphLoader]. */
    val canonicalSha256: String = "",
) {
    val nodeById: Map<String, RunnerNode> by lazy { nodes.associateBy { it.id } }
    val forwardEdges: List<RunnerEdge> by lazy { edges.filterNot { it.isLoop } }
}
