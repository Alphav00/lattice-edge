package dev.lattice.edge.ime

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val TONE_ADJUSTMENT_SCHEMA_VERSION = "chi91.tone_adjustment.v1"

@Serializable
enum class TargetRegister {
    @SerialName("casual") CASUAL,
    @SerialName("neutral") NEUTRAL,
    @SerialName("formal") FORMAL,
    @SerialName("warm") WARM,
    @SerialName("direct") DIRECT,
    // Keep one register per Tone, in the same order, so structured JSON never contradicts the selected tone.
    @SerialName("professional") PROFESSIONAL,
    @SerialName("confident") CONFIDENT,
    @SerialName("empathetic") EMPATHETIC,
    @SerialName("playful") PLAYFUL,
    @SerialName("persuasive") PERSUASIVE;

    companion object {
        fun fromTone(tone: Tone): TargetRegister = when (tone) {
            Tone.CASUAL -> CASUAL
            Tone.NEUTRAL -> NEUTRAL
            Tone.FORMAL -> FORMAL
            Tone.WARM -> WARM
            Tone.DIRECT -> DIRECT
            Tone.PROFESSIONAL -> PROFESSIONAL
            Tone.CONFIDENT -> CONFIDENT
            Tone.EMPATHETIC -> EMPATHETIC
            Tone.PLAYFUL -> PLAYFUL
            Tone.PERSUASIVE -> PERSUASIVE
        }
    }
}

/**
 * Mirrors Pydantic v2 model `ToneAdjustmentOutput` (`schema_version` pinned to [TONE_ADJUSTMENT_SCHEMA_VERSION]).
 */
@Serializable
data class ToneAdjustmentPayload(
    val tone: String,
    @SerialName("target_register") val targetRegister: TargetRegister,
    @SerialName("rewritten_text") val rewrittenText: String,
    @SerialName("schema_version") val schemaVersion: String = TONE_ADJUSTMENT_SCHEMA_VERSION,
    val constraints: List<String> = emptyList(),
) {
    init {
        require(tone.isNotBlank()) { "tone must not be blank" }
        require(rewrittenText.isNotBlank()) { "rewritten_text must not be blank" }
        require(schemaVersion == TONE_ADJUSTMENT_SCHEMA_VERSION) {
            "unsupported schema_version: $schemaVersion"
        }
    }
}

object ToneAdjustmentSchema {
    val strictJson: Json = Json {
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = false
        ignoreUnknownKeys = false
        isLenient = false
    }

    /** Google AI Studio `response_schema` object (OpenAPI 3.0 / Gemini structured outputs). */
    val aiStudioResponseSchema: JsonObject = buildJsonObject {
        put("type", "OBJECT")
        put("required", buildJsonArray {
            add(JsonPrimitive("tone"))
            add(JsonPrimitive("target_register"))
            add(JsonPrimitive("rewritten_text"))
            add(JsonPrimitive("schema_version"))
            add(JsonPrimitive("constraints"))
        })
        put("propertyOrdering", buildJsonArray {
            add(JsonPrimitive("tone"))
            add(JsonPrimitive("target_register"))
            add(JsonPrimitive("rewritten_text"))
            add(JsonPrimitive("schema_version"))
            add(JsonPrimitive("constraints"))
        })
        put("properties", buildJsonObject {
            put("tone", buildJsonObject {
                put("type", "STRING")
                put("description", "Selected tone label (${Tone.entries.joinToString(", ") { it.name }}).")
            })
            put("target_register", buildJsonObject {
                put("type", "STRING")
                put("enum", buildJsonArray {
                    TargetRegister.entries.forEach { add(JsonPrimitive(it.name.lowercase())) }
                })
            })
            put("rewritten_text", buildJsonObject {
                put("type", "STRING")
                put("description", "Tone-adjusted replacement text with no surrounding prose or fences.")
            })
            put("schema_version", buildJsonObject {
                put("type", "STRING")
                put("enum", buildJsonArray { add(JsonPrimitive(TONE_ADJUSTMENT_SCHEMA_VERSION)) })
            })
            put("constraints", buildJsonObject {
                put("type", "ARRAY")
                put("items", buildJsonObject { put("type", "STRING") })
                put("description", "Active length, language, scope, or macro constraints applied.")
            })
        })
    }

    fun encode(payload: ToneAdjustmentPayload): String =
        strictJson.encodeToString(ToneAdjustmentPayload.serializer(), payload)

    fun decode(rawJson: String): ToneAdjustmentPayload {
        val trimmed = rawJson.trim()
        require(!trimmed.startsWith("```")) { "Markdown fences are forbidden in structured JSON output" }
        val element: JsonElement = strictJson.parseToJsonElement(trimmed)
        require(element is JsonObject) { "Top-level JSON value must be an object" }
        val allowedKeys = setOf("tone", "target_register", "rewritten_text", "schema_version", "constraints")
        val unknownKeys = element.keys - allowedKeys
        require(unknownKeys.isEmpty()) { "Unexpected JSON keys: $unknownKeys" }
        return strictJson.decodeFromJsonElement(ToneAdjustmentPayload.serializer(), element)
    }
}
