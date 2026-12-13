package dev.lattice.edge.decision

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.roundToInt

/**
 * One decision the companion keeps in view after the Decide screen runs.
 *
 * The frame lives in the Decide store, not in a message row. [render] is the only text a model
 * sees: it is short, it names the pick as a score over descriptions, and it says what is still
 * unknown. The companion can ask for a missing fact on a later turn instead of starting over.
 */
@Serializable
data class DecisionFrame(
    val goal: String,
    /** Hard limits the user stated, if any. Empty means the companion still has to ask. */
    val constraints: List<String> = emptyList(),
    /** Option labels, short. Long descriptions stay on the Decide screen. */
    val options: List<String> = emptyList(),
    /** The yes or no condition, for a boolean decision. */
    val check: String? = null,
    val pick: String? = null,
    val plausible: List<String> = emptyList(),
    /** Probability of [pick] at run time, 0..1. Not the engine's confidence score. */
    val score: Float? = null,
    val createdAt: Long,
    val expiresAt: Long,
    /** What the user did, once known. Null while the decision is open. */
    val outcome: String? = null,
) {
    val isOpen: Boolean get() = outcome == null

    fun isFresh(now: Long): Boolean = now in createdAt..expiresAt

    /** The block the companion reads, or null when the frame is closed or stale. */
    fun render(now: Long): String? {
        if (!isOpen || !isFresh(now)) return null
        val sb = StringBuilder("Open decision (")
        sb.append(age(now)).append("), not closed:\n")
        sb.append("Goal: ").append(goal).append('\n')
        sb.append("Must: ").append(constraints.joinToString("; ").ifBlank { "not recorded" }).append('\n')
        check?.let { sb.append("Check: ").append(it).append('\n') }
        if (options.isNotEmpty()) sb.append("Options: ").append(options.joinToString(" | ")).append('\n')
        pick?.let {
            sb.append("Model leaned: ").append(it)
            score?.let { p -> sb.append(" (score ").append(percent(p)).append(')') }
            sb.append(". It scores text; it does not reason.\n")
        }
        if (plausible.isNotEmpty()) sb.append("Also plausible: ").append(plausible.joinToString(", ")).append('\n')
        sb.append("Outcome: ").append(outcome ?: "not recorded. Ask what the user chose when it fits.").append('\n')
        sb.append("Use this only when it fits the turn. Do not repeat it unprompted.")
        return sb.toString().take(MAX_RENDER_CHARS)
    }

    /** True when [text] shares a word of four or more letters with the frame. */
    fun relevantTo(text: String): Boolean {
        val words = wordsOf(text)
        if (words.isEmpty()) return false
        val frameWords = wordsOf(
            listOf(goal, check.orEmpty(), pick.orEmpty()).plus(options).plus(constraints).joinToString(" "),
        )
        return frameWords.any { it in words }
    }

    fun encode(): String = json.encodeToString(this)

    private fun wordsOf(s: String): Set<String> =
        Regex("[a-z0-9]{4,}").findAll(s.lowercase(Locale.ROOT)).map { it.value }.toSet()

    private fun age(now: Long): String {
        val mins = (now - createdAt).coerceAtLeast(0L) / 60_000L
        return when {
            mins < 1 -> "just now"
            mins < 60 -> "$mins min ago"
            mins < 48 * 60 -> "${mins / 60} h ago"
            else -> "${mins / (24 * 60)} d ago"
        }
    }

    private fun percent(p: Float): String = "${Math.round(p.coerceIn(0f, 1f) * 100f)}%"

    companion object {
        const val MAX_GOAL_CHARS = 180
        const val MAX_CONSTRAINT_CHARS = 80
        const val MAX_OPTION_CHARS = 40
        const val MAX_OPTIONS = 5
        const val MAX_PICK_CHARS = 32
        const val MAX_RENDER_CHARS = 700
        const val TTL_MS = 24L * 60L * 60L * 1000L

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** A frame from a finished screen run, or null when the situation is blank. */
        fun from(request: DecisionRequest, answer: DecisionAnswer, now: Long): DecisionFrame? {
            val goal = oneLine(request.situation).take(MAX_GOAL_CHARS)
            if (goal.isEmpty()) return null
            return when (answer) {
                is DecisionAnswer.Pick -> {
                    val options = (request as? DecisionRequest.Choice)?.options.orEmpty()
                    DecisionFrame(
                        goal = goal,
                        options = options.entries.take(MAX_OPTIONS).map { (k, d) ->
                            "${oneLine(k).take(MAX_PICK_CHARS)}: ${oneLine(d).take(MAX_OPTION_CHARS)}"
                        },
                        pick = oneLine(answer.key).take(MAX_PICK_CHARS),
                        plausible = answer.plausible.take(3).map { oneLine(it).take(MAX_PICK_CHARS) },
                        score = answer.probabilities[answer.key]?.coerceIn(0f, 1f),
                        createdAt = now,
                        expiresAt = now + TTL_MS,
                    )
                }
                is DecisionAnswer.Verdict -> DecisionFrame(
                    goal = goal,
                    check = oneLine((request as? DecisionRequest.YesNo)?.condition.orEmpty())
                        .take(MAX_CONSTRAINT_CHARS)
                        .takeIf { it.isNotEmpty() },
                    pick = if (answer.yes) "yes" else "no",
                    score = answer.probabilityYes.coerceIn(0f, 1f),
                    createdAt = now,
                    expiresAt = now + TTL_MS,
                )
                is DecisionAnswer.Scored -> {
                    val index = answer.expected.roundToInt()
                        .coerceIn(0, (answer.probabilities.size - 1).coerceAtLeast(0))
                    DecisionFrame(
                        goal = goal,
                        options = (request as? DecisionRequest.Score)?.levels.orEmpty()
                            .take(MAX_OPTIONS)
                            .map { oneLine(it).take(MAX_OPTION_CHARS) },
                        pick = "level ${index + 1}",
                        score = answer.probabilities.getOrNull(index)?.coerceIn(0f, 1f),
                        createdAt = now,
                        expiresAt = now + TTL_MS,
                    )
                }
            }
        }

        /** The stored frame, or null for blank, corrupt or impossible text. */
        fun decode(raw: String?): DecisionFrame? {
            if (raw.isNullOrBlank()) return null
            val frame = runCatching { json.decodeFromString<DecisionFrame>(raw) }.getOrNull() ?: return null
            if (frame.goal.isBlank() || frame.expiresAt <= frame.createdAt) return null
            return frame
        }

        private fun oneLine(s: String): String =
            s.replace('\n', ' ').replace('\r', ' ').trim().replace(Regex("\\s+"), " ")
    }
}
