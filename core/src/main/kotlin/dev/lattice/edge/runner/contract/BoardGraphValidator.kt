package dev.lattice.edge.runner.contract

import dev.lattice.edge.board.BoardDslValidator
import dev.lattice.edge.board.DslValidationResult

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
 * 1. Pre-parse UTF-8 payload byte cap (`MAX_PAYLOAD_BYTES` = 256 KiB).
 * 2. Pre-parse nesting-depth cap (`MAX_NESTING_DEPTH` = 32) and strict duplicate-key
 *    rejection at every JSON object nesting depth before parsing.
 * 3. Closed schema keys (no unknown properties) and exact `schema_version == "0.1.0"`.
 * 4. Closed `ArtifactType`/`NodeType` enums, identifier patterns, ISO-8601 receipt timestamps,
 *    and mirrored string length caps matching the JSON Schema.
 * 5. Hard absolute budget ceilings (`max_nodes`, `max_edges`, `max_total_iterations`,
 *    `max_wall_time_ms`) plus runtime `elapsedWallTimeMs` enforcement when provided.
 *    When `elapsedWallTimeMs` is omitted (static pre-run validation), `max_wall_time_ms` is
 *    validated against its bounds and remains declarative until runtime.
 * 6. Endpoint integrity for edges and artifacts.
 * 7. Artifact completeness (exactly one artifact per producing node; no NONE artifacts) and
 *    contract matching across nodes, edges, and produced artifacts.
 * 8. Receipt uniqueness (one receipt per node; no reuse across nodes) and no orphan receipts.
 * 9. Board-shaped cycle rule: cycles are rejected unless broken by a declared `loop` edge.
 * 10. Graph shape rule: multiple `START` nodes are always rejected. Standalone subgraph fragments
 *     are allowed by default (`requireFullJourney = false`); when `requireFullJourney = true`,
 *     exactly one `START`, at least one `TERMINAL`, and reachability from `START` are enforced.
 */
object BoardGraphValidator {
    private const val MAX_NESTING_DEPTH = 32

    private val json = Json { ignoreUnknownKeys = false; isLenient = false }

    private val iso8601Regex = Regex(
        "^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d{1,9})?(Z|[+-](\\d{2}):(\\d{2}))$",
    )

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

    fun validateJson(
        rawJson: String,
        elapsedWallTimeMs: Long? = null,
        requireFullJourney: Boolean = false,
    ): ValidationResult {
        val byteSize = rawJson.toByteArray(Charsets.UTF_8).size
        if (byteSize > BoardArtifactContract.MAX_PAYLOAD_BYTES) {
            return ValidationResult(
                graph = null,
                issues = listOf(
                    ValidationIssue(
                        "PAYLOAD_TOO_LARGE",
                        "$",
                        "Payload size $byteSize bytes exceeds maximum allowed ${BoardArtifactContract.MAX_PAYLOAD_BYTES} bytes",
                    ),
                ),
            )
        }

        val duplicateKeyIssues = findDuplicateObjectKeys(rawJson)
        if (duplicateKeyIssues.isNotEmpty()) {
            return ValidationResult(graph = null, issues = duplicateKeyIssues)
        }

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
            validateSemantics(parsed, elapsedWallTimeMs, requireFullJourney, issues)
            parsed
        } else {
            null
        }

