package dev.lattice.edge.decision

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.ln
import kotlin.math.roundToInt

/*
 * The Decide screen's model, kept in :core so it is plain JVM and tested: the tabs, the editable draft that
 * is saved between visits, the checks that turn a draft into a [DecisionRequest], the JSON schema a photo
 * decision sends to MediaPipe, the parser for its answer, and the view (verdict first, bars, the line that
 * says what would change it). The threshold is applied here, not in the model, so moving the slider flips
 * the verdict without a new model call.
 */

/** The screen's three tabs. */
@Serializable
enum class DecideMode(val label: String) { YES_NO("Yes / No"), CHOICE("Choice"), SCORE("Score") }

/** One editable option on the Choice tab. */
@Serializable
data class DecideOption(val key: String = "", val description: String = "")

/** Everything the screen keeps between visits: the last-used tab and each tab's inputs. Photos are never kept. */
@Serializable
data class DecideDraft(
    val mode: DecideMode = DecideMode.YES_NO,
    val situation: String = "",
    val condition: String = "This needs my attention today",
    /** Yes at or above this probability. Chi's default is 70%. */
    val threshold: Float = DEFAULT_THRESHOLD,
    val options: List<DecideOption> = listOf(
        DecideOption("now", "Do it now: start today while there is time"),
        DecideOption("later", "Do it later: wait until next week when more is known"),
    ),
    /** Rubric levels, lowest first. */
    val levels: List<String> = listOf(
        "Can wait: fine to leave for a week or more",
        "Soon: should happen this week",
        "Urgent: needs doing today",
    ),
) {
    /**
     * The draft as the screen opens: the threshold goes back to 70% (Chi, 2026-12-12), so a slider moved on an
     * earlier visit never leaves Yes / No starting somewhere else. The tab, situation, options and levels stay.
     */
    fun atOpen(): DecideDraft = copy(threshold = DEFAULT_THRESHOLD)

    /** Every input back to its default on the current tab: the Reset button. */
    fun reset(): DecideDraft = DecideDraft(mode = mode)

    companion object {
        const val DEFAULT_THRESHOLD = 0.70f
        const val MIN_THRESHOLD = 0.05f
        const val MAX_THRESHOLD = 0.95f
        const val MAX_LEVELS = 10

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun encode(draft: DecideDraft): String = json.encodeToString(serializer(), draft)

        /** Reads a saved draft; anything unreadable gives the defaults rather than an error. */
        fun decode(text: String?): DecideDraft {
            if (text.isNullOrBlank()) return DecideDraft()
            val d = runCatching { json.decodeFromString(serializer(), text) }.getOrNull() ?: return DecideDraft()
            return d.copy(threshold = d.threshold.takeIf { it.isFinite() }?.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD) ?: DEFAULT_THRESHOLD)
        }
    }
}

/** Turns a draft into a request, or says in one sentence what is missing. */
object DecideCheck {
    sealed interface Result {
        data class Ok(val request: DecisionRequest) : Result
        data class Bad(val message: String) : Result
    }

    fun request(draft: DecideDraft, hasPhoto: Boolean): Result {
        val situation = draft.situation.trim().take(DecisionArgs.MAX_SITUATION_CHARS)
        if (situation.isEmpty() && !hasPhoto) return Result.Bad("Describe the situation or add a photo.")
        return when (draft.mode) {
            DecideMode.YES_NO -> {
                val c = draft.condition.trim()
                if (c.isEmpty()) Result.Bad("Write the statement to check, for example \"This needs my attention today\".")
                else Result.Ok(DecisionRequest.YesNo(situation, c.take(DecisionArgs.MAX_QUESTION_CHARS), draft.threshold))
            }
            DecideMode.CHOICE -> choice(situation, draft.options)
            DecideMode.SCORE -> {
                val levels = draft.levels.map { it.trim() }.filter { it.isNotEmpty() }
                when {
                    levels.size < 2 -> Result.Bad("Give at least two levels, lowest first.")
                    levels.size > DecideDraft.MAX_LEVELS -> Result.Bad("At most ${DecideDraft.MAX_LEVELS} levels.")
                    else -> Result.Ok(DecisionRequest.Score(situation, levels.map { it.take(DecisionArgs.MAX_DESCRIPTION_CHARS) }))
                }
            }
        }
    }

