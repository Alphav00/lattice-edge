package dev.lattice.edge.tools

import dev.lattice.edge.model.ParamType
import dev.lattice.edge.model.ToolParamSpec
import dev.lattice.edge.model.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Longest one-line tool description shown to a model. */
const val TOOL_HINT_MAX_CHARS = 160

/** Longest example call shown to a model. */
const val TOOL_EXAMPLE_MAX_CHARS = 200

/** Suffix every write tool's hint line ends with; the write tools ask the user first. */
const val TOOL_ASKS_SUFFIX = " (asks the user first)"

/**
 * The single source of truth for the on-device tool set. Gemma and Open WebUI both see them as
 * OpenAI function schemas via [toOpenAiTool] (Gemma through `GemmaToolSet`, bound per call by
 * [ToolBinding]).
 */
object LocalTools {
    const val GET_TIME = "get_time"
    const val BATTERY_STATUS = "battery_status"
    const val SET_TIMER = "set_timer"
    const val OPEN_URL = "open_url"
    const val REMEMBER = "remember"
    const val RECALL = "recall"
    const val DECIDE = "decide"
    const val FRAME = "frame"
    const val RUNNER_STATUS = "runner_status"
    const val BOARD_SUMMARY = "board_summary"
    const val GRAPH_INSPECT = "graph_inspect"
    const val FETCH_URL = "fetch_url"
    const val WEB_SEARCH = "web_search"

    val specs: List<ToolSpec> = listOf(
        ToolSpec(GET_TIME, "Current local date and time.", example = "get_time {}"),
        ToolSpec(BATTERY_STATUS, "Battery level in percent and charging state.", example = "battery_status {}"),
        ToolSpec(
            SET_TIMER,
            "Start a countdown timer.",
            listOf(
                ToolParamSpec("seconds", ParamType.INTEGER, "Timer length in seconds (1-86400)."),
                ToolParamSpec("label", ParamType.STRING, "Short label for the timer.", required = false),
            ),
            sideEffect = true,
            example = "set_timer {\"seconds\":600,\"label\":\"pasta\"}",
        ),
        ToolSpec(
            OPEN_URL,
            "Open an http or https link in the browser.",
            listOf(ToolParamSpec("url", ParamType.STRING, "Absolute http or https URL.")),
            sideEffect = true,
            example = "open_url {\"url\":\"https://example.com\"}",
        ),
        ToolSpec(
            REMEMBER,
            "Save a short note to on-device memory.",
            listOf(ToolParamSpec("note", ParamType.STRING, "The note to save.")),
            sideEffect = true,
            example = "remember {\"note\":\"buy oat milk\"}",
        ),
        ToolSpec(
            RECALL,
            "Search the on-device memory notes.",
            listOf(ToolParamSpec("query", ParamType.STRING, "Words to search for.")),
            example = "recall {\"query\":\"oat milk\"}",
        ),
        // Wording follows the MediaPipe Decision Maker best practices for EmbeddingGemma: rich option
        // descriptions, one affirmative proposition per yes or no check, key facts first.
        ToolSpec(
            DECIDE,
            "Pick or check yes/no on EmbeddingGemma 2 740M CPU bi-encoder. Give options OR question, not both; Score is screen-only.",
            listOf(
                ToolParamSpec("situation", ParamType.STRING, "The facts the decision depends on, most important first, in plain words."),
                ToolParamSpec(
                    "options", ParamType.STRING,
                    "2 to 12 choices, one per line as key: description (or pass question instead, never both). Describe each in a self-contained phrase with concrete keywords, " +
                        "for example 'quit: leave the job now, resign, hand in notice'. Never just 'option 1'.",
                    required = false,
                ),
                ToolParamSpec(
                    "question", ParamType.STRING,
                    "A yes or no check about the situation as one affirmative statement (or pass options instead, never both), for example 'The customer wants a refund'. " +
                        "No negatives and no 'unless'; ask separate questions for exceptions. Non-generative bi-encoder scoring; ScoreQuestion is screen-only.",
                    required = false,
                ),
            ),
            example = "decide {\"situation\":\"It is raining.\",\"options\":\"umbrella: bring umbrella, stay dry\\ncancel: stay home, skip trip\"}",
        ),
        ToolSpec(
            RUNNER_STATUS,
            "Inspect Runner log status, record count, and head hash from FileCheckpointStore (read-only).",
            listOf(
                ToolParamSpec("thread_id", ParamType.STRING, "Runner thread id to inspect. Defaults to 'default'.", required = false),
            ),
            example = "runner_status {\"thread_id\":\"default\"}",
        ),
        ToolSpec(
            BOARD_SUMMARY,
            "Inspect Runner board tile counts, traces, and spend from FileCheckpointStore (read-only).",
            listOf(
                ToolParamSpec("thread_id", ParamType.STRING, "Runner thread id to summarize. Defaults to 'default'.", required = false),
            ),
            example = "board_summary {\"thread_id\":\"default\"}",
        ),
        ToolSpec(
            GRAPH_INSPECT,
            "Validate and inspect a Runner graph JSON (nodes, edges, limits, canonical sha256; read-only).",
            listOf(
                ToolParamSpec("graph_json", ParamType.STRING, "Bounded lattice-runner/graph@1 JSON document to validate and summarize.", required = false),
            ),
            example = "graph_inspect {\"graph_json\":\"{}\"}",
        ),
        ToolSpec(
            FRAME,
            "Keep the user's open decision on the phone: open, close, cloud or get.",
            listOf(
                ToolParamSpec("action", ParamType.STRING, "open, close, cloud or get."),
                ToolParamSpec("goal", ParamType.STRING, "One sentence: what the user is deciding. Needed for open.", required = false),
                ToolParamSpec("must", ParamType.STRING, "Hard limits, one per line. Optional for open.", required = false),
                ToolParamSpec("options", ParamType.STRING, "Choices, one per line as key: description. Optional for open.", required = false),
                ToolParamSpec("outcome", ParamType.STRING, "What the user chose or did. Needed for close.", required = false),
                ToolParamSpec("cloud_ok", ParamType.BOOLEAN, "True only when the user agrees that the decision may go to a cloud model.", required = false),
            ),
            // The frame writes (open, close, cloud) and its consent decides what may leave the phone:
            // the user confirms it in the app first, like every other side-effect tool.
            sideEffect = true,
            example = "frame {\"action\":\"open\",\"goal\":\"Choose a laptop\"}",
        ),
    )