        return ValidationResult(
            graph = if (issues.isEmpty()) graph else null,
            issues = issues,
        )
    }

    private fun validateSemantics(
        graph: BoardGraph,
        elapsedWallTimeMs: Long?,
        requireFullJourney: Boolean,
        issues: MutableList<ValidationIssue>,
    ) {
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

        // 2. Budget enforcement (node count, edge count, Long-summed loop iterations, optional runtime wall time)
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
        val totalLoopIterations: Long = graph.edges.fold(0L) { acc, edge ->
            acc + (edge.loop?.maxIterations?.toLong() ?: 0L)
        }
        if (totalLoopIterations > graph.budget.maxTotalIterations.toLong()) {
            issues += ValidationIssue(
                "BUDGET_MAX_ITERATIONS_EXCEEDED",
                "$.edges",
                "Total loop max_iterations ($totalLoopIterations) exceeds budget.max_total_iterations (${graph.budget.maxTotalIterations})",
            )
        }
        if (elapsedWallTimeMs != null && elapsedWallTimeMs > graph.budget.maxWallTimeMs) {
            issues += ValidationIssue(
                "BUDGET_MAX_WALL_TIME_EXCEEDED",
                "$.budget.max_wall_time_ms",
                "Elapsed wall time ${elapsedWallTimeMs}ms exceeds budget.max_wall_time_ms (${graph.budget.maxWallTimeMs}ms)",
            )
        }

        // 3. Node contracts, seat registry, and unique per-node receipt integrity
        val receiptOwners = mutableMapOf<String, String>()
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

            val existingOwner = receiptOwners.putIfAbsent(node.receiptId, node.id)
            if (existingOwner != null && existingOwner != node.id) {
                issues += ValidationIssue(
                    "DUPLICATE_RECEIPT_USAGE",
                    "$.nodes[$idx].receipt_id",
                    "Receipt '${node.receiptId}' is already used by node '${existingOwner}' and cannot be reused by '${node.id}'",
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

        // 4. Receipt producer seats must exist in registry; reject orphan receipts
        graph.receipts.forEachIndexed { idx, receipt ->
            if (receipt.producerSeat !in graph.seats) {
                issues += ValidationIssue(
                    "UNKNOWN_SEAT",
                    "$.receipts[$idx].producer_seat",
                    "Receipt '${receipt.id}' references unregistered producer_seat '${receipt.producerSeat}'",
                )
            }
            if (receipt.id !in receiptOwners) {
                issues += ValidationIssue(
                    "ORPHAN_RECEIPT",
                    "$.receipts[$idx].id",
                    "Receipt '${receipt.id}' is not referenced by any node",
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

        // 6. Artifact producer, completeness (exactly 1 per producing node), and receipt integrity
        val artifactsByProducer = mutableMapOf<String, MutableList<BoardArtifact>>()
        graph.artifacts.forEachIndexed { idx, artifact ->
            if (artifact.type == ArtifactType.NONE) {
                issues += ValidationIssue(
                    "ARTIFACT_CONTRACT_MISMATCH",
                    "$.artifacts[$idx].type",
                    "Artifact '${artifact.id}' cannot have type NONE",
                )
            }
            val producer = nodesById[artifact.producerNodeId]
            if (producer == null) {
                issues += ValidationIssue(
                    "DANGLING_ARTIFACT_PRODUCER",
                    "$.artifacts[$idx].producer_node_id",
                    "Artifact '${artifact.id}' references missing producer node '${artifact.producerNodeId}'",
                )
            } else {
                artifactsByProducer.getOrPut(producer.id) { mutableListOf() }.add(artifact)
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

        nodesById.values.forEachIndexed { idx, node ->
            if (node.artifactOut != ArtifactType.NONE) {
                val produced = artifactsByProducer[node.id].orEmpty()
                if (produced.isEmpty()) {
                    issues += ValidationIssue(
                        "MISSING_ARTIFACT",
                        "$.artifacts",
                        "Producing node '${node.id}' (${node.artifactOut}) has no matching entry in artifacts",
                    )
                } else if (produced.size > 1) {
                    issues += ValidationIssue(
                        "DUPLICATE_ARTIFACT_FOR_PRODUCER",
                        "$.artifacts",
                        "Producing node '${node.id}' must produce exactly 1 artifact, found ${produced.size}",
                    )
                }
            }
        }

        // 7. Graph shape rule (multiple START always rejected; full journey checks optional)
        val startNodes = nodesById.values.filter { it.type == NodeType.START }
        if (startNodes.size > 1) {
            issues += ValidationIssue(
                "MULTIPLE_START_NODES",
                "$.nodes",
                "Graph must contain at most 1 START node, found ${startNodes.size}",
            )
        }
        if (requireFullJourney) {
            if (startNodes.isEmpty()) {
                issues += ValidationIssue(
                    "MISSING_START_NODE",
                    "$.nodes",
                    "Full journey graph must contain exactly 1 START node",
                )
            }
            val terminalNodes = nodesById.values.filter { it.type == NodeType.TERMINAL }
            if (terminalNodes.isEmpty()) {
                issues += ValidationIssue(
                    "MISSING_TERMINAL_NODE",
                    "$.nodes",
                    "Full journey graph must contain at least 1 TERMINAL node",
                )
            }
            if (startNodes.size == 1) {
                val adjacency = nodesById.keys.associateWith { mutableListOf<String>() }
                graph.edges.forEach { edge ->
                    if (edge.from in nodesById && edge.to in nodesById) {
                        adjacency.getValue(edge.from).add(edge.to)
                    }
                }
                val visited = mutableSetOf<String>()
                val queue = ArrayDeque(listOf(startNodes.first().id))
                visited += startNodes.first().id
                while (queue.isNotEmpty()) {
                    val current = queue.removeFirst()
                    for (next in adjacency.getValue(current)) {
                        if (visited.add(next)) queue.addLast(next)
                    }
                }
                val unreachable = (nodesById.keys - visited).sorted()
                if (unreachable.isNotEmpty()) {
                    issues += ValidationIssue(
                        "UNREACHABLE_NODE",
                        "$.nodes",
                        "Unreachable nodes from START '${startNodes.first().id}': ${unreachable.joinToString(", ")}",
                    )
                }
            }
        }

        // 8. Board-shaped cycle rule: removing declared loop edges must yield a DAG
        detectUndeclaredCycle(nodesById.keys, graph.edges, issues)
    }

    /**
     * Checks whether the non-loop subgraph contains any directed cycle using Kahn's topological sort.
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

    /**
     * Scans raw JSON text for duplicate keys at any object nesting depth before
     * `kotlinx.serialization` discards earlier values.
     */
    private fun findDuplicateObjectKeys(raw: String): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()
        val frames = ArrayDeque<MutableSet<String>>()
        val expectKey = ArrayDeque<Boolean>()
        val inObject = ArrayDeque<Boolean>()
        val pathStack = ArrayDeque<String>()
        var i = 0
        val n = raw.length

        while (i < n) {
            when (val ch = raw[i]) {
                ' ', '\t', '\r', '\n' -> i++
                '{' -> {
                    if (inObject.size >= MAX_NESTING_DEPTH) {
                        return listOf(nestingDepthIssue())
                    }
                    frames.addLast(mutableSetOf())
                    expectKey.addLast(true)
                    inObject.addLast(true)
                    pathStack.addLast(if (pathStack.isEmpty()) "$" else pathStack.last())
                    i++
                }
                '[' -> {
                    if (inObject.size >= MAX_NESTING_DEPTH) {
                        return listOf(nestingDepthIssue())
                    }
                    inObject.addLast(false)
                    i++
                }
                '}' -> {
                    if (inObject.isNotEmpty() && inObject.last()) {
                        inObject.removeLast()
                        frames.removeLast()
                        expectKey.removeLast()
                        pathStack.removeLast()
                    }
                    i++
                }
                ']' -> {
                    if (inObject.isNotEmpty() && !inObject.last()) {
                        inObject.removeLast()
                    }
                    i++
                }
                ',' -> {
                    if (inObject.isNotEmpty() && inObject.last() && expectKey.isNotEmpty()) {
                        expectKey[expectKey.lastIndex] = true
                    }
                    i++
                }
                ':' -> {
                    if (inObject.isNotEmpty() && inObject.last() && expectKey.isNotEmpty()) {
                        expectKey[expectKey.lastIndex] = false
                    }
                    i++
                }
                '"' -> {
                    val (parsed, nextIdx) = readJsonString(raw, i) ?: break
                    if (inObject.isNotEmpty() && inObject.last() && expectKey.isNotEmpty() && expectKey.last()) {
                        val seen = frames.last()
                        val fullPath = "${pathStack.last()}.$parsed"
                        if (!seen.add(parsed)) {
                            issues += ValidationIssue(
                                "DUPLICATE_JSON_KEY",
                                fullPath,
                                "Duplicate JSON key '$parsed' is forbidden at '$fullPath'",
                            )
                        }
                    }
                    i = nextIdx
                }
                else -> i++
            }
        }
        return issues
    }

    private fun nestingDepthIssue(): ValidationIssue = ValidationIssue(
        "NESTING_DEPTH_EXCEEDED",
        "$",
        "JSON nesting depth exceeds maximum allowed $MAX_NESTING_DEPTH",
    )

    private fun readJsonString(raw: String, start: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var i = start + 1
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\') {
                if (i + 1 >= raw.length) return null
                when (val esc = raw[i + 1]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 5 >= raw.length) return null
                        val hex = raw.substring(i + 2, i + 6)
                        val code = hex.toIntOrNull(16) ?: return null
                        sb.append(code.toChar())
                        i += 4
                    }
                    else -> sb.append(esc)
                }
                i += 2
            } else if (ch == '"') {
                return sb.toString() to (i + 1)
            } else {
                sb.append(ch)
                i++
            }
        }
        return null
    }

    private fun isValidIso8601Timestamp(value: String): Boolean {
        if (value.length < BoardArtifactContract.RECORDED_AT_ISO_MIN_LEN ||
            value.length > BoardArtifactContract.RECORDED_AT_ISO_MAX_LEN
        ) {
            return false
        }
        val match = iso8601Regex.matchEntire(value) ?: return false
        val year = match.groupValues[1].toInt()
        val month = match.groupValues[2].toInt()
        val day = match.groupValues[3].toInt()
        val hour = match.groupValues[4].toInt()
        val minute = match.groupValues[5].toInt()
        val second = match.groupValues[6].toInt()
        val tz = match.groupValues[7]

        if (month !in 1..12) return false
        val isLeap = (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)
        val maxDay = when (month) {
            1, 3, 5, 7, 8, 10, 12 -> 31
            4, 6, 9, 11 -> 30
            2 -> if (isLeap) 29 else 28
            else -> return false
        }
        if (day !in 1..maxDay) return false
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return false
        if (tz != "Z") {
            val tzHour = match.groupValues[8].toInt()
            val tzMinute = match.groupValues[9].toInt()
            if (tzHour !in 0..23 || tzMinute !in 0..59) return false
        }
        return true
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
            val role = requireBoundedString(entryObj, "role", 1, BoardArtifactContract.SEAT_ROLE_MAX_LEN, "$path.role", issues)
            val label = requireBoundedString(entryObj, "label", 1, BoardArtifactContract.SEAT_LABEL_MAX_LEN, "$path.label", issues)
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
        val maxNodes = requireIntRange(
            obj,
            "max_nodes",
            BoardArtifactContract.MIN_NODES,
            BoardArtifactContract.MAX_NODES_CEILING,
            "$.budget.max_nodes",
            issues,
        )
        val maxEdges = requireIntRange(
            obj,
            "max_edges",
            BoardArtifactContract.MIN_EDGES,
            BoardArtifactContract.MAX_EDGES_CEILING,
            "$.budget.max_edges",
            issues,
        )
        val maxTotalIterations = requireIntRange(
            obj,
            "max_total_iterations",
            BoardArtifactContract.MIN_TOTAL_ITERATIONS,
            BoardArtifactContract.MAX_TOTAL_ITERATIONS_CEILING,
            "$.budget.max_total_iterations",
            issues,
        )
        val maxWallTimeMs = requireLongRange(
            obj,
            "max_wall_time_ms",
            BoardArtifactContract.MIN_WALL_TIME_MS,
            BoardArtifactContract.MAX_WALL_TIME_MS_CEILING,
            "$.budget.max_wall_time_ms",
            issues,
        )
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
        val label = requireBoundedString(obj, "label", 1, BoardArtifactContract.LOOP_LABEL_MAX_LEN, "$path.label", issues)
        val maxIterations = requireIntRange(
            obj,
            "max_iterations",
            1,
            BoardArtifactContract.MAX_TOTAL_ITERATIONS_CEILING,
            "$path.max_iterations",
            issues,
        )
        val termination = requireBoundedString(
            obj,
            "termination_condition",
            1,
            BoardArtifactContract.LOOP_TERMINATION_MAX_LEN,
            "$path.termination_condition",
            issues,
        )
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
            val recordedAtIso = requireString(obj, "recorded_at_iso", "$path.recorded_at_iso", issues)
            val timestampOk = if (recordedAtIso != null && !isValidIso8601Timestamp(recordedAtIso)) {
                issues += ValidationIssue(
                    "INVALID_TIMESTAMP",
                    "$path.recorded_at_iso",
                    "Field 'recorded_at_iso' value '$recordedAtIso' must be a valid ISO-8601 timestamp (YYYY-MM-DDTHH:MM:SSZ or ±HH:MM)",
                )
                false
            } else {
                recordedAtIso != null
            }
            if (id != null && producerSeat != null && sha256 != null && recordedAtIso != null && timestampOk) {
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

    private fun requireBoundedString(
        obj: JsonObject,
        key: String,
        minLen: Int,
        maxLen: Int,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): String? {
        val value = requireString(obj, key, path, issues) ?: return null
        if (value.isBlank() || value.length < minLen) {
            issues += ValidationIssue("EMPTY_STRING", path, "Field '$key' must be non-blank (minLength=$minLen)")
            return null
        }
        if (value.length > maxLen) {
            issues += ValidationIssue(
                "STRING_TOO_LONG",
                path,
                "Field '$key' length ${value.length} exceeds maxLength=$maxLen",
            )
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

    private fun requireIntRange(
        obj: JsonObject,
        key: String,
        min: Int,
        max: Int,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): Int? {
        val prim = obj[key] as? JsonPrimitive
        val value = prim?.takeIf { !it.isString }?.intOrNull
        if (value == null) {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Field '$key' must be an integer")
            return null
        }
        if (value < min || value > max) {
            issues += ValidationIssue("OUT_OF_RANGE", path, "Field '$key' must be in $min..$max, got $value")
            return null
        }
        return value
    }

    private fun requireLongRange(
        obj: JsonObject,
        key: String,
        min: Long,
        max: Long,
        path: String,
        issues: MutableList<ValidationIssue>,
    ): Long? {
        val prim = obj[key] as? JsonPrimitive
        val value = prim?.takeIf { !it.isString }?.longOrNull
        if (value == null) {
            issues += ValidationIssue("MISSING_OR_INVALID_FIELD", path, "Field '$key' must be an integer")
            return null
        }
        if (value < min || value > max) {
            issues += ValidationIssue("OUT_OF_RANGE", path, "Field '$key' must be in $min..$max, got $value")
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

    /**
     * Validates a Board DSL v1.2 graph specification (`nodes:`, `edges:`, `loops:`, `governance_loops:`)
     * using the pure-Kotlin algorithmic C-validator.
     */
    fun validateDsl(
        source: String,
        maxDepthCeiling: Int = BoardDslValidator.MAX_DEPTH_CEILING,
    ): DslValidationResult = BoardDslValidator.validateSource(source, maxDepthCeiling)
}
