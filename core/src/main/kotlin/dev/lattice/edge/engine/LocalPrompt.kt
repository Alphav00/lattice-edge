package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/**
 * Prompt pieces for the on-device engines (Nano, Gemma, GGUF), and the system order Open WebUI shares.
 * SYSTEM messages in the history carry the keyboard's instructions (KEYBOARD_SPEC 2.2:
 * `[SYSTEM(prompt), USER(field text)]`), so they replace the engine's default system prompt.
 * The chat app sends no SYSTEM messages and keeps the default. LocalPromptTest pins that both
 * engines build their prompt here.
 *
 * A memory block ([ChatMsg.memory], attached by the Router) never replaces anything: it goes after
 * the system text, which is the SYSTEM messages or, when there are none, [default].
 */
object LocalPrompt {
    fun system(history: List<ChatMsg>, default: String): String {
        val base = history.filter { it.role == Role.SYSTEM && !it.memory && it.content.isNotBlank() }
            .joinToString("\n\n") { it.content }.ifBlank { default }
        val memory = history.filter { it.role == Role.SYSTEM && it.memory && it.content.isNotBlank() }
            .joinToString("\n\n") { it.content }
        return if (memory.isEmpty()) base else "$base\n\n$memory"
    }

    /**
     * History for an engine that takes chat messages (Open WebUI). Without a memory block it is
     * returned as is; with one, all system text becomes one leading SYSTEM message in [system]'s
     * order (system messages or [default], then the block), followed by the other turns.
     */
    fun mergeSystem(history: List<ChatMsg>, default: String): List<ChatMsg> {
        if (history.none { it.role == Role.SYSTEM && it.memory }) return history
        return listOf(ChatMsg(Role.SYSTEM, system(history, default))) + history.filter { it.role != Role.SYSTEM }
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
        return sys + "\n\n" + turns.joinToString("\n") + "\nAssistant:"
    }
}
