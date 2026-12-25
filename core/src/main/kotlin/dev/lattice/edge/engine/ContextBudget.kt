package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlin.math.ceil

/**
 * Fits a chat history into an on-device engine's context window (#143).
 *
 * The screen block (#123) is the first thing trimmed (head kept; dropped whole if it cannot fit).
 * Otherwise always kept whole: every SYSTEM message (system header, AGENTS.md, a quick-macro instruction, the
 * memory block) and the last USER message. If those alone are too big, the first plain SYSTEM message
 * is cut from its end until the last USER message has up to half the budget; then, if still over, the
 * last USER message keeps its tail (never less than [MIN_USER_TOKENS]); then the SYSTEM message is cut
 * further. The remaining room is filled newest first with whole USER/ASSISTANT turns; the oldest go
 * first, and a reply is never left at the front without the USER message it answered. A turn group that
 * does not fit whole is kept as a tail when at least [MIN_PARTIAL_TOKENS] of room are left. Groups named in
 * `keepFirst` (relevant to the current question, CC.2) are kept whole before that newest-first fill.
 * Old turns are dropped here; the Router may hand a summary of them in as a SYSTEM message (CC.3).
 *
 * An image costs [IMAGE_TOKENS] and is never cut: trimming only shortens text, so a message keeps its images
 * whole or is dropped whole with them. When the pinned messages and their images still exceed the window,
 * [Fit.overBudget] is true; [dev.lattice.edge.vision.ImageInput.gate] keeps that from happening on a normal run.
 *
 * Sizes are estimates ([estimate]) unless the caller passes a real token counter (GGUF, #301).
 */