    /**
     * S2: the built-in tools that use the network. Not in [specs]: the Router offers them only with the
     * off-device tools (never in Private mode or a turn that must stay on the phone), and the app checks
     * that again when one runs. Both ask the user first, so nothing leaves the phone without a tap.
     */
    val networkSpecs: List<ToolSpec> = listOf(
        ToolSpec(
            FETCH_URL,
            "Read one https web page on the phone and get its text, to answer from it.",
            listOf(ToolParamSpec("url", ParamType.STRING, "Absolute https URL of a public page.")),
            sideEffect = true,
            example = "fetch_url {\"url\":\"https://en.wikipedia.org/wiki/Pixel_10\"}",
        ),
        ToolSpec(
            WEB_SEARCH,
            "Search the web with the user's own search server and get titles, links and snippets.",
            listOf(ToolParamSpec("query", ParamType.STRING, "What to search for, in a few words.")),
            sideEffect = true,
            example = "web_search {\"query\":\"pixel 10 launch date\"}",
        ),
    )

    val NETWORK: Set<String> = networkSpecs.mapTo(LinkedHashSet()) { it.name }

    /**
     * Tools whose arguments leave the phone: the network tools, and open_url (the browser sends the address to
     * the site). Each call's arguments are checked for phone-only values before it runs (Chi 2026-12-19).
     */
    val OUTBOUND: Set<String> = NETWORK + OPEN_URL

    fun spec(name: String): ToolSpec? = specs.firstOrNull { it.name == name } ?: networkSpecs.firstOrNull { it.name == name }
}

/**
 * One-line tool description shown to the model: at most [TOOL_HINT_MAX_CHARS] characters. A
 * side-effect tool ends with [TOOL_ASKS_SUFFIX], trimmed to fit the limit.
 */
fun ToolSpec.hintLine(): String {
    val base = description.replace(WHITESPACE, " ").trim()
    if (!sideEffect) return base.take(TOOL_HINT_MAX_CHARS)
    val room = (TOOL_HINT_MAX_CHARS - TOOL_ASKS_SUFFIX.length).coerceAtLeast(1)
    return base.take(room).trimEnd() + TOOL_ASKS_SUFFIX
}

/**
 * The full hint shown to the model: [hintLine] plus exactly one example call when [ToolSpec.example]
 * is set, in the format `<name>: <one line>` and `Example: <example>`.
 */
fun ToolSpec.hintText(): String = buildString {
    append(name).append(": ").append(hintLine())
    example?.takeIf { it.isNotBlank() }?.let { append("\nExample: ").append(it.trim().take(TOOL_EXAMPLE_MAX_CHARS)) }
}

private val WHITESPACE = Regex("\\s+")

/** The `function` object of [toOpenAiTool] as a JSON string: the OpenAPI-style tool description LiteRT-LM reads. */
fun ToolSpec.toOpenApiFunctionJson(): String = toOpenAiTool().getValue("function").toString()

/** OpenAI Chat Completions `tools[]` entry for this spec. The description carries the hint and its one example. */
fun ToolSpec.toOpenAiTool(): JsonObject = buildJsonObject {
    put("type", "function")
    putJsonObject("function") {
        put("name", name)
        put("description", hintText())
        putJsonObject("parameters") {
            put("type", "object")
            putJsonObject("properties") {
                params.forEach { p ->
                    putJsonObject(p.name) {
                        put("type", p.type.jsonType)
                        put("description", p.description)
                    }
                }
            }
            put("required", JsonArray(params.filter { it.required }.map { JsonPrimitive(it.name) }))
        }
    }
}
