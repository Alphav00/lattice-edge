package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlin.math.ceil

/**
 * Fits a chat history into an on-device engine's context window (#143).
 *
 * Always kept whole: every SYSTEM message (system header, AGENTS.md, a quick-macro instruction, the
 * memory block) and the last USER message. If those alone are too big, the last USER message keeps
 * its tail; only if still over, the first plain SYSTEM message is cut from its end. The remaining room
 * is filled newest first with whole USER/ASSISTANT turns; the oldest go first, and a reply is never left
 * at the front without the USER message it answered. A turn group that does not fit whole is kept as a
 * tail when at least [MIN_PARTIAL_TOKENS] of room are left. Old turns are dropped, never summarised.
 *
 * Sizes are estimates ([estimate]): no tokenizer is reachable from the on-device runtimes.
 */
object ContextBudget {
    /** Reply room when the chat sets no max tokens. */
    const val DEFAULT_RESERVE = 1024
    const val MIN_RESERVE = 256
    const val MESSAGE_OVERHEAD = 8
    const val MIN_PARTIAL_TOKENS = 200
    /** Tool output handed back to an on-device model is cut to this many characters. */
    const val TOOL_RESULT_MAX_CHARS = 2000
    const val TRUNCATED_SUFFIX = " [truncated]"

    data class Window(val totalTokens: Int, val reserveOutput: Int) {
        /** Room for the prompt: the window less the reply reserve and a 5 % safety margin. */
        val inputBudget: Int get() = (totalTokens - reserveOutput - totalTokens / 20).coerceAtLeast(0)
    }

    data class Fit(
        val history: List<ChatMsg>,
        /** Messages left out entirely. */
        val droppedTurns: Int,
        /** Messages kept only in part (their tail, or the head of a SYSTEM message). */
        val trimmedTurns: Int,
        val trimmedChars: Int,
        val estTokens: Int,
    ) {
        val trimmed: Boolean get() = droppedTurns > 0 || trimmedTurns > 0
        /** The N of the "trimmed: N" route-reason note. */
        val noticeCount: Int get() = droppedTurns + trimmedTurns
    }

    /** Reply reserve: [maxTokens] or [DEFAULT_RESERVE], at least [MIN_RESERVE], at most half of [window]. */
    fun reserveFor(maxTokens: Int?, window: Int): Int =
        (maxTokens ?: DEFAULT_RESERVE).coerceAtLeast(MIN_RESERVE).coerceAtMost(window / 2)

    fun windowFor(totalTokens: Int, maxTokens: Int?): Window = Window(totalTokens, reserveFor(maxTokens, totalTokens))

