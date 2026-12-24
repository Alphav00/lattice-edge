package dev.lattice.edge.runner.contract

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Pure Kotlin validator for Lattice Edge board-artifact graphs (`v0.1.0`).
 *
 * Enforces:
 * 1. Closed schema keys (no unknown properties) and exact `schema_version == "0.1.0"`.
 * 2. Closed `ArtifactType` and `NodeType` enums and identifier patterns.
 * 3. Endpoint integrity for edges and artifacts.
 * 4. Artifact contract matching across nodes, edges, and produced artifacts.
 * 5. Board-shaped cycle rule: cycles are rejected unless broken by a declared `loop` edge.
 * 6. Semantic uniqueness for node, edge, artifact, and receipt IDs.
 * 7. Legal state transitions between node types.
 * 8. Seat registry integrity (referenced and enabled), receipt integrity (cross-linked and
 *    seat-matched), and graph budget enforcement.
 */
object BoardGraphValidator {
    private val json = Json { ignoreUnknownKeys = false; isLenient = false }

    private val rootKeys = setOf(
        "schema_version",
        "graph_id",
        "seats",
        "budget",
        "nodes",
        "edges",
        "artifacts",
        "receipts",
    )
    private val seatKeys = setOf("role", "label", "enabled")
    private val budgetKeys = setOf("max_nodes", "max_edges", "max_total_iterations", "max_wall_time_ms")
    private val nodeKeys = setOf("id", "type", "seat", "artifact_in", "artifact_out", "receipt_id")
    private val edgeKeys = setOf("id", "from", "to", "artifact_type", "loop")
    private val loopKeys = setOf("label", "max_iterations", "termination_condition")
    private val artifactKeys = setOf("id", "type", "producer_node_id", "receipt_id")
    private val receiptKeys = setOf("id", "producer_seat", "sha256", "recorded_at_iso")

    fun validateJson(rawJson: String): ValidationResult {
        val issues = mutableListOf<ValidationIssue>()
        val rootElement = try {
            json.parseToJsonElement(rawJson)
        } catch (e: Exception) {
            return ValidationResult(
                graph = null,
                issues = listOf(ValidationIssue("JSON_PARSE_ERROR", "$", "Invalid JSON: ${e.message}")),
            )
        }

        val root = rootElement as? JsonObject ?: return ValidationResult(
            graph = null,
            issues = listOf(ValidationIssue("ROOT_NOT_OBJECT", "$", "Root JSON value must be an object")),
        )

        checkClosedKeys(root, rootKeys, "$", issues)

        val schemaVersion = requireString(root, "schema_version", "$.schema_version", issues)
        if (schemaVersion != null && schemaVersion != BoardArtifactContract.SCHEMA_VERSION) {
            issues += ValidationIssue(
                "SCHEMA_VERSION_MISMATCH",
                "$.schema_version",
                "Expected schema_version '${BoardArtifactContract.SCHEMA_VERSION}', got '$schemaVersion'",
            )
        }

        val graphId = requirePattern(root, "graph_id", BoardArtifactContract.GRAPH_ID_REGEX, "$.graph_id", issues)
        val seats = parseSeats(root["seats"], issues)
        val budget = parseBudget(root["budget"], issues)
        val nodes = parseNodes(root["nodes"], issues)
        val edges = parseEdges(root["edges"], issues)
        val artifacts = parseArtifacts(root["artifacts"], issues)
        val receipts = parseReceipts(root["receipts"], issues)

        val graph = if (
            schemaVersion != null &&
            graphId != null &&
            seats != null &&
            budget != null &&
            nodes != null &&
            edges != null &&
            artifacts != null &&
            receipts != null
        ) {
            val parsed = BoardGraph(
                schemaVersion = schemaVersion,
                graphId = graphId,
                seats = seats,
                budget = budget,
                nodes = nodes,
                edges = edges,
                artifacts = artifacts,
                receipts = receipts,
            )
            validateSemantics(parsed, issues)
            parsed
        } else {
            null
        }

        return ValidationResult(
            graph = if (issues.isEmpty()) graph else null,
            issues = issues,
        )
    }

