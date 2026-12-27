package dev.lattice.edge.board

import java.security.MessageDigest

/**
 * Pure-Kotlin AST, parser, and algorithmic C-validator for Board DSL v1.2 graphs.
 *
 * Mirrors `tools/board-dsl/notation.py` strictly:
 * - Parses `nodes:`, `edges:`, `loops:`, and optional `governance_loops:`.
 * - Enforces every endpoint in `edges:` and `loops:` exists in `nodes:`.
 * - Detects directed cycles, orphan nodes, missing `H->I [green]` and `C->D/E [valid only]` guards.
 * - Enforces `maxDepth <= 32` and `disjoint_files` algorithmically.
 * - Computes full 64-hex SHA-256 digests with zero truncation.
 */
data class DslNode(
    val id: String,
    val label: String,
    val seat: String,
    val files: List<String> = emptyList(),
    val status: String = "PENDING",
)

data class DslEdge(
    val src: String,
    val dst: String,
    val label: String = "",
)

data class DslLoop(
    val src: String,
    val dst: String,
    val maxIterations: Int = 1,
    val whenCondition: String = "",
)

data class BoardDslGraph(
    val nodes: List<DslNode> = emptyList(),
    val edges: List<DslEdge> = emptyList(),
    val loops: List<DslLoop> = emptyList(),
    val governanceLoops: List<DslLoop> = emptyList(),
)

data class DslIssue(
    val code: String,
    val message: String,
)

data class DslValidationResult(
    val valid: Boolean,
    val maxDepth: Int,
    val sha256: String,
    val graph: BoardDslGraph,
    val issues: List<DslIssue>,
)

object BoardDslParser {
    private val LABEL_REGEX = Regex("\\[([^\\]]+)\\]")

    fun sha256Hex(source: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0f])
        }
        return sb.toString()
    }

    private const val HEX_CHARS = "0123456789abcdef"

    fun parse(source: String): BoardDslGraph {
        val nodes = mutableListOf<DslNode>()
        val edges = mutableListOf<DslEdge>()
        val loops = mutableListOf<DslLoop>()
        val governanceLoops = mutableListOf<DslLoop>()
        var section = ""

        for (rawLine in source.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            when (line) {
                "nodes:", "edges:", "loops:", "governance_loops:" -> {
                    section = line.removeSuffix(":")
                    continue
                }
            }
            when (section) {
                "nodes" -> {
                    val parts = line.split("|").map { it.trim() }
                    val nodeId = parts.getOrNull(0).orEmpty()
                    if (nodeId.isEmpty()) continue
                    val label = parts.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: nodeId
                    val seat = parts.getOrNull(2)?.takeIf { it.isNotEmpty() } ?: "S1_BUILDER"
                    val files = mutableListOf<String>()
                    var status = "PENDING"
                    for (part in parts.drop(3)) {
                        when {
                            part.startsWith("files=") -> {
                                val value = part.removePrefix("files=").trim()
                                if (value.isNotEmpty() && !value.equals("none", ignoreCase = true)) {
                                    value.split(",")
                                        .map { it.trim() }
                                        .filter { it.isNotEmpty() }
                                        .forEach(files::add)
                                }
                            }
                            part.startsWith("status=") -> {
                                status = part.removePrefix("status=").trim()
                            }
                        }
                    }
                    nodes += DslNode(nodeId, label, seat, files, status)
                }
                "edges" -> {
                    val labelMatch = LABEL_REGEX.find(line)
                    val label = labelMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
                    val edgePart = LABEL_REGEX.replace(line, "").trim()
                    val arrowIdx = edgePart.indexOf("->")
                    if (arrowIdx > 0) {
                        val src = edgePart.substring(0, arrowIdx).trim()
                        val dst = edgePart.substring(arrowIdx + 2).trim()
                        edges += DslEdge(src, dst, label)
                    }
                }
                "loops", "governance_loops" -> {
                    val parts = line.split("|").map { it.trim() }
                    val arrow = parts.getOrNull(0).orEmpty()
                    val arrowIdx = arrow.indexOf("->")
                    if (arrowIdx <= 0) continue
                    val src = arrow.substring(0, arrowIdx).trim()
                    val dst = arrow.substring(arrowIdx + 2).trim()
                    var maxIter = 1
                    var whenCond = ""
                    for (part in parts.drop(1)) {
                        when {
                            part.startsWith("max=") -> {
                                maxIter = part.removePrefix("max=").trim().toIntOrNull() ?: 0
                            }
                            part.startsWith("when=") -> {
                                whenCond = part.removePrefix("when=").trim()
                            }
                        }
                    }
                    val loop = DslLoop(src, dst, maxIter, whenCond)
                    if (section == "loops") loops += loop else governanceLoops += loop
                }
            }
        }
        return BoardDslGraph(nodes, edges, loops, governanceLoops)
    }
}

object BoardDslValidator {
    const val MAX_DEPTH_CEILING: Int = 32

    fun validateSource(
        source: String,
        maxDepthCeiling: Int = MAX_DEPTH_CEILING,
    ): DslValidationResult {
        val graph = BoardDslParser.parse(source)
        val digest = BoardDslParser.sha256Hex(source)
        return validate(graph, maxDepthCeiling, digest)
    }

