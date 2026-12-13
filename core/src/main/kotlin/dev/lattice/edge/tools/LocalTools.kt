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

    val specs: List<ToolSpec> = listOf(
        ToolSpec(GET_TIME, "Get the current local date, time and time zone of the phone."),
        ToolSpec(BATTERY_STATUS, "Get the phone battery level in percent and whether it is charging."),
        ToolSpec(
            SET_TIMER,
            "Start a countdown timer in the phone's clock app. Needs user confirmation.",
            listOf(
                ToolParamSpec("seconds", ParamType.INTEGER, "Timer length in seconds (1-86400)."),
                ToolParamSpec("label", ParamType.STRING, "Short label for the timer.", required = false),
            ),
            sideEffect = true,
        ),
        ToolSpec(
            OPEN_URL,
            "Open an http(s) URL in the phone's browser. Needs user confirmation.",
            listOf(ToolParamSpec("url", ParamType.STRING, "Absolute http or https URL.")),
            sideEffect = true,
        ),
        ToolSpec(
            REMEMBER,
            "Save a short note to the on-device memory. Needs user confirmation.",
            listOf(ToolParamSpec("note", ParamType.STRING, "The note to save.")),
            sideEffect = true,
        ),
        ToolSpec(
            RECALL,
            "Search the on-device memory notes and return the best matches.",
            listOf(ToolParamSpec("query", ParamType.STRING, "Words to search for.")),
        ),
        // Wording follows the MediaPipe Decision Maker best practices for EmbeddingGemma: rich option
        // descriptions, one affirmative proposition per yes or no check, key facts first.
        ToolSpec(
            DECIDE,
            "Ask the on-device decision model to pick the best option or check one condition. " +
                "It reads the situation and returns a pick with probabilities and a confidence; it does not write text. " +
                "Give options or a question, not both.",
            listOf(
                ToolParamSpec("situation", ParamType.STRING, "The facts the decision depends on, most important first, in plain words."),
                ToolParamSpec(
                    "options", ParamType.STRING,
                    "2 to 12 choices, one per line as key: description. Describe each in a self-contained phrase with concrete keywords, " +
                        "for example 'quit: leave the job now, resign, hand in notice'. Never just 'option 1'.",
                    required = false,
                ),
                ToolParamSpec(
                    "question", ParamType.STRING,
                    "A yes or no check about the situation as one affirmative statement, for example 'The customer wants a refund'. " +
                        "No negatives and no 'unless'; ask separate questions for exceptions.",
                    required = false,
                ),
            ),
        ),
        ToolSpec(
            FRAME,
            "Keep the user's open decision for later turns. Use open to record the goal, the limits and the options. " +
                "Use close when the user says what they chose, so the outcome is kept. Use cloud only when the user " +
                "agrees or refuses that the decision may go to a cloud model. The frame stays on the phone until then. Needs user confirmation.",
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
        ),
    )

    fun spec(name: String): ToolSpec? = specs.firstOrNull { it.name == name }
}

/** The `function` object of [toOpenAiTool] as a JSON string: the OpenAPI-style tool description LiteRT-LM reads. */
fun ToolSpec.toOpenApiFunctionJson(): String = toOpenAiTool().getValue("function").toString()

/** OpenAI Chat Completions `tools[]` entry for this spec. */
fun ToolSpec.toOpenAiTool(): JsonObject = buildJsonObject {
    put("type", "function")
    putJsonObject("function") {
        put("name", name)
        put("description", description)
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
