package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent

/** Prompt policy for Gemini Nano; the defaults are the values NanoEngine used to hard-code. */
data class NanoPolicy(
    /**
     * System text used when the history carries no SYSTEM message (see [LocalPrompt.system]): the
     * identity line from Settings in the app; blank means none.
     */
    val defaultSystem: String = DEFAULT_SYSTEM,
    /** Nano has a small context: the prompt keeps the newest turns that fit in about this many chars. */
    val maxPromptChars: Int = MAX_PROMPT_CHARS,
) {
    init {
        require(maxPromptChars > 0) { "maxPromptChars must be positive" }
    }

    companion object {
        const val DEFAULT_SYSTEM = LocalPrompt.DEFAULT_IDENTITY
        const val MAX_PROMPT_CHARS = 4_000
        /**
         * Longest turn [LocalPrompt.nano] always keeps whole at [MAX_PROMPT_CHARS]: turns get at least half
         * the budget, less the longest role prefix. The Router skips Nano for a longer turn (PR 249 M2).
         */
        const val MAX_WHOLE_TURN_CHARS = MAX_PROMPT_CHARS / 2 - "Assistant: ".length
    }
}

/** Maps one streamed message of an on-device engine onto the structured [ChatEvent] variants. */
object LocalStream {
    /**
     * Side-channel text (for example a model's thinking channel) becomes [ChatEvent.Thinking], in
     * the order the engine reports its channels; the answer text then becomes [ChatEvent.Token].
     * Empty pieces produce no event.
     */
    fun events(text: String, channels: Map<String, String> = emptyMap()): List<ChatEvent> = buildList {
        for ((_, value) in channels) if (value.isNotEmpty()) add(ChatEvent.Thinking(value))
        if (text.isNotEmpty()) add(ChatEvent.Token(text))
    }
}
