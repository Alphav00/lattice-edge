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
