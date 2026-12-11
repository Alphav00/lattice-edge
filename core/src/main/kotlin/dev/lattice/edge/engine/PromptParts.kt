package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/** The named parts of a prompt (#144). [key] is the short name used in stats lines. */
enum class PromptPart(val key: String) {
    /** The SYSTEM header: Chi's system prompt (and macro extras when no AGENTS.md is set). */
    SYSTEM("sys"),
    /** The AGENTS.md section of the SYSTEM header, with any macro extras after it. */
    AGENTS("agents"),
    MEMORY("mem"),
    SCREEN("screen"),
    /** Earlier turns: every USER and ASSISTANT message before the last USER one. */
    HISTORY("hist"),
    /** The last USER message. */
    USER("user"),
    /** Tool results. */
    TOOLS("tools"),
    /** Attached images, at [ContextBudget.IMAGE_TOKENS] each. */
    IMAGES("img"),
    ;

    companion object {
        fun ofKey(key: String): PromptPart? = entries.firstOrNull { it.key == key }
    }
}

/** Size of one [PromptPart]: estimated tokens and characters. Numbers only, never text. */
data class PartSize(val tokens: Int, val chars: Int)

/**
 * Splits a fitted history into [PromptPart]s with estimated sizes (#144). Pure. The token sum equals
 * [ContextBudget.estimate] of the same history: each message's per-message overhead goes to its part.
 * The result holds part names and numbers only; no message text is kept.
 */
object PromptParts {
    /** The marker ChatRepository puts before the AGENTS.md text in the SYSTEM header. */
    const val AGENTS_MARKER = "AGENTS.md:\n"

    fun of(history: List<ChatMsg>, overhead: Int = ContextBudget.MESSAGE_OVERHEAD): Map<PromptPart, PartSize> {
        val lastUser = history.indexOfLast { it.role == Role.USER }
        val tokens = HashMap<PromptPart, Int>()
        val chars = HashMap<PromptPart, Int>()
        fun add(p: PromptPart, t: Int, c: Int) {
            tokens[p] = (tokens[p] ?: 0) + t
            chars[p] = (chars[p] ?: 0) + c
        }
        history.forEachIndexed { i, m ->
            val images = m.imageCount
            if (images > 0) add(PromptPart.IMAGES, images * ContextBudget.IMAGE_TOKENS, 0)
            when {
                m.memory -> add(PromptPart.MEMORY, ContextBudget.estimate(m.content) + overhead, m.content.length)
                m.screen -> add(PromptPart.SCREEN, ContextBudget.estimate(m.content) + overhead, m.content.length)
                m.role == Role.SYSTEM -> {
                    val at = m.content.indexOf(AGENTS_MARKER)
                    if (at < 0) {
                        add(PromptPart.SYSTEM, ContextBudget.estimate(m.content) + overhead, m.content.length)
                    } else {
                        val head = m.content.substring(0, at)
                        val tail = m.content.substring(at)
                        // The split keeps the sum: the whole message's estimate is shared out, tail first.
                        val whole = ContextBudget.estimate(m.content) + overhead
                        val agents = ContextBudget.estimate(tail).coerceAtMost(whole)
                        add(PromptPart.AGENTS, agents, tail.length)
                        add(PromptPart.SYSTEM, whole - agents, head.length)
                    }
                }
                m.role == Role.TOOL -> add(PromptPart.TOOLS, ContextBudget.estimate(m.content) + overhead, m.content.length)
                i == lastUser -> add(PromptPart.USER, ContextBudget.estimate(m.content) + overhead, m.content.length)
                else -> add(PromptPart.HISTORY, ContextBudget.estimate(m.content) + overhead, m.content.length)
            }
        }
        return PromptPart.entries.filter { (tokens[it] ?: 0) > 0 || (chars[it] ?: 0) > 0 }
            .associateWith { PartSize(tokens[it] ?: 0, chars[it] ?: 0) }
    }
}