    /** Conservative token estimate: CJK, Hangul and kana about one token per character, other text 3.5 characters per token. */
    fun estimate(text: String): Int {
        var dense = 0
        var other = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isDense(cp)) dense++ else other++
            i += Character.charCount(cp)
        }
        return dense + ceil(other / 3.5).toInt()
    }

    fun estimate(m: ChatMsg, overhead: Int = MESSAGE_OVERHEAD): Int = estimate(m.content) + overhead

    fun estimate(history: List<ChatMsg>, overhead: Int = MESSAGE_OVERHEAD): Int = history.sumOf { estimate(it, overhead) }

    /** [text] cut to [max] characters plus [TRUNCATED_SUFFIX]; unchanged when it fits. */
    fun capToolResult(text: String, max: Int = TOOL_RESULT_MAX_CHARS): String =
        if (text.length <= max) text else text.take(max) + TRUNCATED_SUFFIX

    fun fit(history: List<ChatMsg>, window: Window, perMessageOverhead: Int = MESSAGE_OVERHEAD): Fit {
        val budget = window.inputBudget
        val total = estimate(history, perMessageOverhead)
        if (total <= budget) return Fit(history, 0, 0, 0, total)

        val lastUser = history.indexOfLast { it.role == Role.USER }
        // Pinned: every SYSTEM message, the last USER message and anything after it.
        val pinned = BooleanArray(history.size) { i -> history[i].role == Role.SYSTEM || (lastUser >= 0 && i >= lastUser) }
        val out = history.toMutableList()
        var trimmedTurns = 0
        var trimmedChars = 0
        var pinnedCost = history.indices.filter { pinned[it] }.sumOf { estimate(history[it], perMessageOverhead) }

        if (pinnedCost > budget && lastUser >= 0) {
            val m = out[lastUser]
            val over = pinnedCost - budget
            val keep = (estimate(m.content) - over).coerceAtLeast(0)
            val tail = tailWithin(m.content, keep)
            if (tail.length < m.content.length) {
                trimmedTurns++
                trimmedChars += m.content.length - tail.length
                out[lastUser] = m.copy(content = tail)
                pinnedCost += estimate(tail) - estimate(m.content)
            }
        }
        if (pinnedCost > budget) {
            val idx = out.indices.firstOrNull { out[it].role == Role.SYSTEM && !out[it].memory }
            if (idx != null) {
                val m = out[idx]
                val keep = (estimate(m.content) - (pinnedCost - budget)).coerceAtLeast(0)
                val head = headWithin(m.content, keep)
                if (head.length < m.content.length) {
                    trimmedTurns++
                    trimmedChars += m.content.length - head.length
                    out[idx] = m.copy(content = head)
                    pinnedCost += estimate(head) - estimate(m.content)
                }
            }
        }

        // Unpinned USER/ASSISTANT turns, in groups: a USER and the replies that follow it.
        val groups = ArrayList<MutableList<Int>>()
        for (i in out.indices) {
            if (pinned[i] || (out[i].role != Role.USER && out[i].role != Role.ASSISTANT)) continue
            if (out[i].role == Role.USER || groups.isEmpty()) groups += mutableListOf(i) else groups.last() += i
        }
        val keep = BooleanArray(out.size) { pinned[it] }
        var room = budget - pinnedCost
        for (g in groups.asReversed()) {
            // A group that starts with a reply has lost its USER message: never put it at the front.
            if (out[g.first()].role != Role.USER) break
            val cost = g.sumOf { estimate(out[it], perMessageOverhead) }
            if (cost <= room) {
                g.forEach { keep[it] = true }
                room -= cost
                continue
            }
            if (room >= MIN_PARTIAL_TOKENS) {
                // Fill from the group's newest message back; the USER message must survive or the group goes.
                var left = room
                val parts = HashMap<Int, String>()
                for (i in g.asReversed()) {
                    val textRoom = left - perMessageOverhead
                    if (textRoom <= 0) break
                    val t = tailWithin(out[i].content, textRoom)
                    if (t.isEmpty()) break
                    parts[i] = t
                    left -= estimate(t) + perMessageOverhead
                }
                if (g.first() in parts) {
                    for ((i, t) in parts) {
                        if (t.length < out[i].content.length) {
                            trimmedTurns++
                            trimmedChars += out[i].content.length - t.length
                            out[i] = out[i].copy(content = t)
                        }
                        keep[i] = true
                    }
                }
            }
            break
        }
        val result = out.filterIndexed { i, _ -> keep[i] }
        val dropped = out.size - result.size
        return Fit(result, dropped, trimmedTurns, trimmedChars, estimate(result, perMessageOverhead))
    }

    /** The longest tail of [text] whose estimate is at most [tokens]. */
    internal fun tailWithin(text: String, tokens: Int): String {
        if (tokens <= 0) return ""
        if (estimate(text) <= tokens) return text
        var dense = 0
        var other = 0
        var start = text.length
        while (start > 0) {
            val prev = text.offsetByCodePoints(start, -1)
            val cp = text.codePointAt(prev)
            val d = if (isDense(cp)) dense + 1 else dense
            val o = if (isDense(cp)) other else other + 1
            if (d + ceil(o / 3.5).toInt() > tokens) break
            dense = d; other = o; start = prev
        }
        return text.substring(start)
    }

    /** The longest head of [text] whose estimate is at most [tokens]. */
    internal fun headWithin(text: String, tokens: Int): String {
        if (tokens <= 0) return ""
        if (estimate(text) <= tokens) return text
        var dense = 0
        var other = 0
        var end = 0
        while (end < text.length) {
            val cp = text.codePointAt(end)
            val d = if (isDense(cp)) dense + 1 else dense
            val o = if (isDense(cp)) other else other + 1
            if (d + ceil(o / 3.5).toInt() > tokens) break
            dense = d; other = o; end += Character.charCount(cp)
        }
        return text.substring(0, end)
    }

    private fun isDense(cp: Int): Boolean {
        val block = Character.UnicodeBlock.of(cp) ?: return false
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B ||
            block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
            block == Character.UnicodeBlock.HIRAGANA ||
            block == Character.UnicodeBlock.KATAKANA ||
            block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
            block == Character.UnicodeBlock.HANGUL_JAMO ||
            block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO ||
            block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
    }
}
