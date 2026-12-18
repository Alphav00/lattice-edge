package dev.lattice.edge.runner

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Why a graph cannot load or run. [code] is stable for tests; [message] is plain words for Chi. */
data class GraphProblem(val code: ProblemCode, val message: String)

enum class ProblemCode {
    NOT_JSON,
    WRONG_FORMAT,
    MISSING_FIELD,
    BAD_VALUE,
    UNKNOWN_KIND,
    MISSING_LIMIT,
    DUPLICATE_NODE,
    DANGLING_EDGE,
    CYCLE,
    BRANCH_EDGE_UNLABELLED,
    EDGE_LABEL_NOT_ON_BRANCH,
    DUPLICATE_BRANCH_LABEL,
    NO_INPUT,
    NO_SINK,
    UNREACHABLE,
    DEAD_END,
    FAN_OUT,
    NODE_LIMIT_LOOSER,
    LOOP_UNBUDGETED,
    DROP_OFF_NOT_SINK,
    SINK_HAS_OUTPUT,
    FAT_TAIL_UNGUARDED,
    CUSTOM_UNNAMED,
    SUBGRAPH_UNPINNED,
    BAD_SEAT,
    TRANSMIT_NO_SEAT,
    MISSING_CAPABILITY,
    TOO_MANY_NODES,
}

/** The result of a load: a graph, or the full list of problems found. Never both empty. */
data class LoadResult(val graph: RunnerGraph?, val problems: List<GraphProblem>)

/**
 * Reads a graph file. It reports every problem it finds rather than stopping at the first, so one
 * fix round can clear them all. It never fills a missing value with a default limit.
 */
object GraphLoader {
    private val json = Json { isLenient = false }

    fun load(text: String): LoadResult {
        val root = try {
            json.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            return fail(ProblemCode.NOT_JSON, "The file is not valid JSON: ${e.message?.lineSequence()?.firstOrNull()}")
        }
        if (root !is JsonObject) return fail(ProblemCode.NOT_JSON, "The file must hold one JSON object.")
        val problems = mutableListOf<GraphProblem>()

        val format = root.string("format")
        if (format != GRAPH_FORMAT) {
            problems += GraphProblem(ProblemCode.WRONG_FORMAT, "\"format\" must be \"$GRAPH_FORMAT\", found ${format ?: "nothing"}.")
        }
        val id = root.requireString("id", problems)
        val version = root.long("version")?.toInt()
            ?: null.also { problems += missing("version") }
        val title = root.requireString("title", problems)
        val ownerGoal = root.requireString("owner_goal", problems)
        val limits = readLimits(root["limits"], problems)
        val nodes = readNodes(root["nodes"], problems)
        val edges = readEdges(root["edges"], problems)

        if (problems.isNotEmpty() || id == null || version == null || title == null || ownerGoal == null || limits == null) {
            return LoadResult(null, problems)
        }
        return LoadResult(RunnerGraph(id, version, title, ownerGoal, limits, nodes, edges, LogRecord.sha256(canonicalJson(root))), emptyList())
    }

    /** One fixed text for a JSON value: object keys sorted, no spaces, strings JSON-escaped. Key order and spacing never change the pin. */
    fun canonicalJson(e: JsonElement): String = when (e) {
        is JsonObject -> e.keys.sorted().joinToString(",", "{", "}") { JsonPrimitive(it).toString() + ":" + canonicalJson(e.getValue(it)) }
        is JsonArray -> e.joinToString(",", "[", "]") { canonicalJson(it) }
        else -> e.toString()
    }

    private fun readLimits(element: JsonElement?, problems: MutableList<GraphProblem>): RunLimits? {
        if (element !is JsonObject) {
            problems += GraphProblem(ProblemCode.MISSING_LIMIT, "\"limits\" is missing. Every graph sets all of: ${RunLimits.FIELDS.joinToString()}.")
            return null
        }
        val absent = RunLimits.FIELDS.filter { element[it] == null || element[it] is JsonNull }
        absent.forEach { problems += GraphProblem(ProblemCode.MISSING_LIMIT, "Limit \"$it\" is missing. There is no unbounded run.") }
        if (absent.isNotEmpty()) return null
        val partial = readPartial(element, "graph", problems) ?: return null
        return RunLimits(
            maxRetries = partial.maxRetries!!,
            maxDepth = partial.maxDepth!!,
            maxFanOut = partial.maxFanOut!!,
            maxTokens = partial.maxTokens!!,
            maxCostUsd = partial.maxCostUsd!!,
            totalWallSeconds = partial.totalWallSeconds!!,
            maxNodeRuns = partial.maxNodeRuns!!,
        )
    }

