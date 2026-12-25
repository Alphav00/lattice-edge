package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/**
 * Prompt pieces for the on-device engines (Nano, Gemma, GGUF), and the system order they share.
 * SYSTEM messages in the history carry the keyboard's instructions (KEYBOARD_SPEC 2.2:
 * `[SYSTEM(prompt), USER(field text)]`), so they replace the engine's default system prompt.
 * The chat app sends no SYSTEM messages and keeps the default. LocalPromptTest pins that both
 * engines build their prompt here.
 *
 * A memory or screen block ([ChatMsg.isContextBlock], attached by the Router) never replaces anything: it goes after
 * the system text, which is the SYSTEM messages or, when there are none, [default].
 *
 * The on-device engines pass the identity line from Settings as [default]; a blank one means no
 * identity line, so the system text is then only the SYSTEM messages and the memory block, or empty.
 */
object LocalPrompt {
    /** The identity line on-device engines use when Settings has none stored (AppSettings.identityLine). */
    const val DEFAULT_IDENTITY = "You are Lattice Edge, Chi's concise personal assistant."

    /** The plain (non-context, non-blank) SYSTEM messages in [history]. */
    private fun plainSystem(history: List<ChatMsg>): List<ChatMsg> =
        history.filter { it.role == Role.SYSTEM && !it.isContextBlock && it.content.isNotBlank() }

    /** The identity line [system] adds when [history] has no plain SYSTEM message; else "". */
    fun defaultSystem(history: List<ChatMsg>, default: String): String =
        if (plainSystem(history).isEmpty()) default.trim() else ""

    fun system(history: List<ChatMsg>, default: String): String {
        val base = plainSystem(history).joinToString("\n\n") { it.content }.ifBlank { default.trim() }
        val memory = history.filter { it.role == Role.SYSTEM && it.isContextBlock && it.content.isNotBlank() }
            .joinToString("\n\n") { it.content }
        return when {
            memory.isEmpty() -> base
            base.isEmpty() -> memory
            else -> "$base\n\n$memory"
        }
    }

    /**
     * Gemma's system instruction: [base] (from [system]) with [rule] after it when tools are offered.
     * With no tools it is [base] unchanged, which may be empty; with an empty [base] it is [rule] alone.
     */
    fun withToolRule(base: String, rule: String, toolsOffered: Boolean): String = when {
        !toolsOffered -> base
        base.isEmpty() -> rule
        else -> "$base\n\n$rule"
    }

    /**
     * History for an engine that takes chat messages. Without a memory block it is
     * returned as is; with one, all system text becomes one leading SYSTEM message in [system]'s
     * order (system messages or [default], then the block), followed by the other turns.
     * An engine that passes an empty [default] never receives the on-device identity line.
     */
    fun mergeSystem(history: List<ChatMsg>, default: String): List<ChatMsg> {
        if (history.none { it.role == Role.SYSTEM && it.isContextBlock }) return history
        val sys = system(history, default)
        val turns = history.filter { it.role != Role.SYSTEM }
        return if (sys.isEmpty()) turns else listOf(ChatMsg(Role.SYSTEM, sys)) + turns
    }

    /**
     * Nano's single text prompt: system text, then the newest turns that fit in what is left of [maxChars].
     * The turns always get at least half of [maxChars], so very long instructions can't crowd out the text.
     * A turn too long for the budget keeps its end, so long field text loses its oldest part, never its tail
     * (KEYBOARD_SPEC F12). Each turn's joining newline counts against the budget.
     */
    fun nano(history: List<ChatMsg>, default: String, maxChars: Int): String {
        val sys = system(history, default)
        val budget = maxOf(maxChars - sys.length, maxChars / 2)
        val turns = ArrayDeque<String>()
        var size = 0
        for (m in history.asReversed()) {
            val prefix = when (m.role) {
                Role.USER -> "User: "
                Role.ASSISTANT -> "Assistant: "
                else -> continue
            }
            val line = prefix + m.content
            if (size + line.length + 1 > budget && turns.isNotEmpty()) break
            turns.addFirst(
                if (line.length <= budget) line
                else prefix + m.content.takeLast((budget - prefix.length).coerceAtLeast(0))
            )
            size += line.length + 1
        }
        val body = turns.joinToString("\n") + "\nAssistant:"
        return if (sys.isEmpty()) body else sys + "\n\n" + body
    }
}
