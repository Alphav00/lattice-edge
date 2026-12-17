package dev.lattice.edge.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Sampling and generation settings sent to whichever engine answers (issue #52).
 * Every field is optional: null (or an empty list) means "use the engine's or model's default".
 * App-wide defaults live in Settings; a chat can override any field ([overriddenBy]).
 */
@Serializable
data class GenerationOptions(
    val temperature: Double? = null,
    val topP: Double? = null,
    val topK: Int? = null,
    val maxTokens: Int? = null,
    val repeatPenalty: Double? = null,
    val seed: Int? = null,
    val stop: List<String> = emptyList(),
    /** Model thinking/reasoning (#51): null = model default, false = off, true = on. */
    val thinking: Boolean? = null,
    /**
     * The context window this chat may use for on-device turns: null = the engine's own window.
     * A smaller value than the engine loaded is honoured - the history is fitted to it - and a
     * larger one is not, because the engine cannot hold it.
     */
    val contextTokens: Int? = null,
) {
    val isDefault: Boolean get() = this == GenerationOptions()

    /** Field-by-field: a value set in [chat] wins, otherwise this (the app default) is kept. */
    fun overriddenBy(chat: GenerationOptions?): GenerationOptions = if (chat == null) this else GenerationOptions(
        temperature = chat.temperature ?: temperature,
        topP = chat.topP ?: topP,
        topK = chat.topK ?: topK,
        maxTokens = chat.maxTokens ?: maxTokens,
        repeatPenalty = chat.repeatPenalty ?: repeatPenalty,
        seed = chat.seed ?: seed,
        stop = chat.stop.ifEmpty { stop },
        thinking = chat.thinking ?: thinking,
        contextTokens = chat.contextTokens ?: contextTokens,
    )

    /** Returns a copy whose [maxTokens] is capped at [cap] (preserving any smaller user-set limit, #95). */
    fun cappedAt(cap: Int?): GenerationOptions {
        if (cap == null) return this
        val limit = cap.coerceIn(RANGES.maxTokens)
        val effective = maxTokens?.let { minOf(it, limit) } ?: limit
        return copy(maxTokens = effective)
    }

    /** Values pulled into [RANGES]; blank stop strings dropped. */
    fun clamped(): GenerationOptions = GenerationOptions(
        temperature = temperature?.coerceIn(RANGES.temperature),
        topP = topP?.coerceIn(RANGES.topP),
        topK = topK?.coerceIn(RANGES.topK),
        maxTokens = maxTokens?.coerceIn(RANGES.maxTokens),
        repeatPenalty = repeatPenalty?.coerceIn(RANGES.repeatPenalty),
        seed = seed?.coerceAtLeast(0),
        stop = stop.filter { it.isNotEmpty() }.take(MAX_STOP),
        thinking = thinking,
        contextTokens = contextTokens?.coerceIn(RANGES.contextTokens),
    )

    /**
     * Open WebUI `params` object for /api/chat/completions. Open WebUI moves `params` into Ollama
     * `options` for Ollama models (max_tokens becomes num_predict) and to top-level body fields for
     * OpenAI-compatible models, so [ollama] = false leaves out top_k and repeat_penalty, which the
     * OpenAI API does not accept.
     */
    fun owuiParams(ollama: Boolean): JsonObject? {
        val o = clamped()
        val obj = buildJsonObject {
            o.temperature?.let { put("temperature", JsonPrimitive(it)) }
            o.topP?.let { put("top_p", JsonPrimitive(it)) }
            o.maxTokens?.let { put("max_tokens", JsonPrimitive(it)) }
            o.seed?.let { put("seed", JsonPrimitive(it)) }
            if (o.stop.isNotEmpty()) put("stop", JsonArray(o.stop.map { JsonPrimitive(it) }))
            if (ollama) {
                o.topK?.let { put("top_k", JsonPrimitive(it)) }
                o.repeatPenalty?.let { put("repeat_penalty", JsonPrimitive(it)) }
                // Open WebUI moves options.think to the Ollama request root.
                o.thinking?.let { put("think", JsonPrimitive(it)) }
            } else if (o.thinking == false) {
                put("reasoning_effort", JsonPrimitive("none"))
            }
        }
        return obj.takeIf { it.isNotEmpty() }
    }

    fun encode(): String = CODEC.encodeToString(serializer(), this)

    object RANGES {
        val temperature = 0.0..2.0
        val topP = 0.0..1.0
        val topK = 1..200
        val maxTokens = 1..32768
        val repeatPenalty = 1.0..2.0
        /** The context windows a chat may ask for: 1k to 32k, the steps the RAM panel shows. */
        val contextTokens = 1024..32768
    }

    companion object {
        const val MAX_STOP = 4
        private val CODEC = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }

        fun decode(s: String?): GenerationOptions =
            s?.let { runCatching { CODEC.decodeFromString(serializer(), it) }.getOrNull() } ?: GenerationOptions()

        private val MAP = MapSerializer(String.serializer(), serializer())

        /** Per-chat overrides, keyed by chat session id. */
        fun encodeMap(m: Map<Long, GenerationOptions>): String =
            CODEC.encodeToString(MAP, m.mapKeys { it.key.toString() })

        fun decodeMap(s: String?): Map<Long, GenerationOptions> = s?.let { raw ->
            runCatching {
                CODEC.decodeFromString(MAP, raw).mapNotNull { (k, v) -> k.toLongOrNull()?.let { it to v } }.toMap()
            }.getOrNull()
        } ?: emptyMap()
    }
}
