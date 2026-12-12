package dev.lattice.edge.decision

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.Closeable

/**
 * What an agent asks the on-device decision model through the decide tool. The model reads the
 * [situation] and picks among options or judges one condition in a single pass: it does not write text.
 */
sealed interface DecisionRequest {
    val situation: String

    /** Pick the best of [options] (key to what it means) for [situation]. */
    data class Choice(override val situation: String, val options: Map<String, String>) : DecisionRequest

    /**
     * Judge whether [condition] holds for [situation]. [threshold] is the probability at or above which the
     * answer is yes; the decide tool keeps the task's default, the Decide screen passes its slider.
     */
    data class YesNo(
        override val situation: String,
        val condition: String,
        val threshold: Float = DEFAULT_THRESHOLD,
    ) : DecisionRequest

    /** Rate [situation] on an ordered rubric, lowest level first (the Decide screen's Score tab). */
    data class Score(override val situation: String, val levels: List<String>) : DecisionRequest

    companion object {
        /** MediaPipe's own BooleanQuestion default. */
        const val DEFAULT_THRESHOLD = 0.5f
    }
}

/** What the decision model answers. */
sealed interface DecisionAnswer {
    /** The winning option, how sure the model is, every option's probability, and the options still plausible. */
    data class Pick(
        val key: String,
        val confidence: Float,
        val probabilities: Map<String, Float>,
        val plausible: List<String>,
    ) : DecisionAnswer

    /** Whether the condition holds, with the probability that it does. */
    data class Verdict(val yes: Boolean, val probabilityYes: Float, val confidence: Float) : DecisionAnswer

    /**
     * A rubric rating: one probability per level, lowest level first, and the expected level on a 0-based
     * scale (0 = the first level). The most likely level is the largest probability.
     */
    data class Scored(val expected: Float, val probabilities: List<Float>, val confidence: Float) : DecisionAnswer
}

/** One loaded decision model. Both calls block, so callers run them off the main thread. */
interface DecisionEngine : Closeable {
    fun decide(request: DecisionRequest): DecisionAnswer

    /**
     * Answers [request] about a photo ([jpeg], already downscaled) with the request's situation as text beside
     * it. Needs a model with a vision tower; throws when the model or the engine cannot read images.
     */
    fun decidePhoto(jpeg: ByteArray, request: DecisionRequest): DecisionAnswer =
        throw UnsupportedOperationException("This decision engine cannot read photos.")
}

/** Reads the decide tool's arguments (already flattened to strings by the tool runner) into a [DecisionRequest]. */
object DecisionArgs {
    const val SITUATION = "situation"
    const val OPTIONS = "options"
    const val QUESTION = "question"

    const val MAX_SITUATION_CHARS = 4_000
    const val MAX_QUESTION_CHARS = 300
    const val MIN_OPTIONS = 2
    const val MAX_OPTIONS = 12
    const val MAX_KEY_CHARS = 80
    const val MAX_DESCRIPTION_CHARS = 300

    const val OPTIONS_HELP =
        "options must list 2 to 12 choices, one per line as 'key: what it means', or a JSON object of key to meaning."

    sealed interface Parsed {
        data class Ok(val request: DecisionRequest) : Parsed
        data class Bad(val message: String) : Parsed
    }

    fun parse(args: Map<String, String?>): Parsed {
        val situation = args[SITUATION]?.trim().orEmpty()
        if (situation.isEmpty()) return Parsed.Bad("situation is required: say what the decision is about.")
        val options = args[OPTIONS]?.trim().orEmpty()
        val question = args[QUESTION]?.trim().orEmpty()
        if (options.isNotEmpty() && question.isNotEmpty()) return Parsed.Bad("Give options or a question, not both.")
        if (options.isEmpty() && question.isEmpty()) {
            return Parsed.Bad("Give options (two or more choices) or a question (a yes or no check).")
        }
        val text = situation.take(MAX_SITUATION_CHARS)
        if (question.isNotEmpty()) return Parsed.Ok(DecisionRequest.YesNo(text, question.take(MAX_QUESTION_CHARS)))
        return try {
            Parsed.Ok(DecisionRequest.Choice(text, parseOptions(options)))
        } catch (e: IllegalArgumentException) {
            Parsed.Bad(e.message ?: OPTIONS_HELP)
        }
    }

    private val bareDescription = Regex("^(?:option|choice|item)\\s*\\d*$", RegexOption.IGNORE_CASE)
    private val negation = Regex("\\b(?:not|never|no|none|neither|nor|unless|except|without|cannot)\\b|n't\\b", RegexOption.IGNORE_CASE)

