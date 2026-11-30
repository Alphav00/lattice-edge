package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/**
 * Prompt pieces for the on-device engines (Nano, Gemma).
 * SYSTEM messages in the history carry the keyboard's instructions (KEYBOARD_SPEC 2.2:
 * `[SYSTEM(prompt), USER(field text)]`), so they replace the engine's default system prompt.
 * The chat app sends no SYSTEM messages and keeps the default.
 */
object LocalPrompt {
    fun system(history: List<ChatMsg>, default: String): String =
        history.filter { it.role == Role.SYSTEM }.joinToString("\n\n") { it.content }.ifBlank { default }

    /** Nano's single text prompt: system text, then the newest turns that fit in [maxChars]. */
    fun nano(history: List<ChatMsg>, default: String, maxChars: Int): String {
        val turns = ArrayDeque<String>()
        var size = 0
        for (m in history.asReversed()) {
            val line = when (m.role) {
                Role.USER -> "User: ${m.content}"
                Role.ASSISTANT -> "Assistant: ${m.content}"
                else -> continue
            }
            if (size + line.length > maxChars && turns.isNotEmpty()) break
            turns.addFirst(line.take(maxChars)); size += line.length
        }
        return system(history, default) + "\n\n" + turns.joinToString("\n") + "\nAssistant:"
    }
}
