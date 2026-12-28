package dev.lattice.edge.agent

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role

/** How much of a conversation a turn carries, and how much of the rest is kept as a summary. */
data class ConversationPolicy(
    /** Whole exchanges (a USER message and the reply after it) kept verbatim. */
    val maxExchanges: Int = 6,
    /** Character cap for the summary of the exchanges that did not fit. */
    val summaryMaxChars: Int = 800,
    /** Character cap for one line taken from a dropped message. */
    val lineMaxChars: Int = 160,
) {
    init {
        require(maxExchanges >= 0) { "maxExchanges must not be negative" }
        require(summaryMaxChars >= 0) { "summaryMaxChars must not be negative" }
    }
}

/** The turn's conversation: [kept] verbatim, [summary] as one SYSTEM line, and what was left out. */
data class ConversationWindow(
    val kept: List<ChatMsg>,
    val summary: String,
    val dropped: Int,
) {
    /** [kept] with the summary put first as a SYSTEM message, when there is one. */
    fun history(systemPrefix: String = ""): List<ChatMsg> {
        val head = listOfNotNull(
            systemPrefix.takeIf { it.isNotBlank() }?.let { ChatMsg(Role.SYSTEM, it) },
            summary.takeIf { it.isNotBlank() }?.let { ChatMsg(Role.SYSTEM, it, summary = true) },
        )
        return head + kept
    }
}

/**
 * The memory of one chat for one turn, in plain code: the newest exchanges stay word for word, the
 * older ones become one short SYSTEM line. The summary is extractive (the first words of each
 * dropped user message), never a second model run, so it costs no time and cannot invent a fact.
 *
 * An exchange starts at a USER message and holds everything up to the next USER message. A trailing
 * reply without its question is kept with the newest exchange, never on its own.
 */
object ConversationMemory {
    const val SUMMARY_HEADER = "Earlier in this chat (short record, use only if relevant):"

    /** Splits [history] into the exchanges kept whole and the summary of the rest. */
    fun window(history: List<ChatMsg>, policy: ConversationPolicy = ConversationPolicy()): ConversationWindow {
        val exchanges = ArrayList<MutableList<ChatMsg>>()
        for (message in history) {
            if (message.role == Role.USER || exchanges.isEmpty()) exchanges += mutableListOf(message)
            else exchanges.last() += message
        }
        if (exchanges.size <= policy.maxExchanges) return ConversationWindow(history, "", 0)
        val split = exchanges.size - policy.maxExchanges
        val dropped = exchanges.take(split).flatten()
        val kept = exchanges.drop(split).flatten()
        return ConversationWindow(kept, summaryOf(dropped, policy), dropped.size)
    }

    /**
     * One line per dropped exchange: "- User asked: <first words>; you answered: <first words>". Newest
     * exchanges last, cut from the oldest when the cap is reached. Only USER and ASSISTANT messages
     * are summarised: a SYSTEM block or a tool row carries no fact worth repeating.
     */
    fun summaryOf(dropped: List<ChatMsg>, policy: ConversationPolicy = ConversationPolicy()): String {
        if (dropped.isEmpty()) return ""
        val exchanges = ArrayList<MutableList<ChatMsg>>()
        for (message in dropped) {
            if (message.role == Role.USER || exchanges.isEmpty()) exchanges += mutableListOf(message)
            else exchanges.last() += message
        }
        val lines = ArrayList<String>()
        for (exchange in exchanges) {
            val asked = exchange.firstOrNull { it.role == Role.USER }?.content?.trim().orEmpty()
            if (asked.isEmpty()) continue
            val answered = exchange.dropWhile { it !== exchange.first { m -> m.role == Role.USER } }
                .firstOrNull { it.role == Role.ASSISTANT }?.content?.trim().orEmpty()
            val line = buildString {
                append("- User asked: ").append(cut(asked, policy.lineMaxChars))
                if (answered.isNotEmpty()) append("; you answered: ").append(cut(answered, policy.lineMaxChars))
            }
            lines += line
        }
        if (lines.isEmpty()) return ""
        // Keep the newest lines: the oldest are the least likely to matter, and the cap is hard.
        val kept = ArrayList<String>()
        var length = SUMMARY_HEADER.length
        for (line in lines.asReversed()) {
            if (length + 1 + line.length > policy.summaryMaxChars) break
            kept.add(0, line)
            length += 1 + line.length
        }
        return if (kept.isEmpty()) "" else (listOf(SUMMARY_HEADER) + kept).joinToString("\n")
    }

    private fun cut(text: String, max: Int): String {
        val flat = text.replace('\n', ' ').replace('\r', ' ').trim()
        if (flat.length <= max) return flat
        var end = max - 1
        if (end > 0 && flat[end - 1].isHighSurrogate()) end--
        return flat.substring(0, end) + "…"
    }
}