    private fun validateSemantics(graph: BoardGraph, issues: MutableList<ValidationIssue>) {
        // 1. Semantic uniqueness
        val nodesById = linkedMapOf<String, BoardNode>()
        graph.nodes.forEachIndexed { idx, node ->
            if (node.id in nodesById) {
                issues += ValidationIssue(
                    "DUPLICATE_NODE_ID",
                    "$.nodes[$idx].id",
                    "Duplicate node id '${node.id}'",
                )
            } else {
                nodesById[node.id] = node
            }
        }

        val edgeIds = mutableSetOf<String>()
        graph.edges.forEachIndexed { idx, edge ->
            if (!edgeIds.add(edge.id)) {
                issues += ValidationIssue(
                    "DUPLICATE_EDGE_ID",
                    "$.edges[$idx].id",
                    "Duplicate edge id '${edge.id}'",
                )
            }
        }

        val artifactIds = mutableSetOf<String>()
        graph.artifacts.forEachIndexed { idx, artifact ->
            if (!artifactIds.add(artifact.id)) {
                issues += ValidationIssue(
                    "DUPLICATE_ARTIFACT_ID",
                    "$.artifacts[$idx].id",
                    "Duplicate artifact id '${artifact.id}'",
                )
            }
        }

        val receiptsById = linkedMapOf<String, BoardReceipt>()
        graph.receipts.forEachIndexed { idx, receipt ->
            if (receipt.id in receiptsById) {
                issues += ValidationIssue(
                    "DUPLICATE_RECEIPT_ID",
                    "$.receipts[$idx].id",
                    "Duplicate receipt id '${receipt.id}'",
                )
            } else {
                receiptsById[receipt.id] = receipt
            }
        }

        // 2. Budget enforcement
        if (graph.nodes.size > graph.budget.maxNodes) {
            issues += ValidationIssue(
                "BUDGET_MAX_NODES_EXCEEDED",
                "$.nodes",
                "Node count ${graph.nodes.size} exceeds budget.max_nodes (${graph.budget.maxNodes})",
            )
        }
        if (graph.edges.size > graph.budget.maxEdges) {
            issues += ValidationIssue(
                "BUDGET_MAX_EDGES_EXCEEDED",
                "$.edges",
                "Edge count ${graph.edges.size} exceeds budget.max_edges (${graph.budget.maxEdges})",
            )
        }
        val totalLoopIterations = graph.edges.sumOf { it.loop?.maxIterations ?: 0 }
        if (totalLoopIterations > graph.budget.maxTotalIterations) {
            issues += ValidationIssue(
                "BUDGET_MAX_ITERATIONS_EXCEEDED",
                "$.edges",
                "Total loop max_iterations ($totalLoopIterations) exceeds budget.max_total_iterations (${graph.budget.maxTotalIterations})",
            )
        }

        // 3. Node contracts, seat registry, and receipt integrity
        graph.nodes.forEachIndexed { idx, node ->
            val allowedIn = BoardArtifactContract.allowedInputs(node.type)
            if (node.artifactIn !in allowedIn) {
                issues += ValidationIssue(
                    "ARTIFACT_CONTRACT_MISMATCH",
                    "$.nodes[$idx].artifact_in",
                    "Node '${node.id}' (${node.type}) does not accept artifact_in '${node.artifactIn}'",
                )
            }
            val expectedOut = BoardArtifactContract.expectedOutput(node.type)
            if (node.artifactOut !in expectedOut) {
                issues += ValidationIssue(
                    "ARTIFACT_CONTRACT_MISMATCH",
                    "$.nodes[$idx].artifact_out",
                    "Node '${node.id}' (${node.type}) must produce one of $expectedOut, got '${node.artifactOut}'",
                )
            }

            val seatEntry = graph.seats[node.seat]
            if (seatEntry == null) {
                issues += ValidationIssue(
                    "UNKNOWN_SEAT",
                    "$.nodes[$idx].seat",
                    "Node '${node.id}' references unregistered seat '${node.seat}'",
                )
            } else if (!seatEntry.enabled) {
                issues += ValidationIssue(
                    "DISABLED_SEAT",
                    "$.nodes[$idx].seat",
                    "Node '${node.id}' references disabled seat '${node.seat}'",
                )
            }

            val receipt = receiptsById[node.receiptId]
            if (receipt == null) {
                issues += ValidationIssue(
                    "MISSING_RECEIPT",
                    "$.nodes[$idx].receipt_id",
                    "Node '${node.id}' references missing receipt '${node.receiptId}'",
                )
            } else if (receipt.producerSeat != node.seat) {
                issues += ValidationIssue(
                    "RECEIPT_SEAT_MISMATCH",
                    "$.nodes[$idx].receipt_id",
                    "Receipt '${receipt.id}' producer_seat '${receipt.producerSeat}' does not match node seat '${node.seat}'",
                )
            }
        }

        // 4. Receipt producer seats must also exist in seat registry
        graph.receipts.forEachIndexed { idx, receipt ->
            if (receipt.producerSeat !in graph.seats) {
                issues += ValidationIssue(
                    "UNKNOWN_SEAT",
                    "$.receipts[$idx].producer_seat",
                    "Receipt '${receipt.id}' references unregistered producer_seat '${receipt.producerSeat}'",
                )
            }
        }

        // 5. Edge endpoint integrity, artifact contract match, and legal state transitions
        graph.edges.forEachIndexed { idx, edge ->
            val fromNode = nodesById[edge.from]
            val toNode = nodesById[edge.to]
            if (fromNode == null) {
                issues += ValidationIssue(
                    "DANGLING_EDGE_ENDPOINT",
                    "$.edges[$idx].from",
                    "Edge '${edge.id}' references missing source node '${edge.from}'",
                )
            }
            if (toNode == null) {
                issues += ValidationIssue(
                    "DANGLING_EDGE_ENDPOINT",
                    "$.edges[$idx].to",
                    "Edge '${edge.id}' references missing target node '${edge.to}'",
                )
            }
            if (fromNode != null && toNode != null) {
                if (!BoardArtifactContract.isLegalTransition(fromNode.type, toNode.type)) {
                    issues += ValidationIssue(
                        "ILLEGAL_STATE_TRANSITION",
                        "$.edges[$idx]",
                        "Transition '${fromNode.type}' -> '${toNode.type}' on edge '${edge.id}' is not legal",
                    )
                }
                if (edge.artifactType != fromNode.artifactOut) {
                    issues += ValidationIssue(
                        "ARTIFACT_CONTRACT_MISMATCH",
                        "$.edges[$idx].artifact_type",
                        "Edge '${edge.id}' artifact_type '${edge.artifactType}' does not match '${fromNode.id}' artifact_out '${fromNode.artifactOut}'",
                    )
                }
                if (edge.artifactType != toNode.artifactIn) {
                    issues += ValidationIssue(
                        "ARTIFACT_CONTRACT_MISMATCH",
                        "$.edges[$idx].artifact_type",
                        "Edge '${edge.id}' artifact_type '${edge.artifactType}' does not match '${toNode.id}' artifact_in '${toNode.artifactIn}'",
                    )
                }
            }
        }

        // 6. Artifact producer & receipt integrity
        graph.artifacts.forEachIndexed { idx, artifact ->
            val producer = nodesById[artifact.producerNodeId]
            if (producer == null) {
                issues += ValidationIssue(
                    "DANGLING_ARTIFACT_PRODUCER",
                    "$.artifacts[$idx].producer_node_id",
                    "Artifact '${artifact.id}' references missing producer node '${artifact.producerNodeId}'",
                )
            } else {
                if (artifact.type != producer.artifactOut) {
                    issues += ValidationIssue(
                        "ARTIFACT_CONTRACT_MISMATCH",
                        "$.artifacts[$idx].type",
                        "Artifact '${artifact.id}' type '${artifact.type}' does not match producer '${producer.id}' artifact_out '${producer.artifactOut}'",
                    )
                }
                if (artifact.receiptId != producer.receiptId) {
                    issues += ValidationIssue(
                        "RECEIPT_LINK_MISMATCH",
                        "$.artifacts[$idx].receipt_id",
                        "Artifact '${artifact.id}' receipt_id '${artifact.receiptId}' does not match producer '${producer.id}' receipt_id '${producer.receiptId}'",
                    )
                }
            }
            if (artifact.receiptId !in receiptsById) {
                issues += ValidationIssue(
                    "MISSING_RECEIPT",
                    "$.artifacts[$idx].receipt_id",
                    "Artifact '${artifact.id}' references missing receipt '${artifact.receiptId}'",
                )
            }
        }

        // 7. Board-shaped cycle rule: removing declared loop edges must yield a DAG
        detectUndeclaredCycle(nodesById.keys, graph.edges, issues)
    }