    private fun readPartial(obj: JsonObject, where: String, problems: MutableList<GraphProblem>): PartialLimits? {
        var ok = true
        fun whole(name: String): Long? {
            val raw = obj[name] ?: return null
            val v = (raw as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            if (v == null || v < 0) {
                problems += GraphProblem(ProblemCode.BAD_VALUE, "Limit \"$name\" in $where must be a whole number, 0 or more.")
                ok = false
                return null
            }
            return v
        }
        fun money(name: String): Double? {
            val raw = obj[name] ?: return null
            val v = (raw as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
            if (v == null || !v.isFinite() || v < 0.0) {
                problems += GraphProblem(ProblemCode.BAD_VALUE, "Limit \"$name\" in $where must be a finite number, 0 or more.")
                ok = false
                return null
            }
            return v
        }
        val p = PartialLimits(
            maxRetries = whole("max_retries")?.toInt(),
            maxDepth = whole("max_depth")?.toInt(),
            maxFanOut = whole("max_fan_out")?.toInt(),
            maxTokens = whole("max_tokens"),
            maxCostUsd = money("max_cost_usd"),
            totalWallSeconds = whole("total_wall_seconds"),
            maxNodeRuns = whole("max_node_runs")?.toInt(),
        )
        return if (ok) p else null
    }

    private fun readNodes(element: JsonElement?, problems: MutableList<GraphProblem>): List<RunnerNode> {
        if (element !is JsonArray) {
            problems += missing("nodes")
            return emptyList()
        }
        return element.mapIndexedNotNull { index, item ->
            val obj = item as? JsonObject
            if (obj == null) {
                problems += GraphProblem(ProblemCode.BAD_VALUE, "Node #${index + 1} is not an object.")
                return@mapIndexedNotNull null
            }
            val nodeId = obj.string("id")
            val where = "node ${nodeId ?: "#${index + 1}"}"
            if (nodeId.isNullOrBlank()) problems += GraphProblem(ProblemCode.MISSING_FIELD, "Node #${index + 1} has no \"id\".")
            val kindWire = obj.string("kind")
            val kind = kindWire?.let { NodeKind.of(it) }
            if (kind == null) {
                problems += GraphProblem(
                    ProblemCode.UNKNOWN_KIND,
                    "The $where has kind ${kindWire?.let { "\"$it\"" } ?: "nothing"}; known kinds: ${NodeKind.entries.joinToString { it.wire }}.",
                )
            }
            val mode = obj.string("mode")?.let { m ->
                NodeMode.of(m) ?: null.also { problems += GraphProblem(ProblemCode.BAD_VALUE, "The $where has mode \"$m\"; use hold or transmit.") }
            } ?: NodeMode.HOLD
            val bypass = obj.string("bypass")?.let { b ->
                Bypass.of(b) ?: null.also { problems += GraphProblem(ProblemCode.BAD_VALUE, "The $where has bypass \"$b\"; use none, bypass or muted.") }
            } ?: Bypass.NONE
            val params = readParams(obj["params"], where, problems)
            val needs = (obj["needs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }?.toSet()
                ?: emptySet()
            val limits = (obj["limits"] as? JsonObject)?.let { readPartial(it, where, problems) } ?: PartialLimits()
            if (nodeId.isNullOrBlank() || kind == null) {
                null
            } else {
                RunnerNode(
                    id = nodeId,
                    kind = kind,
                    name = obj.string("name") ?: nodeId,
                    seat = obj.string("seat"),
                    mode = mode,
                    bypass = bypass,
                    vaultRef = obj.string("vault_ref"),
                    params = params,
                    needs = needs,
                    limits = limits,
                )
            }
        }
    }

    private fun readParams(element: JsonElement?, where: String, problems: MutableList<GraphProblem>): Map<String, String> {
        if (element == null || element is JsonNull) return emptyMap()
        if (element !is JsonObject) {
            problems += GraphProblem(ProblemCode.BAD_VALUE, "\"params\" in $where must be an object.")
            return emptyMap()
        }
        return element.mapNotNull { (key, value) ->
            val prim = value as? JsonPrimitive
            if (prim == null || prim is JsonNull) {
                problems += GraphProblem(ProblemCode.BAD_VALUE, "Param \"$key\" in $where must be a string, number or true/false.")
                null
            } else {
                key to (prim.booleanOrNull?.toString() ?: prim.content)
            }
        }.toMap()
    }

    private fun readEdges(element: JsonElement?, problems: MutableList<GraphProblem>): List<RunnerEdge> {
        if (element !is JsonArray) {
            problems += missing("edges")
            return emptyList()
        }
        return element.mapIndexedNotNull { index, item ->
            val obj = item as? JsonObject
            val from = obj?.string("from")
            val to = obj?.string("to")
            if (from == null || to == null) {
                problems += GraphProblem(ProblemCode.MISSING_FIELD, "Edge #${index + 1} needs both \"from\" and \"to\".")
                null
            } else {
                val typeWire = obj.string("type") ?: "flow"
                val type = EdgeType.of(typeWire)
                if (type == null) {
                    problems += GraphProblem(
                        ProblemCode.BAD_VALUE,
                        "Edge $from -> $to has type \"$typeWire\"; known: ${EdgeType.entries.joinToString { it.wire }}.",
                    )
                    return@mapIndexedNotNull null
                }
                val budget = (obj["budget"] as? JsonObject)?.let { b ->
                    EdgeBudget(
                        maxIterations = b.long("max_iterations")?.toInt(),
                        maxTokens = b.long("max_tokens"),
                        maxSeconds = b.long("max_seconds"),
                        noProgressDelta = (b["no_progress_delta"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() },
                    )
                }
                RunnerEdge(
                    from = from,
                    to = to,
                    type = type,
                    condition = obj.string("condition"),
                    budget = budget,
                    probability = (obj["probability"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() },
                    customName = obj.string("custom_name"),
                    customLoop = (obj["loop"] as? JsonPrimitive)?.booleanOrNull ?: false,
                )
            }
        }
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.long(name: String): Long? =
        (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    private fun JsonObject.requireString(name: String, problems: MutableList<GraphProblem>): String? =
        string(name)?.takeIf { it.isNotBlank() } ?: null.also { problems += missing(name) }

    private fun missing(name: String) = GraphProblem(ProblemCode.MISSING_FIELD, "\"$name\" is missing.")

    private fun fail(code: ProblemCode, message: String) = LoadResult(null, listOf(GraphProblem(code, message)))
}
