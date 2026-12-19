package dev.lattice.edge.context

import dev.lattice.edge.engine.ContextBudget

/** What the router is asked to do for a conversation. */
enum class OperatingMode { CHIEF_OF_STAFF, SECRETARY }

/** One chat message as a caller read it, before any gate or masking. */
data class ThreadMessage(val sender: String, val text: String, val timestampMs: Long, val isSelf: Boolean)

/** The text field in focus. [inputType] and [imeOptions] are the EditorInfo values; 0 counts as sensitive (Gate 0). */
data class DraftField(val text: String, val inputType: Int, val imeOptions: Int = 0)

/**
 * Everything a caller read, unmasked. It can only become prompt text through [ContextGate.prepare].
 * [userIntent] is an instruction the user gave Lattice Edge. Never fill it from a message or a notification.
 */
data class RawContext(
    val hostPackage: String?,
    val messages: List<ThreadMessage> = emptyList(),
    val draft: DraftField? = null,
    val userIntent: String = "",
    val mode: OperatingMode = OperatingMode.CHIEF_OF_STAFF,
)

/**
 * Gated, masked context for one on-device run. The constructor is internal and there is no `copy`, so
 * callers outside `:core` get one only from [ContextGate.prepare]. Not a data class, so it never prints its text.
 *
 * The user's own words ([userIntent], [currentDraft]) and other people's words ([recentMessages]) stay in
 * separate fields and separate prompt sections.
 */
class ContextEnvelope internal constructor(
    val hostPackage: String,
    val recentMessages: List<ThreadMessage>,
    val currentDraft: String,
    val userIntent: String,
    val mode: OperatingMode,
) {
    /**
     * The prompt's user turn. Every value is escaped, so no text can close or open a section.
     * The oldest messages are left out when the whole would pass [PROMPT_MAX_TOKENS].
     */
    fun toPromptPayload(): String {
        val lines = ArrayDeque<String>()
        var left = PROMPT_MAX_TOKENS - ContextBudget.estimate(payload(emptyList()))
        for (m in recentMessages.asReversed()) {
            val line = messageLine(m)
            left -= ContextBudget.estimate(line)
            if (left < 0) break
            lines.addFirst(line)
        }
        return payload(lines)
    }

    private fun messageLine(m: ThreadMessage): String = buildString {
        // "from" is ours; the name is the other app's, so a contact called "self" can't pass for the user.
        append("    <msg from=\"").append(if (m.isSelf) "self" else "other").append('"')
        if (!m.isSelf) append(" name=\"").append(escape(m.sender)).append('"')
        append(" ts=\"").append(m.timestampMs).append("\">").append(escape(m.text)).append("</msg>\n")
    }

    private fun payload(messages: Collection<String>): String = buildString {
        append("<mode>").append(mode.name).append("</mode>\n")
        if (userIntent.isNotEmpty()) append("<user_intent>").append(escape(userIntent)).append("</user_intent>\n")
        append("<app_data>\n")
        append("  <app>").append(escape(hostPackage)).append("</app>\n")
        append("  <untrusted_messages>\n")
        messages.forEach { append(it) }
        append("  </untrusted_messages>\n")
        if (currentDraft.isNotEmpty()) append("  <current_draft>").append(escape(currentDraft)).append("</current_draft>\n")
        append("</app_data>")
    }

    companion object {
        /** Estimated tokens. With the instruction and a reply it fits the smallest window a local engine loads (4096). */
        const val PROMPT_MAX_TOKENS = 3_000

        internal fun escape(s: String): String = buildString(s.length) {
            for (c in s) when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }
}
