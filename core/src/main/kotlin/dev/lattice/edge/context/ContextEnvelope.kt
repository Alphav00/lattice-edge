package dev.lattice.edge.context

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Phase 1 shared contract (Chi 2026-12-19, hackathon "Phone-to-PC agent swarm"): one envelope for what the phone
 * knows about the conversation in front of the user. The keyboard, the local router and the PC swarm bridge all
 * read this shape.
 */
@Serializable
enum class OperatingMode {
    @SerialName("CHIEF_OF_STAFF") CHIEF_OF_STAFF,
    @SerialName("SECRETARY") SECRETARY,
    @SerialName("SWARM_DISPATCH") SWARM_DISPATCH,
}

@Serializable
enum class MessageSource { NOTIFICATION, ACCESSIBILITY_DELTA }

@Serializable
data class ThreadMessage(
    val sender: String,
    val text: String,
    val timestampMs: Long,
    val isSelf: Boolean,
    val source: MessageSource = MessageSource.NOTIFICATION,
)

@Serializable
data class ContextEnvelope(
    val activePackage: String,
    val threadId: String,
    val recentMessages: List<ThreadMessage>,
    val currentDraft: String = "",
    val mode: OperatingMode = OperatingMode.CHIEF_OF_STAFF,
) {
    /**
     * The envelope as prompt text. Inbound chat text is untrusted: it sits inside its own tag, and every angle
     * bracket in it (and in the app, thread and draft) is escaped, so a message cannot close the tag and speak as
     * the system.
     */
    fun toPromptPayload(maxMessages: Int = DEFAULT_WINDOW): String {
        val window = recentMessages.sortedBy { it.timestampMs }.takeLast(maxMessages.coerceAtLeast(0))
        val full = renderPayload(window, currentDraft)
        if (mode != OperatingMode.SECRETARY || full.length <= SECRETARY_MAX_PAYLOAD_CHARS) return full
        // #483: Secretary envelope hard total cap. Keep the newest messages, drop the oldest; when the
        // newest one alone is too large, trim its text, and trim the draft to fit what is left.
        val cap = SECRETARY_MAX_PAYLOAD_CHARS
        val kept = ArrayList<ThreadMessage>()
        for (m in window.asReversed()) {
            val candidate = listOf(m) + kept
            if (renderPayload(candidate, "").length <= cap) kept.add(0, m) else break
        }
        if (kept.isEmpty() && window.isNotEmpty()) {
            val newest = window.last()
            val room = cap - renderPayload(listOf(newest.copy(text = "")), "").length
            val trimmed = textWithin(oneLine(newest.text), room)
            if (trimmed.isNotEmpty()) kept.add(newest.copy(text = trimmed))
        }
        val noDraft = renderPayload(kept, "")
        val draft = if (currentDraft.isNotBlank() && noDraft.length < cap) {
            val overhead = "  <current_draft></current_draft>\n".length
            textWithin(currentDraft, cap - noDraft.length - overhead)
        } else ""
        val out = renderPayload(kept, draft)
        return if (out.length <= cap) out else noDraft.take(cap)
    }

    private fun renderPayload(messages: List<ThreadMessage>, draft: String): String {
        val thread = messages.joinToString("\n") { m ->
            val role = if (m.isSelf) "SELF" else oneLine(m.sender).take(SENDER_MAX)
            "[${esc(role)} @ ${m.timestampMs}]: ${esc(oneLine(m.text))}"
        }
        return buildString {
            appendLine("<context_envelope>")
            appendLine("  <app>${esc(activePackage)}</app>")
            appendLine("  <thread_id>${esc(threadId)}</thread_id>")
            appendLine("  <mode>${mode.name}</mode>")
            appendLine("  <untrusted_thread_history>")
            if (thread.isNotEmpty()) appendLine(thread)
            appendLine("  </untrusted_thread_history>")
            if (draft.isNotBlank()) appendLine("  <current_draft>${esc(draft)}</current_draft>")
            append("</context_envelope>")
        }
    }

    /** The longest head of [text] whose escaped length is at most [maxEscaped] characters. */
    private fun textWithin(text: String, maxEscaped: Int): String {
        if (maxEscaped <= 0) return ""
        if (esc(text).length <= maxEscaped) return text
        var end = 0
        while (end < text.length) {
            val next = end + Character.charCount(text.codePointAt(end))
            if (esc(text.substring(0, next)).length > maxEscaped) break
            end = next
        }
        return text.substring(0, end)
    }

    companion object {
        const val DEFAULT_WINDOW = 25
        const val SENDER_MAX = 32
        /** Hard total character cap for the Secretary envelope payload (#483). */
        const val SECRETARY_MAX_PAYLOAD_CHARS = 4_000

        internal fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        private fun oneLine(s: String): String = s.replace(Regex("\\s+"), " ").trim()
    }
}