    private fun choice(situation: String, options: List<DecideOption>): Result {
        val filled = options.map { it.key.trim() to it.description.trim() }.filter { it.first.isNotEmpty() || it.second.isNotEmpty() }
        if (filled.size < DecisionArgs.MIN_OPTIONS) return Result.Bad("Give at least two options.")
        if (filled.size > DecisionArgs.MAX_OPTIONS) return Result.Bad("At most ${DecisionArgs.MAX_OPTIONS} options.")
        val out = LinkedHashMap<String, String>()
        for ((k, d) in filled) {
            // An option with only a description is named by its first words.
            val key = k.ifEmpty { d.split(Regex("[:,.]")).first().trim().take(24) }.take(DecisionArgs.MAX_KEY_CHARS)
            if (key.isEmpty()) return Result.Bad("Every option needs a name.")
            if (out.keys.any { it.equals(key, ignoreCase = true) }) return Result.Bad("Two options are both called \"$key\".")
            out[key] = d.ifEmpty { key }.take(DecisionArgs.MAX_DESCRIPTION_CHARS)
        }
        return Result.Ok(DecisionRequest.Choice(situation, out))
    }
}

/**
 * The JSON form of one question, for MediaPipe's `evaluateJson(DecisionContext, schema)`, the only call that
 * takes a photo. The shape follows Google's samples (`questions` keyed by id; `boolean`, `choice` and `score`
 * questions). The answer is read back by [parse].
 */
object DecideSchema {
    const val ID = "q"

    fun build(request: DecisionRequest): String = buildJsonObject {
        putJsonObject("questions") {
            putJsonObject(ID) {
                when (request) {
                    is DecisionRequest.YesNo -> {
                        put("type", "boolean")
                        put("condition", request.condition)
                        put("prompt", request.condition)
                        // No threshold: the verdict is read on the screen, so one prewarmed schema serves every slider position.
                    }
                    is DecisionRequest.Choice -> {
                        put("type", "choice")
                        put("normalize_prior", true)
                        putJsonArray("choices") {
                            request.options.forEach { (k, d) -> addJsonObject { put("key", k); put("description", d) } }
                        }
                    }
                    is DecisionRequest.Score -> {
                        put("type", "score")
                        putJsonArray("rubric") {
                            request.levels.forEachIndexed { i, d -> addJsonObject { put("key", i.toString()); put("description", d) } }
                        }
                    }
                }
            }
        }
    }.toString()