    /**
     * Advice from the Decision Maker best-practices guide that the answer can carry back to the calling agent.
     * A bare option (no description, or only "Option 2") is hard for a bi-encoder to tell apart; a negated or
     * "unless" condition does not line up with its hypothesis templates. Neither is refused.
     */
    fun warnings(request: DecisionRequest): List<String> = when (request) {
        is DecisionRequest.Choice -> {
            val bare = request.options.filter { (k, d) -> d.equals(k, ignoreCase = true) || bareDescription.matches(d.trim()) }.keys
            if (bare.isEmpty()) emptyList()
            else listOf(
                "Options without a real description (${bare.take(3).joinToString(", ")}) are hard to tell apart. " +
                    "Describe each option in a self-contained phrase with concrete keywords.",
            )
        }
        is DecisionRequest.Score -> emptyList()
        is DecisionRequest.YesNo ->
            if (negation.containsMatchIn(request.condition)) {
                listOf("The condition looks negated or has an exception. Use one affirmative statement and ask separate questions for exceptions.")
            } else emptyList()
    }

    private fun parseOptions(raw: String): Map<String, String> {
        val pairs = when {
            raw.startsWith("{") -> fromJsonObject(raw)
            raw.startsWith("[") -> fromJsonArray(raw)
            else -> fromLines(raw)
        }
        require(pairs.size >= MIN_OPTIONS) { "Need at least $MIN_OPTIONS options. $OPTIONS_HELP" }
        require(pairs.size <= MAX_OPTIONS) { "At most $MAX_OPTIONS options. $OPTIONS_HELP" }
        val out = LinkedHashMap<String, String>()
        val seen = HashSet<String>()
        for ((k, d) in pairs) {
            val key = k.trim()
            require(key.isNotEmpty()) { "An option has no key. $OPTIONS_HELP" }
            require(key.length <= MAX_KEY_CHARS) { "Option key '${key.take(20)}' is longer than $MAX_KEY_CHARS characters." }
            require(seen.add(key.lowercase())) { "Option key '$key' appears twice." }
            out[key] = d.trim().ifEmpty { key }.take(MAX_DESCRIPTION_CHARS)
        }
        return out
    }

    private fun fromJsonObject(raw: String): List<Pair<String, String>> {
        val obj = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: throw IllegalArgumentException(OPTIONS_HELP)
        return obj.entries.map { (k, v) ->
            k to (if (v is JsonPrimitive && v !is JsonNull) v.content else "")
        }
    }

    private fun fromJsonArray(raw: String): List<Pair<String, String>> {
        val arr = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonArray
            ?: throw IllegalArgumentException(OPTIONS_HELP)
        return arr.map { e ->
            val text = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
                ?: throw IllegalArgumentException(OPTIONS_HELP)
            text to text
        }
    }

    private val bullet = Regex("^(?:[-*\\u2022]|\\d{1,2}[.)])\\s+")

    private fun fromLines(raw: String): List<Pair<String, String>> {
        var lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        // One line with several options joined by semicolons is read as one option per piece.
        if (lines.size == 1 && ';' in lines[0]) lines = lines[0].split(';').map { it.trim() }.filter { it.isNotEmpty() }
        return lines.map { line ->
            val clean = line.replace(bullet, "")
            val i = clean.indexOf(':')
            if (i > 0) clean.substring(0, i) to clean.substring(i + 1) else clean to clean
        }
    }
}

/** Turns a [DecisionAnswer] into the compact JSON text the calling agent reads. */
object DecisionFormat {
    fun toJson(answer: DecisionAnswer, warnings: List<String> = emptyList()): String = when (answer) {
        is DecisionAnswer.Pick -> buildJsonObject {
            put("type", "choice")
            put("pick", answer.key)
            put("confidence", round2(answer.confidence))
            putJsonArray("ranked") {
                answer.probabilities.entries.sortedByDescending { it.value }.forEach { (k, p) ->
                    add(buildJsonObject { put("key", k); put("p", round2(p)) })
                }
            }
            putJsonArray("plausible") { answer.plausible.forEach { add(it) } }
            put("summary", summary(answer))
            warn(warnings)
        }.toString()
        is DecisionAnswer.Verdict -> buildJsonObject {
            put("type", "yes_no")
            put("answer", if (answer.yes) "yes" else "no")
            put("probability_yes", round2(answer.probabilityYes))
            put("confidence", round2(answer.confidence))
            put("summary", "Answer ${if (answer.yes) "yes" else "no"}, ${percent(answer.probabilityYes)} likely yes.")
            warn(warnings)
        }.toString()
        is DecisionAnswer.Scored -> buildJsonObject {
            put("type", "score")
            put("expected_level", round2(answer.expected))
            put("confidence", round2(answer.confidence))
            putJsonArray("probabilities") { answer.probabilities.forEach { add(round2(it)) } }
            warn(warnings)
        }.toString()
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.warn(warnings: List<String>) {
        if (warnings.isNotEmpty()) putJsonArray("warnings") { warnings.forEach { add(it) } }
    }

    private fun summary(a: DecisionAnswer.Pick): String {
        val top = "Pick ${a.key}, confidence ${percent(a.confidence)}."
        val others = a.plausible.filter { it != a.key }
        return if (others.isEmpty()) top else "$top Also plausible: ${others.joinToString(", ")}."
    }

    private fun percent(x: Float): String = "${Math.round(finite(x) * 100f)}%"

    private fun round2(x: Float): Double = Math.round(finite(x) * 100.0) / 100.0

    private fun finite(x: Float): Float = if (x.isNaN() || x.isInfinite()) 0f else x
}