object ContextBudget {
    /** Reply room when the chat sets no max tokens. */
    const val DEFAULT_RESERVE = 1024
    const val MIN_RESERVE = 256
    const val MESSAGE_OVERHEAD = 8
    /** Fixed estimate for one image (#149): the encoder emits about this many tokens at the 768 px default. */
    const val IMAGE_TOKENS = 280
    const val MIN_PARTIAL_TOKENS = 200
    /** The last USER message keeps at least this much of its tail, however large the SYSTEM messages are. */
    const val MIN_USER_TOKENS = 64
    /** Tool output handed back to an on-device model is cut to this many characters. */
    const val TOOL_RESULT_MAX_CHARS = 2000
    const val TRUNCATED_SUFFIX = " [truncated]"
    /** The two Gemma window rungs (#483): the reduced rung gets smaller fixed-context caps. */
    const val REDUCED_WINDOW_TOKENS = 4_096
    const val FULL_WINDOW_TOKENS = 8_192
    /** Rolling summary text caps (#483): reduced and full windows. */
    const val SUMMARY_MAX_CHARS_REDUCED = 1_600
    const val SUMMARY_MAX_CHARS_FULL = 2_400
    /** systemPrompt plus AGENTS.md header cap (#483): reduced and full windows. */
    const val SYSTEM_HEADER_MAX_CHARS_REDUCED = 2_000
    const val SYSTEM_HEADER_MAX_CHARS_FULL = 4_000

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
        /** The kept history still estimates above the window's input budget: images and pinned text could not be cut further. */
        val overBudget: Boolean = false,
        /** Measured tool-schema tokens subtracted from the input budget before the fit (#483). */
        val toolTokens: Int = 0,
        /** Measured tokens for engine-added system text not in [history] (identity line, tool rule). */
        val systemTokens: Int = 0,
    ) {
        /** The whole assembled prompt: kept messages, active tool schemas and engine-added system text. */
        val totalTokens: Int get() = estTokens + toolTokens + systemTokens
        val trimmed: Boolean get() = droppedTurns > 0 || trimmedTurns > 0
        /** The N of the "trimmed: N" route-reason note. */
        val noticeCount: Int get() = droppedTurns + trimmedTurns
    }

    /** Reply reserve: [maxTokens] or [DEFAULT_RESERVE], at least [MIN_RESERVE], at most half of [window]. */
    fun reserveFor(maxTokens: Int?, window: Int): Int =
        (maxTokens ?: DEFAULT_RESERVE).coerceAtLeast(MIN_RESERVE).coerceAtMost(window / 2)

    /**
     * The reply length to ask the engine for: the user's [maxTokens], at most half of [window], never
     * raised (unlike [reserveFor], whose floor only gives the prompt budget more room). Null leaves the engine's default.
     */
    fun outputCap(maxTokens: Int?, window: Int): Int? = maxTokens?.coerceAtMost(window / 2)?.coerceAtLeast(1)

    fun windowFor(totalTokens: Int, maxTokens: Int?): Window = Window(totalTokens, reserveFor(maxTokens, totalTokens))

    /** True on the reduced window rung (4,096 tokens) or smaller. */
    fun isReduced(window: Window): Boolean = window.totalTokens <= REDUCED_WINDOW_TOKENS

    /** True when [contextTokens] is on the reduced window rung (4,096 tokens) or smaller. */
    fun isReduced(contextTokens: Int?): Boolean = contextTokens != null && contextTokens <= REDUCED_WINDOW_TOKENS

    /** Rolling summary character cap for [window]: 1,600 reduced, 2,400 full. */
    fun summaryMaxChars(window: Window): Int = if (isReduced(window)) SUMMARY_MAX_CHARS_REDUCED else SUMMARY_MAX_CHARS_FULL

    /** systemPrompt plus AGENTS.md character cap for [contextTokens]: 2,000 reduced, 4,000 full. */
    fun systemHeaderMaxChars(contextTokens: Int?): Int =
        if (isReduced(contextTokens)) SYSTEM_HEADER_MAX_CHARS_REDUCED else SYSTEM_HEADER_MAX_CHARS_FULL

    /**
     * The window a local turn fits to: the user cap applied to the loaded engine window.
     * Null when neither is known. Values <= 0 are treated as unknown.
     */
    fun effectiveWindow(contextTokens: Int?, engineWindow: Int?): Int? =
        listOfNotNull(contextTokens?.takeIf { it > 0 }, engineWindow?.takeIf { it > 0 }).minOrNull()

    /** The smallest positive window of the loaded engines ([window] to loaded); null when none is loaded. */
    fun loadedLocalWindow(windows: List<Pair<Int?, Boolean>>): Int? =
        windows.filter { it.second }.mapNotNull { (window, _) -> window?.takeIf { it > 0 } }.minOrNull()

    /** [text] cut to [maxChars] characters (never splitting a surrogate pair), ending in an ellipsis when cut. */
    fun capChars(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        var end = maxChars
        if (Character.isHighSurrogate(text[end - 1])) end -= 1
        return text.substring(0, end).trimEnd() + "…"
    }

    /** A bounded systemPrompt plus AGENTS.md header (#483), so the current user turn is not starved. */
    fun capSystemHeader(text: String, maxChars: Int = SYSTEM_HEADER_MAX_CHARS_FULL): String = capChars(text, maxChars)

    /**
     * Measured tokens for the active tool schemas (#483). The rendered shape mirrors what the engine
     * receives (name, description, params and example), so the fit can subtract it before fitting history.
     */
    fun toolSchemaTokens(tools: List<ToolSpec>, tokenCounter: (String) -> Int? = { null }): Int {
        if (tools.isEmpty()) return 0
        val text = tools.joinToString("\n") { t ->
            buildString {
                append(t.name).append(": ").append(t.description)
                for (p in t.params) {
                    append("\n- ").append(p.name).append(": ").append(p.type.jsonType)
                    if (p.required) append(" required")
                    append(" ").append(p.description)
                }
                t.example?.let { append("\nexample: ").append(it) }
            }
        }
        return tokenCounter(text) ?: estimate(text)
    }

    /** Conservative token estimate: CJK, Hangul, kana, emoji and other symbols about one token per character, other text 3.5 characters per token. */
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

    /** Text, per-message overhead and [IMAGE_TOKENS] for each image the message carries. */
    fun estimate(
        m: ChatMsg,
        overhead: Int = MESSAGE_OVERHEAD,
        tokenCounter: (String) -> Int? = { null },
    ): Int = (tokenCounter(m.content) ?: estimate(m.content)) + overhead + m.imageCount * IMAGE_TOKENS

    fun estimate(
        history: List<ChatMsg>,
        overhead: Int = MESSAGE_OVERHEAD,
        tokenCounter: (String) -> Int? = { null },
    ): Int = history.sumOf { estimate(it, overhead, tokenCounter) }

    /** [text] cut to [max] characters plus [TRUNCATED_SUFFIX]; unchanged when it fits. */
    fun capToolResult(text: String, max: Int = TOOL_RESULT_MAX_CHARS): String {
        if (text.length <= max) return text
        // Never end on half of a surrogate pair.
        val end = if (max > 0 && Character.isHighSurrogate(text[max - 1])) max - 1 else max
        return text.substring(0, end) + TRUNCATED_SUFFIX
    }

    fun fit(
        history: List<ChatMsg>,
        window: Window,
        perMessageOverhead: Int = MESSAGE_OVERHEAD,
        tokenCounter: (String) -> Int? = { null },
        /**
         * CC.2: indices of USER messages whose turn groups are kept first, in this order, when room is short
         * (the groups relevant to the current question, from [ContextPrune.fillOrder]). A listed group is kept
         * only whole; the rest of the room is then filled newest first as before. Empty = newest first only.
         */
        keepFirst: List<Int> = emptyList(),
        /**
         * #483: measured tokens for the active tool schemas. Subtracted from the input budget before the
         * fit, so the assembled prompt (fixed SYSTEM blocks, memory, screen, summary, tool schemas and the
         * kept history) stays at or below [Window.inputBudget]. The SYSTEM blocks in [history] are already
         * pinned and counted inside the remaining budget; the bounds on them are set by their callers.
         */
        toolTokens: Int = 0,
        /**
         * #483: measured tokens for engine-added system text not in [history] (identity line, tool rule).
         * Subtracted from the input budget before the fit, like [toolTokens].
         */
        systemTokens: Int = 0,
    ): Fit {
        // With a real tokenizer every size below is a token count, not an estimate (#301).
        fun est(text: String): Int = tokenCounter(text) ?: estimate(text)
        fun estMsg(m: ChatMsg): Int = estimate(m, perMessageOverhead, tokenCounter)
        val fixedToolTokens = toolTokens.coerceAtLeast(0)
        val fixedSystemTokens = systemTokens.coerceAtLeast(0)
        val budget = (window.inputBudget - fixedToolTokens - fixedSystemTokens).coerceAtLeast(0)
        val total = estimate(history, perMessageOverhead, tokenCounter)
        if (total <= budget) return Fit(history, 0, 0, 0, total, toolTokens = fixedToolTokens, systemTokens = fixedSystemTokens)

        val lastUser = history.indexOfLast { it.role == Role.USER }
        // Pinned: every SYSTEM message, the last USER message and anything after it.
        val pinned = BooleanArray(history.size) { i -> history[i].role == Role.SYSTEM || (lastUser >= 0 && i >= lastUser) }
        val out = history.toMutableList()
        var trimmedTurns = 0
        var trimmedChars = 0
        var pinnedCost = history.indices.filter { pinned[it] }.sumOf { estMsg(history[it]) }

        // Pinned messages cut so far (each counts once in trimmedTurns).
        val cut = HashSet<Int>()
        val sysIdx = out.indices.firstOrNull { out[it].role == Role.SYSTEM && !out[it].isContextBlock }

        // The screen block (#123) is trimmed before anything else: its head stays (the title is on top),
        // and it goes entirely when even that does not fit. Memory and the system header stay whole until then.
        val screenIdx = out.indices.firstOrNull { out[it].role == Role.SYSTEM && out[it].screen }
        if (screenIdx != null && pinnedCost > budget) {
            val m = out[screenIdx]
            val cost = est(m.content)
            val over = pinnedCost - budget
            val head = headWithin(m.content, (cost - over).coerceAtLeast(0), tokenCounter)
            if (head.isEmpty()) {
                // Gone: counted as a dropped message, not a cut one.
                pinned[screenIdx] = false
                pinnedCost -= estMsg(m)
            } else if (head.length < m.content.length) {
                cut += screenIdx
                trimmedChars += m.content.length - head.length
                out[screenIdx] = m.copy(content = head)
                pinnedCost += est(head) - cost
            }
        }

        // Summary context blocks (CC.3, #385) are trimmed before cutting the system prompt header.
        for (i in out.indices) {
            if (pinnedCost <= budget) break
            if (!pinned[i] || out[i].role != Role.SYSTEM || !out[i].summary) continue
            val m = out[i]
            val cost = est(m.content)
            val over = pinnedCost - budget
            val head = headWithin(m.content, (cost - over).coerceAtLeast(0), tokenCounter)
            if (head.isEmpty()) {
                pinned[i] = false
                pinnedCost -= estMsg(m)
            } else if (head.length < m.content.length) {
                cut += i
                trimmedChars += m.content.length - head.length
                out[i] = m.copy(content = head)
                pinnedCost += est(head) - cost
            }
        }

        // Cuts the first plain SYSTEM message from its end until the pinned cost is within budget + [allowance].
        fun cutSystem(allowance: Int) {
            if (sysIdx == null) return
            val over = pinnedCost - budget - allowance
            if (over <= 0) return
            val m = out[sysIdx]
            val cost = est(m.content)
            val head = headWithin(m.content, (cost - over).coerceAtLeast(0), tokenCounter)
            if (head.length < m.content.length) {
                cut += sysIdx
                trimmedChars += m.content.length - head.length
                out[sysIdx] = m.copy(content = head)
                pinnedCost += est(head) - cost
            }
        }

        if (pinnedCost > budget && lastUser >= 0) {
            // The question is guaranteed up to half the budget: a long system prompt gives way first.
            val userEst = est(out[lastUser].content)
            val userFloor = minOf(userEst, budget / 2)
            cutSystem(allowance = userEst - userFloor)
            if (pinnedCost > budget) {
                val m = out[lastUser]
                val over = pinnedCost - budget
                // Never an empty question: at least [MIN_USER_TOKENS] of its tail stay.
                val keep = (userEst - over).coerceAtLeast(minOf(userEst, MIN_USER_TOKENS))
                val tail = tailWithin(m.content, keep, tokenCounter)
                if (tail.length < m.content.length) {
                    cut += lastUser
                    trimmedChars += m.content.length - tail.length
                    out[lastUser] = m.copy(content = tail)
                    pinnedCost += est(tail) - userEst
                }
            }
        }
        if (pinnedCost > budget) cutSystem(allowance = 0)
        trimmedTurns += cut.size

        // Unpinned USER/ASSISTANT turns, in groups: a USER and the replies that follow it.
        val groups = ArrayList<MutableList<Int>>()
        for (i in out.indices) {
            if (pinned[i] || (out[i].role != Role.USER && out[i].role != Role.ASSISTANT)) continue
            if (out[i].role == Role.USER || groups.isEmpty()) groups += mutableListOf(i) else groups.last() += i
        }
        val keep = BooleanArray(out.size) { pinned[it] }
        var room = budget - pinnedCost
        if (keepFirst.isNotEmpty()) {
            val byFirst = groups.associateBy { it.first() }
            for (first in keepFirst) {
                val g = byFirst[first] ?: continue
                if (out[first].role != Role.USER || keep[first]) continue
                val cost = g.sumOf { estMsg(out[it]) }
                if (cost <= room) {
                    g.forEach { keep[it] = true }
                    room -= cost
                }
            }
        }
        for (g in groups.asReversed()) {
            // Already kept as relevant (CC.2): its room is spent, move on to the next newest.
            if (keep[g.first()]) continue
            // A group that starts with a reply has lost its USER message: never put it at the front.
            if (out[g.first()].role != Role.USER) break
            val cost = g.sumOf { estMsg(out[it]) }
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
                    val t = tailWithin(out[i].content, textRoom, tokenCounter)
                    if (t.isEmpty()) break
                    // The cut is sized with the counter; this is the last guard.
                    val tCost = est(t)
                    if (tCost + perMessageOverhead > left) break
                    parts[i] = t
                    left -= tCost + perMessageOverhead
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
        val finalEst = estimate(result, perMessageOverhead, tokenCounter)
        return Fit(
            result, dropped, trimmedTurns, trimmedChars, finalEst,
            overBudget = finalEst > budget, toolTokens = fixedToolTokens, systemTokens = fixedSystemTokens,
        )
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

    /**
     * The longest tail of [text] the counter accepts for [allowance] tokens.
     *
     * The character estimate proposes the cut and the counter decides (#305). When the tokenizer
     * counts more than the estimate (emoji, base64), the estimate's cut is too long, so the tail is
     * shortened until the counter says it fits: a fit that measured its budget in tokens must not
     * keep text that budget cannot hold. The estimate's cut is kept when the counter cannot answer.
     */
    internal fun tailWithin(text: String, allowance: Int, tokenCounter: (String) -> Int?): String {
        val proposed = tailWithin(text, allowance)
        val counter = tokenCounter
        val real = counter(proposed) ?: return proposed
        if (real <= allowance) return proposed
        // The longest suffix the counter accepts. An empty suffix always fits.
        var lo = 0
        var hi = proposed.length
        while (hi - lo > 1) {
            val mid = lo + (hi - lo) / 2
            val suffix = proposed.substring(cutAfter(proposed, proposed.length - mid))
            val count = counter(suffix) ?: return proposed
            if (count <= allowance) lo = mid else hi = mid
        }
        return proposed.substring(cutAfter(proposed, proposed.length - lo))
    }

    /**
     * The longest head of [text] the counter accepts for [allowance] tokens. The counter decides,
     * like [tailWithin]: the character estimate only proposes the cut (#305).
     */
    internal fun headWithin(text: String, allowance: Int, tokenCounter: (String) -> Int?): String {
        val proposed = headWithin(text, allowance)
        val counter = tokenCounter
        val real = counter(proposed) ?: return proposed
        if (real <= allowance) return proposed
        // The longest prefix the counter accepts. An empty prefix always fits.
        var lo = 0
        var hi = proposed.length
        while (hi - lo > 1) {
            val mid = lo + (hi - lo) / 2
            val cut = cutBefore(proposed, mid)
            if (cut <= lo) {
                hi = mid
                continue
            }
            val count = counter(proposed.substring(0, cut)) ?: return proposed
            if (count <= allowance) lo = cut else hi = cut
        }
        return proposed.substring(0, lo)
    }

    /** [length] moved back so it never splits a surrogate pair. */
    private fun cutBefore(text: String, length: Int): Int {
        if (length <= 0 || length >= text.length) return length
        return if (Character.isHighSurrogate(text[length - 1])) length - 1 else length
    }

    /** [index] moved forward so it never splits a surrogate pair. */
    private fun cutAfter(text: String, index: Int): Int {
        if (index <= 0 || index >= text.length) return index
        return if (Character.isLowSurrogate(text[index])) index + 1 else index
    }

    private fun isDense(cp: Int): Boolean {
        // Emoji and other symbols (and anything outside the BMP) cost Gemma at least a token each.
        if (cp > 0xFFFF || Character.getType(cp) == Character.OTHER_SYMBOL.toInt()) return true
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