    /** Reads MediaPipe's JSON answer for [request]; throws IllegalArgumentException when it is not readable. */
    fun parse(text: String, request: DecisionRequest): DecisionAnswer {
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: throw IllegalArgumentException("The decision model returned something that is not JSON.")
        val results = (root["results"] as? JsonObject) ?: (root["answers"] as? JsonObject) ?: root
        val q = results[ID] as? JsonObject ?: throw IllegalArgumentException("The decision model's answer has no result.")
        return when (request) {
            is DecisionRequest.YesNo -> {
                // Google's samples use probability_true; Gallery's Decision Lab reads probabilities.yes.
                val keyed = q["probabilities"] as? JsonObject
                val p = (q.num("probability_true") ?: q.num("probability") ?: keyed?.num("yes") ?: keyed?.num("true"))?.coerceIn(0f, 1f)
                    ?: throw IllegalArgumentException("The decision model's answer has no probability.")
                DecisionAnswer.Verdict(p >= request.threshold, p, q.num("confidence") ?: DecideMath.binaryConfidence(p))
            }
            is DecisionRequest.Choice -> {
                val probs = (q["probabilities"] as? JsonObject)?.entries
                    ?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.floatOrNull?.let { k to it } }?.toMap()
                    ?: throw IllegalArgumentException("The decision model's answer has no probabilities.")
                val ordered = request.options.keys.associateWith { probs[it] ?: 0f }
                val pick = (q["selected_key"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
                    ?.takeIf { it in ordered } ?: ordered.maxByOrNull { it.value }!!.key
                val plausible = (q["prediction_set"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: listOf(pick)
                DecisionAnswer.Pick(pick, q.num("confidence") ?: DecideMath.spreadConfidence(ordered.values.toList()), ordered, plausible)
            }
            is DecisionRequest.Score -> {
                // An array lowest first (mediapipe-samples), or an object keyed by rubric key "0".."n-1" (Gallery).
                val probs = (q["probabilities"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull }
                    ?: (q["probabilities"] as? JsonObject)?.let { o -> request.levels.indices.map { i -> o.num(i.toString()) ?: 0f } }
                    ?: throw IllegalArgumentException("The decision model's answer has no level probabilities.")
                DecideMath.scored(probs, q.num("confidence"))
            }
        }
    }

    private fun JsonObject.num(key: String): Float? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.floatOrNull ?: it.booleanOrNull?.let { b -> if (b) 1f else 0f } }
            ?.takeIf { it.isFinite() }
}

/** Small numeric helpers shared by both engine paths. */
object DecideMath {
    /** 0 at a coin toss, 1 when certain. */
    fun binaryConfidence(p: Float): Float = (kotlin.math.abs(2f * p - 1f)).coerceIn(0f, 1f)

    /** 1 minus normalised entropy: 0 when every option is equally likely, 1 when one has it all. */
    fun spreadConfidence(probs: List<Float>): Float {
        if (probs.size < 2) return 1f
        val sum = probs.sum().takeIf { it > 0f } ?: return 0f
        val h = probs.map { it / sum }.filter { it > 0f }.sumOf { -it.toDouble() * ln(it.toDouble()) }
        return (1.0 - h / ln(probs.size.toDouble())).toFloat().coerceIn(0f, 1f)
    }

    /**
     * A rubric answer from level probabilities (lowest first). The expected level is computed here on a
     * 0-based scale so text and photo answers agree whatever scale the task itself reports.
     */
    fun scored(probabilities: List<Float>, confidence: Float? = null): DecisionAnswer.Scored {
        val clean = probabilities.map { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val sum = clean.sum()
        val expected = if (sum > 0f) clean.withIndex().sumOf { (i, p) -> i * p.toDouble() }.toFloat() / sum else 0f
        return DecisionAnswer.Scored(expected, clean, confidence?.coerceIn(0f, 1f) ?: spreadConfidence(clean))
    }
}

/** One probability bar. [label] is short; [detail] is the option's description or the level's text. */
data class DecideBar(val label: String, val detail: String?, val p: Float, val chosen: Boolean, val percent: String = DecideView.pct(p))

/**
 * What the result card shows: the verdict first, one line under it, the bars, how sure the model is, and
 * what would change the answer. [threshold] is set on Yes/No so the bar can draw it as a line.
 */
data class DecideView(
    val headline: String,
    val detail: String,
    val bars: List<DecideBar>,
    val confidence: Float,
    val change: String?,
    val threshold: Float? = null,
) {
    /**
     * True when the model barely separates the answers (confidence under [UNSURE_BELOW]). The screen then says
     * plainly that it is not sure, above the bars, instead of letting the headline stand alone.
     */
    val unsure: Boolean get() = confidence < UNSURE_BELOW

    /** The plain line shown when [unsure]; null otherwise. */
    val unsureNote: String? get() = if (unsure) UNSURE_NOTE else null

    companion object {
        /** Under this confidence the answer is shown as a lean, not a verdict. 0.2 = a 60/40 yes/no split. */
        const val UNSURE_BELOW = 0.2f
        const val UNSURE_NOTE = "Not sure. This is only a lean: the answers are too close to call. Add a fact that tells them apart."

        /**
         * Builds the view for [answer] to [request]. On Yes/No the verdict is re-read at [threshold], so the
         * slider moves it without another model call.
         */
        fun of(answer: DecisionAnswer, request: DecisionRequest, threshold: Float = DecideDraft.DEFAULT_THRESHOLD): DecideView =
            when (answer) {
                is DecisionAnswer.Verdict -> {
                    val p = answer.probabilityYes.coerceIn(0f, 1f)
                    val yes = p >= threshold
                    // Whole percents rounded down, so 69.7% never reads as 70% beside a No at a 70% threshold.
                    // Never let the shown percent contradict the verdict at the threshold's own percent.
                    val tPct = (threshold.coerceIn(0f, 1f) * 100f).roundToInt()
                    val yesPct = floorPct(p).let { if (yes) maxOf(it, tPct) else minOf(it, tPct - 1) }
                    val yesText = "$yesPct%"
                    DecideView(
                        headline = if (yes) "Yes" else "No",
                        detail = "$yesText likely yes. Yes from ${pct(threshold)}.",
                        bars = listOf(
                            DecideBar("Yes", null, p, yes, yesText),
                            DecideBar("No", null, 1f - p, !yes, "${100 - yesPct}%"),
                        ),
                        confidence = answer.confidence,
                        change = if (yes) {
                            "Turns to No if the threshold goes above $yesText."
                        } else {
                            "Turns to Yes if the threshold drops to $yesText or lower."
                        },
                        threshold = threshold,
                    )
                }
                is DecisionAnswer.Pick -> {
                    val options = (request as? DecisionRequest.Choice)?.options.orEmpty()
                    val ranked = answer.probabilities.entries.sortedByDescending { it.value }
                    val runner = ranked.firstOrNull { it.key != answer.key }
                    val top = answer.probabilities[answer.key] ?: 0f
                    val others = answer.plausible.filter { it != answer.key }
                    DecideView(
                        headline = answer.key,
                        detail = options[answer.key]?.takeIf { it != answer.key } ?: "${pct(top)} likely.",
                        bars = ranked.map { (k, p) -> DecideBar(k, options[k]?.takeIf { it != k }, p, k == answer.key) },
                        confidence = answer.confidence,
                        change = when {
                            others.isNotEmpty() -> "Still plausible: ${others.joinToString(", ")}. More facts that favour one would settle it."
                            runner != null -> "Runner-up: ${runner.key} at ${pct(runner.value)}, ${points(top - runner.value)} behind."
                            else -> null
                        },
                    )
                }
                is DecisionAnswer.Scored -> {
                    val levels = (request as? DecisionRequest.Score)?.levels.orEmpty()
                    val best = answer.probabilities.indices.maxByOrNull { answer.probabilities[it] } ?: 0
                    val second = answer.probabilities.indices.filter { it != best }.maxByOrNull { answer.probabilities[it] }
                    val k = answer.probabilities.size
                    DecideView(
                        headline = "Level ${best + 1} of $k",
                        detail = levels.getOrNull(best) ?: "${pct(answer.probabilities.getOrElse(best) { 0f })} likely.",
                        bars = answer.probabilities.mapIndexed { i, p -> DecideBar("${i + 1}", levels.getOrNull(i), p, i == best) },
                        confidence = answer.confidence,
                        change = buildString {
                            append("Expected level ${"%.1f".format(java.util.Locale.US, answer.expected + 1f)} of $k.")
                            if (second != null) append(" Next most likely: level ${second + 1} at ${pct(answer.probabilities[second])}.")
                        },
                    )
                }
            }

        fun pct(x: Float): String = "${(x.coerceIn(0f, 1f) * 100f).roundToInt()}%"

        /** Whole percent rounded down, with a hair of tolerance so 0.7f reads 70, not 69. */
        private fun floorPct(x: Float): Int = kotlin.math.floor(x.coerceIn(0f, 1f) * 100.0 + 1e-4).toInt()

        private fun points(x: Float): String = "${(x.coerceIn(0f, 1f) * 100f).roundToInt()} points"
    }
}

/** The latency chip under the result: "92 ms · CPU · EmbeddingGemma 2", plus "photo" when one was judged. */
fun decideChip(ms: Long, photo: Boolean): String =
    "$ms ms · CPU · EmbeddingGemma 2" + if (photo) " · photo" else ""
