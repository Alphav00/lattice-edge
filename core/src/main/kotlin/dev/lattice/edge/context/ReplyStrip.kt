package dev.lattice.edge.context

/**
 * crunch-v9 keyboard suggestion strip: reply chips and one action pill for the chat the keyboard is typing in.
 * The model runs at most once per new incoming message ([stamp]); never for a never-AI app, whatever the debug
 * switches say, and never when the newest message is the user's own.
 */
object ReplyStrip {
    fun shouldSuggest(packageName: String, neverAi: Set<String>, envelope: ContextEnvelope): Boolean {
        if (packageName.isBlank() || packageName in neverAi) return false
        val last = envelope.recentMessages.maxByOrNull { it.timestampMs } ?: return false
        return !last.isSelf
    }

    /** Same stamp = same newest message in the same thread: reuse the last decision instead of running again. */
    fun stamp(envelope: ContextEnvelope): String? {
        val last = envelope.recentMessages.maxByOrNull { it.timestampMs } ?: return null
        return envelope.activePackage + "|" + envelope.threadId + "|" + last.timestampMs + "|" + last.text.hashCode()
    }

    /** The pill's label for a router action, or null when there is no pill. */
    fun actionLabel(action: String): String? = when (action) {
        "CREATE_CALENDAR" -> "Add to calendar"
        "COPY_DETAIL" -> "Copy detail"
        RouterDecision.ACTION_DISPATCH_SWARM -> "Send to swarm"
        else -> null
    }
}