    /**
     * Checks whether the non-loop subgraph contains any directed cycle using Kahn's topological sort
     * (with DFS fallback message naming the cycle-participating nodes).
     */
    private fun detectUndeclaredCycle(
        nodeIds: Set<String>,
        edges: List<BoardEdge>,
        issues: MutableList<ValidationIssue>,
    ) {
        val nonLoopEdges = edges.filter { it.loop == null && it.from in nodeIds && it.to in nodeIds }
        val inDegree = nodeIds.associateWith { 0 }.toMutableMap()
        val adjacency = nodeIds.associateWith { mutableListOf<String>() }

        nonLoopEdges.forEach { edge ->
            adjacency.getValue(edge.from).add(edge.to)
            inDegree[edge.to] = inDegree.getValue(edge.to) + 1
        }

        val queue = ArrayDeque(inDegree.filterValues { it == 0 }.keys)
        var visitedCount = 0
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            visitedCount++
            for (next in adjacency.getValue(current)) {
                val updated = inDegree.getValue(next) - 1
                inDegree[next] = updated
                if (updated == 0) queue.addLast(next)
            }
        }

        if (visitedCount < nodeIds.size) {
            val remaining = inDegree.filterValues { it > 0 }.keys.sorted()
            issues += ValidationIssue(
                "UNDECLARED_CYCLE",
                "$.edges",
                "Graph contains an undeclared cycle without a loop edge involving nodes: ${remaining.joinToString(", ")}",
            )
        }
    }

    private fun parseSeats(element: JsonElement?, issues: MutableList<ValidationIssue>): Map<String, SeatEntry>? {
        val obj = element as? JsonObject ?: run {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", "$.seats", "seats must be a non-empty object")
            return null
        }
        if (obj.isEmpty()) {
            issues += ValidationIssue("EMPTY_SEATS_REGISTRY", "$.seats", "seats registry must contain at least one seat")
            return null
        }
        val result = linkedMapOf<String, SeatEntry>()
        var ok = true
        for ((seatId, value) in obj) {
            val path = "$.seats.$seatId"
            if (!BoardArtifactContract.SEAT_ID_REGEX.matches(seatId)) {
                issues += ValidationIssue("INVALID_PATTERN", path, "Seat id '$seatId' does not match required pattern")
                ok = false
            }
            val entryObj = value as? JsonObject
            if (entryObj == null) {
                issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Seat entry must be an object")
                ok = false
                continue
            }
            checkClosedKeys(entryObj, seatKeys, path, issues)
            val role = requireNonBlankString(entryObj, "role", "$path.role", issues)
            val label = requireNonBlankString(entryObj, "label", "$path.label", issues)
            val enabled = requireBoolean(entryObj, "enabled", "$path.enabled", issues)
            if (role != null && label != null && enabled != null) {
                result[seatId] = SeatEntry(seatId, role, label, enabled)
            } else {
                ok = false
            }
        }
        return if (ok) result else null
    }

    private fun parseBudget(element: JsonElement?, issues: MutableList<ValidationIssue>): GraphBudget? {
        val obj = element as? JsonObject ?: run {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", "$.budget", "budget must be an object")
            return null
        }
        checkClosedKeys(obj, budgetKeys, "$.budget", issues)
        val maxNodes = requireIntMin(obj, "max_nodes", 1, "$.budget.max_nodes", issues)
        val maxEdges = requireIntMin(obj, "max_edges", 0, "$.budget.max_edges", issues)
        val maxTotalIterations = requireIntMin(obj, "max_total_iterations", 1, "$.budget.max_total_iterations", issues)
        val maxWallTimeMs = requireLongMin(obj, "max_wall_time_ms", 1000L, "$.budget.max_wall_time_ms", issues)
        return if (maxNodes != null && maxEdges != null && maxTotalIterations != null && maxWallTimeMs != null) {
            GraphBudget(maxNodes, maxEdges, maxTotalIterations, maxWallTimeMs)
        } else {
            null
        }
    }

    private fun parseNodes(element: JsonElement?, issues: MutableList<ValidationIssue>): List<BoardNode>? {
        val arr = element as? JsonArray ?: run {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", "$.nodes", "nodes must be an array")
            return null
        }
        if (arr.isEmpty()) {
            issues += ValidationIssue("EMPTY_NODES", "$.nodes", "nodes array must contain at least one node")
            return null
        }
        val result = mutableListOf<BoardNode>()
        var ok = true
        arr.forEachIndexed { idx, item ->
            val path = "$.nodes[$idx]"
            val obj = item as? JsonObject
            if (obj == null) {
                issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Node entry must be an object")
                ok = false
                return@forEachIndexed
            }
            checkClosedKeys(obj, nodeKeys, path, issues)
            val id = requirePattern(obj, "id", BoardArtifactContract.ID_REGEX, "$path.id", issues)
            val type = requireEnum<NodeType>(obj, "type", "$path.type", issues)
            val seat = requirePattern(obj, "seat", BoardArtifactContract.SEAT_ID_REGEX, "$path.seat", issues)
            val artifactIn = requireEnum<ArtifactType>(obj, "artifact_in", "$path.artifact_in", issues)
            val artifactOut = requireEnum<ArtifactType>(obj, "artifact_out", "$path.artifact_out", issues)
            val receiptId = requirePattern(obj, "receipt_id", BoardArtifactContract.RECEIPT_ID_REGEX, "$path.receipt_id", issues)
            if (id != null && type != null && seat != null && artifactIn != null && artifactOut != null && receiptId != null) {
                result += BoardNode(id, type, seat, artifactIn, artifactOut, receiptId)
            } else {
                ok = false
            }
        }
        return if (ok) result else null
    }

    private fun parseEdges(element: JsonElement?, issues: MutableList<ValidationIssue>): List<BoardEdge>? {
        val arr = element as? JsonArray ?: run {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", "$.edges", "edges must be an array")
            return null
        }
        val result = mutableListOf<BoardEdge>()
        var ok = true
        arr.forEachIndexed { idx, item ->
            val path = "$.edges[$idx]"
            val obj = item as? JsonObject
            if (obj == null) {
                issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Edge entry must be an object")
                ok = false
                return@forEachIndexed
            }
            checkClosedKeys(obj, edgeKeys, path, issues)
            val id = requirePattern(obj, "id", BoardArtifactContract.ID_REGEX, "$path.id", issues)
            val from = requirePattern(obj, "from", BoardArtifactContract.ID_REGEX, "$path.from", issues)
            val to = requirePattern(obj, "to", BoardArtifactContract.ID_REGEX, "$path.to", issues)
            val artifactType = requireEnum<ArtifactType>(obj, "artifact_type", "$path.artifact_type", issues)
            val loop = if ("loop" in obj) parseLoop(obj["loop"], "$path.loop", issues) else null
            val loopOk = "loop" !in obj || loop != null
            if (id != null && from != null && to != null && artifactType != null && loopOk) {
                result += BoardEdge(id, from, to, artifactType, loop)
            } else {
                ok = false
            }
        }
        return if (ok) result else null
    }

    private fun parseLoop(element: JsonElement?, path: String, issues: MutableList<ValidationIssue>): LoopDeclaration? {
        val obj = element as? JsonObject ?: run {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "loop must be an object")
            return null
        }
        checkClosedKeys(obj, loopKeys, path, issues)
        val label = requireNonBlankString(obj, "label", "$path.label", issues)
        val maxIterations = requireIntMin(obj, "max_iterations", 1, "$path.max_iterations", issues)
        val termination = requireNonBlankString(obj, "termination_condition", "$path.termination_condition", issues)
        return if (label != null && maxIterations != null && termination != null) {
            LoopDeclaration(label, maxIterations, termination)
        } else {
            null
        }
    }

    private fun parseArtifacts(element: JsonElement?, issues: MutableList<ValidationIssue>): List<BoardArtifact>? {
        val arr = element as? JsonArray ?: run {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", "$.artifacts", "artifacts must be an array")
            return null
        }
        val result = mutableListOf<BoardArtifact>()
        var ok = true
        arr.forEachIndexed { idx, item ->
            val path = "$.artifacts[$idx]"
            val obj = item as? JsonObject
            if (obj == null) {
                issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Artifact entry must be an object")
                ok = false
                return@forEachIndexed
            }
            checkClosedKeys(obj, artifactKeys, path, issues)
            val id = requirePattern(obj, "id", BoardArtifactContract.ARTIFACT_ID_REGEX, "$path.id", issues)
            val type = requireEnum<ArtifactType>(obj, "type", "$path.type", issues)
            val producerNodeId = requirePattern(obj, "producer_node_id", BoardArtifactContract.ID_REGEX, "$path.producer_node_id", issues)
            val receiptId = requirePattern(obj, "receipt_id", BoardArtifactContract.RECEIPT_ID_REGEX, "$path.receipt_id", issues)
            if (id != null && type != null && producerNodeId != null && receiptId != null) {
                result += BoardArtifact(id, type, producerNodeId, receiptId)
            } else {
                ok = false
            }
        }
        return if (ok) result else null
    }

    private fun parseReceipts(element: JsonElement?, issues: MutableList<ValidationIssue>): List<BoardReceipt>? {
        val arr = element as? JsonArray ?: run {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", "$.receipts", "receipts must be an array")
            return null
        }
        val result = mutableListOf<BoardReceipt>()
        var ok = true
        arr.forEachIndexed { idx, item ->
            val path = "$.receipts[$idx]"
            val obj = item as? JsonObject
            if (obj == null) {
                issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Receipt entry must be an object")
                ok = false
                return@forEachIndexed
            }
            checkClosedKeys(obj, receiptKeys, path, issues)
            val id = requirePattern(obj, "id", BoardArtifactContract.RECEIPT_ID_REGEX, "$path.id", issues)
            val producerSeat = requirePattern(obj, "producer_seat", BoardArtifactContract.SEAT_ID_REGEX, "$path.producer_seat", issues)
            val sha256 = requirePattern(obj, "sha256", BoardArtifactContract.SHA256_REGEX, "$path.sha256", issues)
            val recordedAtIso = requireNonBlankString(obj, "recorded_at_iso", "$path.recorded_at_iso", issues)
            if (id != null && producerSeat != null && sha256 != null && recordedAtIso != null) {
                result += BoardReceipt(id, producerSeat, sha256, recordedAtIso)
            } else {
                ok = false
            }
        }
        return if (ok) result else null
    }

    private fun checkClosedKeys(
        obj: JsonObject,
        allowed: Set<String>,
        path: String,
        issues: MutableList<ValidationIssue>,
    ) {
        obj.keys.filter { it !in allowed }.forEach { unknown ->
            issues += ValidationIssue(
                "UNKNOWN_KEY",
                "$path.$unknown",
                "Unknown key '$unknown' is forbidden by closed schema v${BoardArtifactContract.SCHEMA_VERSION}",
            )
        }
    }

    private fun requireString(
        obj: JsonObject,
        key: String,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): String? {
        val prim = obj[key] as? JsonPrimitive
        if (prim == null || !prim.isString) {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Field '$key' must be a string")
            return null
        }
        return prim.content
    }

    private fun requireNonBlankString(
        obj: JsonObject,
        key: String,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): String? {
        val value = requireString(obj, key, path, issues) ?: return null
        if (value.isBlank()) {
            issues += ValidationIssue("EMPTY_STRING", path, "Field '$key' must not be blank")
            return null
        }
        return value
    }

    private fun requirePattern(
        obj: JsonObject,
        key: String,
        regex: Regex,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): String? {
        val value = requireString(obj, key, path, issues) ?: return null
        if (!regex.matches(value)) {
            issues += ValidationIssue("INVALID_PATTERN", path, "Field '$key' value '$value' does not match pattern ${regex.pattern}")
            return null
        }
        return value
    }

    private fun requireBoolean(
        obj: JsonObject,
        key: String,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): Boolean? {
        val prim = obj[key] as? JsonPrimitive
        val value = prim?.takeIf { !it.isString }?.booleanOrNull
        if (value == null) {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Field '$key' must be a boolean")
            return null
        }
        return value
    }

    private fun requireIntMin(
        obj: JsonObject,
        key: String,
        min: Int,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): Int? {
        val prim = obj[key] as? JsonPrimitive
        val value = prim?.takeIf { !it.isString }?.intOrNull
        if (value == null) {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Field '$key' must be an integer")
            return null
        }
        if (value < min) {
            issues += ValidationIssue("OUT_OF_RANGE", path, "Field '$key' must be >= $min, got $value")
            return null
        }
        return value
    }

    private fun requireLongMin(
        obj: JsonObject,
        key: String,
        min: Long,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): Long? {
        val prim = obj[key] as? JsonPrimitive
        val value = prim?.takeIf { !it.isString }?.longOrNull
        if (value == null) {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Field '$key' must be an integer")
            return null
        }
        if (value < min) {
            issues += ValidationIssue("OUT_OF_RANGE", path, "Field '$key' must be >= $min, got $value")
            return null
        }
        return value
    }

    private inline fun <reified T : Enum<T>> requireEnum(
        obj: JsonObject,
        key: String,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): T? {
        val prim = obj[key] as? JsonPrimitive
        val raw = prim?.takeIf { it.isString }?.contentOrNull
        if (raw == null) {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Field '$key' must be an enum string")
            return null
        }
        return enumValues<T>().firstOrNull { it.name == raw } ?: run {
            issues += ValidationIssue(
                "INVALID_ENUM",
                path,
                "Invalid value '$raw' for ${T::class.simpleName}; allowed: ${enumValues<T>().joinToString()}",
            )
            null
        }
    }
}
