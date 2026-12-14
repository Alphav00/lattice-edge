package dev.lattice.edge.decision

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.roundToInt

/**
 * One decision the companion keeps in view after the Decide screen runs or the frame tool opens one.
 *
 * The frame lives in the Decide store, not in a message row. [render] is the only text a model
 * sees: it is short, it names the pick as a score over descriptions, and it says what is still
 * unknown. The companion can ask for a missing fact on a later turn instead of starting over.
 *
 * A frame is local until the user agrees otherwise: [cloudOk] is false by default, and the router
 * keeps the frame out of Open WebUI turns until it is true.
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
    /** When the outcome was recorded; null while the decision is open. */
    val closedAt: Long? = null,
    /** True only when the user agreed that this frame may go to a cloud model. */
    val cloudOk: Boolean = false,
) {
    val isOpen: Boolean get() = outcome == null

    fun isFresh(now: Long): Boolean = now in createdAt..expiresAt

    /** The block the companion reads, or null when the frame is closed or stale. */
    fun render(now: Long): String? {
        if (!isOpen || !isFresh(now)) return null
        // The outcome and the closing rule are reserved first, so a long frame never cuts them off.
        val tail = "Outcome: " +
            (outcome ?: "not recorded. Ask what the user chose when it fits.") +
            "\nUse this only when it fits the turn. Do not repeat it unprompted."
        val head = StringBuilder("Open decision (")
        head.append(age(now)).append("), not closed:\n")
        head.append("Goal: ").append(goal).append('\n')
        head.append("Must: ").append(constraints.joinToString("; ").ifBlank { "not recorded" }).append('\n')
        check?.let { head.append("Check: ").append(it).append('\n') }
        if (options.isNotEmpty()) head.append("Options: ").append(options.joinToString(" | ")).append('\n')
        pick?.let {
            head.append("Model leaned: ").append(it)
            score?.let { p -> head.append(" (score ").append(percent(p)).append(')') }
            head.append(". It scores text; it does not reason.\n")
        }
        if (plausible.isNotEmpty()) head.append("Also plausible: ").append(plausible.joinToString(", ")).append('\n')
        val room = (MAX_RENDER_CHARS - tail.length - 1).coerceAtLeast(0)
        val body = if (head.length <= room) head.toString() else head.toString().takeSafe(room).trimEnd() + "\n"
        return body + tail
    }

    /**
     * How strongly [text] points at this frame. A word from an option key or the pick is worth two.
     * A word from an option description, the goal, the limits or the check is worth one. Common
     * words count zero. A frame needs two points: one option key, or two description words.
     */
    fun relevance(text: String): Int {
        // Three letters here, so a short option key such as "eat" or "bus" can still match.
        val words = contentWords(text, minLength = 3)
        if (words.isEmpty()) return 0
        // Keys and the pick name one choice (two points); a description word is only detail (one).
        val keys = options.joinToString(" ") { it.substringBefore(':') } + " " + pick.orEmpty()
        val strong = contentWords(keys, minLength = 3)
        val weak = contentWords(
            listOf(goal, check.orEmpty(), options.joinToString(" ")).plus(constraints).joinToString(" "),
        )
        return words.sumOf { if (it in strong) 2 else if (it in weak) 1 else 0 }
    }

    fun relevantTo(text: String): Boolean = relevance(text) >= 2

    /** Records what the user did and closes the frame. */
    fun close(outcome: String, now: Long): DecisionFrame =
        copy(outcome = oneLine(outcome).takeSafe(MAX_OUTCOME_CHARS), closedAt = now)

    /** The user agreed, or withdrew agreement, that this frame may go to a cloud model. */
    fun withCloudOk(ok: Boolean): DecisionFrame = copy(cloudOk = ok)

    fun encode(): String = json.encodeToString(this)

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
        const val MAX_CONSTRAINTS = 5
        const val MAX_OPTION_CHARS = 40
        const val MAX_OPTIONS = 5
        const val MAX_PICK_CHARS = 32
        const val MAX_OUTCOME_CHARS = 120
        const val MAX_RENDER_CHARS = 700
        const val TTL_MS = 24L * 60L * 60L * 1000L

        /**
         * Words too common to point at one decision. They never count toward [relevance], so a chat
         * about a meeting, work or the time does not pull in an old frame. Keep this list short and
         * about everyday words, not topics.
         */
        internal val GENERIC_WORDS: Set<String> = setOf(
            "about", "after", "again", "against", "almost", "along", "already", "also", "although",
            "always", "among", "another", "around", "back", "before", "behind", "being", "below",
            "best", "better", "between", "both", "call", "came", "can", "come", "could", "day",
            "days", "did", "does", "done", "down", "during", "each", "early", "even", "ever",
            "every", "first", "from", "get", "give", "good", "great", "had", "has", "have", "help",
            "here", "into", "just", "keep", "last", "late", "less", "level", "like", "long", "made", "make",
            "many", "maybe", "meet", "meeting", "might", "more", "most", "much", "must", "need",
            "next", "only", "other", "over", "part", "put", "rest", "same", "should", "short",
            "some", "soon", "start", "stay", "still", "stop", "such", "sure", "take", "than",
            "that", "their", "them", "then", "there", "these", "they", "thing", "think", "this",
            "those", "through", "time", "today", "tomorrow", "under", "until", "very", "want",
            "week", "well", "were", "what", "when", "where", "which", "while", "will", "with",
            "work", "would", "yes", "your",
        )

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** A frame the companion opened from chat, or null when the goal is blank. */
        fun open(
            goal: String,
            must: List<String> = emptyList(),
            options: List<String> = emptyList(),
            now: Long,
            cloudOk: Boolean = false,
        ): DecisionFrame? {
            val line = oneLine(goal).takeSafe(MAX_GOAL_CHARS)
            if (line.isEmpty()) return null
            return DecisionFrame(
                goal = line,
                constraints = must.map { oneLine(it).takeSafe(MAX_CONSTRAINT_CHARS) }
                    .filter { it.isNotEmpty() }
                    .take(MAX_CONSTRAINTS),
                options = options.map { oneLine(it).takeSafe(MAX_OPTION_CHARS) }
                    .filter { it.isNotEmpty() }
                    .take(MAX_OPTIONS),
                cloudOk = cloudOk,
                createdAt = now,
                expiresAt = now + TTL_MS,
            )
        }

        /** A frame from a finished screen run, or null when the situation is blank. */
        fun from(request: DecisionRequest, answer: DecisionAnswer, now: Long): DecisionFrame? {
            val goal = oneLine(request.situation).takeSafe(MAX_GOAL_CHARS)
            if (goal.isEmpty()) return null
            return when (answer) {
                is DecisionAnswer.Pick -> {
                    val options = (request as? DecisionRequest.Choice)?.options.orEmpty()
                    DecisionFrame(
                        goal = goal,
                        options = options.entries.take(MAX_OPTIONS).map { (k, d) ->
                            "${oneLine(k).takeSafe(MAX_PICK_CHARS)}: ${oneLine(d).takeSafe(MAX_OPTION_CHARS)}"
                        },
                        pick = oneLine(answer.key).takeSafe(MAX_PICK_CHARS),
                        plausible = answer.plausible.take(3).map { oneLine(it).takeSafe(MAX_PICK_CHARS) },
                        score = answer.probabilities[answer.key]?.coerceIn(0f, 1f),
                        createdAt = now,
                        expiresAt = now + TTL_MS,
                    )
                }
                is DecisionAnswer.Verdict -> DecisionFrame(
                    goal = goal,
                    check = oneLine((request as? DecisionRequest.YesNo)?.condition.orEmpty())
                        .takeSafe(MAX_CONSTRAINT_CHARS)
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
                            .map { oneLine(it).takeSafe(MAX_OPTION_CHARS) },
                        pick = "level ${index + 1}",
                        score = answer.probabilities.getOrNull(index)?.coerceIn(0f, 1f),
                        createdAt = now,
                        expiresAt = now + TTL_MS,
                    )
                }
            }
        }

        /**
         * The stored frame, or null for blank, corrupt or impossible text.
         *
         * The write path normalises and caps every field; so does this path (#327). A stored frame
         * cannot carry a newline into the SYSTEM block, a field longer than its cap, a lone
         * surrogate from a mid-pair cut, a window longer than [TTL_MS], or a timestamp in the future.
         * A closed frame carries both its outcome and [closedAt].
         */
        fun decode(raw: String?, now: Long = System.currentTimeMillis()): DecisionFrame? {
            if (raw.isNullOrBlank()) return null
            val frame = runCatching { json.decodeFromString<DecisionFrame>(raw) }.getOrNull() ?: return null
            if (frame.createdAt <= 0 || frame.expiresAt <= frame.createdAt) return null
            if (frame.expiresAt - frame.createdAt > TTL_MS) return null
            if (frame.createdAt > now + MAX_CLOCK_SKEW_MS) return null
            frame.closedAt?.let { if (it < frame.createdAt || it > now + MAX_CLOCK_SKEW_MS) return null }
            if ((frame.outcome == null) != (frame.closedAt == null)) return null
            val goal = oneLine(frame.goal).takeSafe(MAX_GOAL_CHARS)
            if (goal.isEmpty()) return null
            return frame.copy(
                goal = goal,
                constraints = frame.constraints.map { oneLine(it).takeSafe(MAX_CONSTRAINT_CHARS) }
                    .filter { it.isNotEmpty() }
                    .take(MAX_CONSTRAINTS),
                options = frame.options.map { oneLine(it).takeSafe(MAX_PICK_CHARS + 2 + MAX_OPTION_CHARS) }
                    .filter { it.isNotEmpty() }
                    .take(MAX_OPTIONS),
                check = frame.check?.let { oneLine(it).takeSafe(MAX_CONSTRAINT_CHARS) }?.takeIf { it.isNotEmpty() },
                pick = frame.pick?.let { oneLine(it).takeSafe(MAX_PICK_CHARS) }?.takeIf { it.isNotEmpty() },
                plausible = frame.plausible.map { oneLine(it).takeSafe(MAX_PICK_CHARS) }
                    .filter { it.isNotEmpty() }
                    .take(3),
                score = frame.score?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
                outcome = frame.outcome?.let { oneLine(it).takeSafe(MAX_OUTCOME_CHARS) },
            )
        }

        /** The most a stored timestamp may run ahead of the phone's clock. */
        internal const val MAX_CLOCK_SKEW_MS = 5L * 60L * 1000L

        /** Words that can point at a decision: [minLength] or more letters, not in [GENERIC_WORDS]. */
        internal fun contentWords(s: String, minLength: Int = 4): Set<String> =
            Regex("[a-z0-9]{$minLength,}").findAll(s.lowercase(Locale.ROOT))
                .map { it.value }
                .filterTo(mutableSetOf()) { it !in GENERIC_WORDS }
    }
}

/** One line, single spaces, trimmed, with no lone surrogate. */
private fun oneLine(s: String): String {
    val flat = s.replace(Regex("[\\r\\n\\u0085\\u2028\\u2029]"), " ")
    val out = StringBuilder(flat.length)
    var i = 0
    while (i < flat.length) {
        val c = flat[i]
        when {
            Character.isHighSurrogate(c) -> {
                if (i + 1 < flat.length && Character.isLowSurrogate(flat[i + 1])) {
                    out.append(c).append(flat[i + 1])
                    i += 2
                } else {
                    i++
                }
            }
            Character.isLowSurrogate(c) -> i++
            else -> {
                out.append(c)
                i++
            }
        }
    }
    return out.toString().trim().replace(Regex("\\s+"), " ")
}

/** The first [max] characters, never cut through a surrogate pair. */
private fun String.takeSafe(max: Int): String {
    if (max <= 0) return ""
    if (length <= max) return this
    val end = if (Character.isHighSurrogate(this[max - 1])) max - 1 else max
    return substring(0, end)
}
