package dev.lattice.edge.runner.contract

/**
 * Closed artifact contract definitions for Lattice Edge board-shaped execution graphs (v0.1.0).
 *
 * Every numeric ceiling and string-length cap mirrors
 * `schemas/board-graph/lattice-edge.board-graph.v0.1.0.schema.json` identically.
 */
enum class ArtifactType {
    NONE,
    WORK_ORDER,
    DECISION,
    CHOICE,
    WEBPAGE,
    APP,
    GAME,
}

enum class NodeType {
    START,
    WORK_ORDER_GEN,
    DECIDE,
    CHOICE_GATE,
    BUILD_WEBPAGE,
    BUILD_APP,
    BUILD_GAME,
    TERMINAL,
}

data class SeatEntry(
    val id: String,
    val role: String,
    val label: String,
    val enabled: Boolean,
)

data class GraphBudget(
    val maxNodes: Int,
    val maxEdges: Int,
    val maxTotalIterations: Int,
    val maxWallTimeMs: Long,
)

data class LoopDeclaration(
    val label: String,
    val maxIterations: Int,
    val terminationCondition: String,
)

data class BoardNode(
    val id: String,
    val type: NodeType,
    val seat: String,
    val artifactIn: ArtifactType,
    val artifactOut: ArtifactType,
    val receiptId: String,
)

data class BoardEdge(
    val id: String,
    val from: String,
    val to: String,
    val artifactType: ArtifactType,
    val loop: LoopDeclaration? = null,
)

data class BoardArtifact(
    val id: String,
    val type: ArtifactType,
    val producerNodeId: String,
    val receiptId: String,
)

data class BoardReceipt(
    val id: String,
    val producerSeat: String,
    val sha256: String,
    val recordedAtIso: String,
)

data class BoardGraph(
    val schemaVersion: String,
    val graphId: String,
    val seats: Map<String, SeatEntry>,
    val budget: GraphBudget,
    val nodes: List<BoardNode>,
    val edges: List<BoardEdge>,
    val artifacts: List<BoardArtifact>,
    val receipts: List<BoardReceipt>,
)

data class ValidationIssue(
    val code: String,
    val path: String,
    val message: String,
)

data class ValidationResult(
    val graph: BoardGraph?,
    val issues: List<ValidationIssue>,
) {
    val isValid: Boolean
        get() = issues.isEmpty() && graph != null
}

object BoardArtifactContract {
    const val SCHEMA_VERSION = "0.1.0"

    /** Pre-parse raw UTF-8 payload byte cap (256 KiB). */
    const val MAX_PAYLOAD_BYTES = 262_144

    /** Hard absolute budget ceilings (mirrored identically in JSON Schema v0.1.0). */
    const val MIN_NODES = 1
    const val MAX_NODES_CEILING = 64
    const val MIN_EDGES = 0
    const val MAX_EDGES_CEILING = 128
    const val MIN_TOTAL_ITERATIONS = 1
    const val MAX_TOTAL_ITERATIONS_CEILING = 32
    const val MIN_WALL_TIME_MS = 1_000L
    const val MAX_WALL_TIME_MS_CEILING = 600_000L

    /** Mirrored string length caps (identical to JSON Schema v0.1.0). */
    const val SEAT_ROLE_MAX_LEN = 64
    const val SEAT_LABEL_MAX_LEN = 64
    const val LOOP_LABEL_MAX_LEN = 64
    const val LOOP_TERMINATION_MAX_LEN = 256
    const val RECORDED_AT_ISO_MIN_LEN = 20
    const val RECORDED_AT_ISO_MAX_LEN = 64

    val GRAPH_ID_REGEX = Regex("^[a-z][a-z0-9_-]{2,63}$")
    val ID_REGEX = Regex("^[a-z][a-z0-9_-]{0,63}$")
    val SEAT_ID_REGEX = Regex("^[a-z][a-z0-9_-]{1,31}$")
    val ARTIFACT_ID_REGEX = Regex("^art_[a-z0-9_-]{2,64}$")
    val RECEIPT_ID_REGEX = Regex("^rcpt_[a-z0-9_-]{6,64}$")
    val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    /**
     * Exact allowed input/output artifact contract per NodeType.
     */
    fun allowedInputs(type: NodeType): Set<ArtifactType> = when (type) {
        NodeType.START -> setOf(ArtifactType.NONE)
        NodeType.WORK_ORDER_GEN -> setOf(ArtifactType.NONE, ArtifactType.DECISION, ArtifactType.CHOICE)
        NodeType.DECIDE -> setOf(ArtifactType.WORK_ORDER, ArtifactType.CHOICE)
        NodeType.CHOICE_GATE -> setOf(ArtifactType.WORK_ORDER, ArtifactType.DECISION)
        NodeType.BUILD_WEBPAGE -> setOf(ArtifactType.DECISION, ArtifactType.CHOICE)
        NodeType.BUILD_APP -> setOf(ArtifactType.DECISION, ArtifactType.CHOICE)
        NodeType.BUILD_GAME -> setOf(ArtifactType.DECISION, ArtifactType.CHOICE)
        NodeType.TERMINAL -> setOf(
            ArtifactType.WORK_ORDER,
            ArtifactType.DECISION,
            ArtifactType.CHOICE,
            ArtifactType.WEBPAGE,
            ArtifactType.APP,
            ArtifactType.GAME,
        )
    }

    fun expectedOutput(type: NodeType): Set<ArtifactType> = when (type) {
        NodeType.START -> setOf(ArtifactType.NONE)
        NodeType.WORK_ORDER_GEN -> setOf(ArtifactType.WORK_ORDER)
        NodeType.DECIDE -> setOf(ArtifactType.DECISION)
        NodeType.CHOICE_GATE -> setOf(ArtifactType.CHOICE)
        NodeType.BUILD_WEBPAGE -> setOf(ArtifactType.WEBPAGE)
        NodeType.BUILD_APP -> setOf(ArtifactType.APP)
        NodeType.BUILD_GAME -> setOf(ArtifactType.GAME)
        NodeType.TERMINAL -> setOf(ArtifactType.NONE)
    }

    /**
     * Legal directed transitions between node types on the board surface.
     */
    fun isLegalTransition(from: NodeType, to: NodeType): Boolean = when (from) {
        NodeType.START -> to == NodeType.WORK_ORDER_GEN
        NodeType.WORK_ORDER_GEN -> to in setOf(
            NodeType.DECIDE,
            NodeType.CHOICE_GATE,
            NodeType.TERMINAL,
        )
        NodeType.DECIDE -> to in setOf(
            NodeType.CHOICE_GATE,
            NodeType.BUILD_WEBPAGE,
            NodeType.BUILD_APP,
            NodeType.BUILD_GAME,
            NodeType.WORK_ORDER_GEN,
            NodeType.TERMINAL,
        )
        NodeType.CHOICE_GATE -> to in setOf(
            NodeType.DECIDE,
            NodeType.BUILD_WEBPAGE,
            NodeType.BUILD_APP,
            NodeType.BUILD_GAME,
            NodeType.WORK_ORDER_GEN,
            NodeType.TERMINAL,
        )
        NodeType.BUILD_WEBPAGE,
        NodeType.BUILD_APP,
        NodeType.BUILD_GAME,
        -> to == NodeType.TERMINAL
        NodeType.TERMINAL -> false
    }
}
