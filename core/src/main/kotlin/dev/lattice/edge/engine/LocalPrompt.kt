package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/**
 * Prompt pieces for the on-device engines (Nano, Gemma).
 * SYSTEM messages in the history carry the keyboard's instructions (KEYBOARD_SPEC 2.2:
 * `[SYSTEM(prompt), USER(field text)]`), so they replace the engine's default system prompt.
 * The chat app sends no SYSTEM messages and keeps the default. LocalPromptTest pins that both
 * engines build their prompt here.
 */
object LocalPrompt {
    fun system(history: List<ChatMsg>, default: String): String =
        history.filter { it.role == Role.SYSTEM && it.content.isNotBlank() }
            .joinToString("\n\n") { it.content }.ifBlank { default }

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
        return sys + "\n\n" + turns.joinToString("\n") + "\nAssistant:"
    }
}