    fun validate(
        graph: BoardDslGraph,
        maxDepthCeiling: Int = MAX_DEPTH_CEILING,
        sha256: String = "",
    ): DslValidationResult {
        val issues = mutableListOf<DslIssue>()
        val nodeIds = graph.nodes.mapTo(LinkedHashSet()) { it.id }

        for (edge in graph.edges) {
            if (edge.src !in nodeIds) {
                issues += DslIssue("UNDEFINED_EDGE_ENDPOINT", "edge src '${edge.src}' not defined in nodes:")
            }
            if (edge.dst !in nodeIds) {
                issues += DslIssue("UNDEFINED_EDGE_ENDPOINT", "edge dst '${edge.dst}' not defined in nodes:")
            }
            if (edge.src == "H" && edge.dst == "I" && !edge.label.equals("green", ignoreCase = true)) {
                issues += DslIssue("MISSING_GREEN_GATE", "edge H -> I must carry [green]")
            }
            if (edge.src == "C" && (edge.dst == "D" || edge.dst == "E") && !edge.label.equals("valid only", ignoreCase = true)) {
                issues += DslIssue("MISSING_VALID_ONLY_GUARD", "edge C -> ${edge.dst} must carry [valid only]")
            }
        }

        for (loop in graph.loops) {
            if (loop.src !in nodeIds) {
                issues += DslIssue("UNDEFINED_LOOP_ENDPOINT", "loop src '${loop.src}' not defined in nodes:")
            }
            if (loop.dst !in nodeIds) {
                issues += DslIssue("UNDEFINED_LOOP_ENDPOINT", "loop dst '${loop.dst}' not defined in nodes:")
            }
            if (loop.maxIterations <= 0) {
                issues += DslIssue("INVALID_LOOP_MAX", "loop ${loop.src} -> ${loop.dst} max must be > 0")
            }
        }

        if (nodeIds.size > 1) {
            val connected = mutableSetOf<String>()
            for (edge in graph.edges) {
                connected += edge.src
                connected += edge.dst
            }
            for (nid in nodeIds.sorted()) {
                if (nid !in connected) {
                    issues += DslIssue("ORPHAN_NODE", "node '$nid' has no incident edges")
                }
            }
        }

        for (nid in findCycleStarts(nodeIds, graph.edges)) {
            issues += DslIssue("CYCLE_DETECTED", "cycle reachable from '$nid'")
        }

        val fileOwners = LinkedHashMap<String, String>()
        for (node in graph.nodes) {
            for (path in node.files) {
                val existing = fileOwners[path]
                if (existing != null && existing != node.id) {
                    issues += DslIssue(
                        "DISJOINT_FILES_VIOLATION",
                        "file '$path' claimed by both '$existing' and '${node.id}'",
                    )
                } else {
                    fileOwners[path] = node.id
                }
            }
        }

        val maxDepth = computeMaxDepth(nodeIds, graph.edges, graph.loops)
        if (maxDepth > maxDepthCeiling) {
            issues += DslIssue(
                "MAX_DEPTH_EXCEEDED",
                "computed maxDepth=$maxDepth exceeds ceiling $maxDepthCeiling",
            )
        }

        return DslValidationResult(
            valid = issues.isEmpty(),
            maxDepth = maxDepth,
            sha256 = sha256,
            graph = graph,
            issues = issues,
        )
    }

    private fun findCycleStarts(nodeIds: Set<String>, edges: List<DslEdge>): List<String> {
        val adj = nodeIds.associateWith { mutableListOf<String>() }
        for (edge in edges) {
            adj[edge.src]?.add(edge.dst)
        }
        val color = HashMap<String, Int>()

        fun dfs(u: String): Boolean {
            color[u] = 1
            for (v in adj[u].orEmpty()) {
                val c = color[v] ?: 0
                if (c == 1) return true
                if (c == 0 && v in adj && dfs(v)) return true
            }
            color[u] = 2
            return false
        }

        val found = mutableListOf<String>()
        for (nid in nodeIds.sorted()) {
            if ((color[nid] ?: 0) == 0 && dfs(nid)) {
                found += nid
            }
        }
        return found
    }

    private fun computeMaxDepth(
        nodeIds: Set<String>,
        edges: List<DslEdge>,
        loops: List<DslLoop>,
    ): Int {
        val adj = nodeIds.associateWith { mutableListOf<String>() }
        for (edge in edges) {
            if (edge.src in adj && edge.dst in nodeIds) {
                adj[edge.src]?.add(edge.dst)
            }
        }
        val memo = HashMap<String, Int>()
        val visiting = HashSet<String>()

        fun longest(u: String): Int {
            memo[u]?.let { return it }
            if (!visiting.add(u)) return 0
            var best = 1
            for (v in adj[u].orEmpty()) {
                val candidate = 1 + longest(v)
                if (candidate > best) best = candidate
            }
            visiting.remove(u)
            memo[u] = best
            return best
        }

        val dagDepth = nodeIds.maxOfOrNull { longest(it) } ?: 0
        val loopDepth = loops.sumOf { it.maxIterations.coerceAtLeast(0) }
        return dagDepth + loopDepth
    }
}
