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
        val thread = window.joinToString("\n") { m ->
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
            if (currentDraft.isNotBlank()) appendLine("  <current_draft>${esc(currentDraft)}</current_draft>")
            append("</context_envelope>")
        }
    }

    companion object {
        const val DEFAULT_WINDOW = 25
        const val SENDER_MAX = 32

        internal fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        private fun oneLine(s: String): String = s.replace(Regex("\\s+"), " ").trim()
    }
}
