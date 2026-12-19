package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import java.security.MessageDigest

/**
 * CC.3: summaries of old turns that no longer fit, so a long chat keeps their gist instead of losing them.
 *
 * Old turn groups are cut into fixed blocks of [BLOCK_GROUPS] from the start of the chat, so a block's
 * content (and its key) stays the same as the chat grows. A block is summarised only once ALL its groups
 * were left out of a fit, and never during the turn: [blocksToSummarise] names the work, the caller runs it
 * after the reply (off the turn's critical path, on a model that does not compete with the chat engine) and
 * stores the result with [remember]. A later turn hands the stored summaries in through [summaryMessage], a
 * SYSTEM context block the fit keeps pinned and the chat marks as a summary.
 *
 * Pure: no model, no Android, no I/O. The text never leaves the phone: the summariser is on-device by contract.
 */
class ContextCompressor(private val maxEntries: Int = 64) {
    /** One block of old turn groups: its key and the messages in it. */
    data class Block(val key: String, val messages: List<ChatMsg>, val groups: Int)

    private val summaries = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > maxEntries
    }

    /** The full blocks of [history]'s older turn groups (before the last USER message), oldest first. */
    fun blocks(history: List<ChatMsg>): List<Block> {
        val groups = ContextPrune.candidates(history)
        return groups.chunked(BLOCK_GROUPS).filter { it.size == BLOCK_GROUPS }.map { chunk ->
            val msgs = chunk.flatMap { g -> g.indices.map { history[it] } }
            Block(keyOf(msgs), msgs, chunk.size)
        }
    }

    /**
     * Blocks of [history] that the fit left out completely ([kept] is the fitted history) and that have no
     * summary yet: the work to run after this turn.
     */
    fun blocksToSummarise(history: List<ChatMsg>, kept: List<ChatMsg>): List<Block> {
        val keptSet = kept.toHashSet()
        return blocks(history).filter { b -> b.messages.none { it in keptSet } && synchronized(summaries) { b.key !in summaries } }
    }

    fun remember(block: Block, summary: String) {
        val clean = summary.trim()
        if (clean.isEmpty()) return
        synchronized(summaries) { summaries[block.key] = clean.take(MAX_SUMMARY_CHARS) }
    }

    /**
     * The SYSTEM message with the stored summaries of [history]'s blocks, oldest first, or null when none is
     * stored. At most [maxChars] of summary text: the newest blocks win when they do not all fit.
     */
    fun summaryMessage(history: List<ChatMsg>, maxChars: Int): Pair<ChatMsg, Int>? {
        val found = blocks(history).mapNotNull { b -> synchronized(summaries) { summaries[b.key] }?.let { b to it } }
        if (found.isEmpty() || maxChars <= 0) return null
        val picked = ArrayList<Pair<Block, String>>()
        var used = 0
        for (p in found.asReversed()) {
            if (used + p.second.length > maxChars) break
            picked += p
            used += p.second.length
        }
        if (picked.isEmpty()) return null
        picked.reverse()
        val exchanges = picked.sumOf { it.first.groups }
        val text = buildString {
            append(SUMMARY_HEADER).append(" (").append(exchanges).append(" older exchanges, summarised on this phone; ")
            append("the full messages are still in the chat but not in this prompt):")
            for ((_, s) in picked) append("\n- ").append(s.replace('\n', ' '))
        }
        return ChatMsg(Role.SYSTEM, text, summary = true) to exchanges
    }

    /** [history] with [summary] inserted after the leading SYSTEM messages. */
    fun withSummary(history: List<ChatMsg>, summary: ChatMsg): List<ChatMsg> {
        val at = history.indexOfFirst { it.role != Role.SYSTEM }.let { if (it < 0) history.size else it }
        return history.subList(0, at) + summary + history.subList(at, history.size)
    }

    companion object {
        /** Old turn groups per summarised block. */
        const val BLOCK_GROUPS = 6
        /** Each message is cut to this in the summary prompt, so a block stays inside Gemini Nano's input. */
        const val PROMPT_CHARS_PER_MESSAGE = 400
        /** One block's summary is cut to this length. */
        const val MAX_SUMMARY_CHARS = 600

        /** Output tokens a summary may use: [MAX_SUMMARY_CHARS] at about 4 characters a token, with room to spare. */
        const val SUMMARY_TOKENS = 200
        /** First words of the summary block; the chat and the debug log recognise it by this. */
        const val SUMMARY_HEADER = "Earlier in this conversation"

        /** The instruction given to the on-device summariser for one block. */
        fun prompt(block: Block): String = buildString {
            append("Summarise this part of an earlier conversation in at most 3 short sentences. ")
            append("Keep every fact the user stated (names, numbers, codes, dates, places, preferences) exactly as written. ")
            append("Write only the summary.\n\n")
            for (m in block.messages) append(if (m.role == Role.USER) "User: " else "Assistant: ").append(m.content.take(PROMPT_CHARS_PER_MESSAGE)).append('\n')
        }

        fun keyOf(messages: List<ChatMsg>): String {
            val md = MessageDigest.getInstance("SHA-256")
            for (m in messages) {
                md.update(m.role.name.toByteArray())
                md.update(0)
                md.update(m.content.toByteArray())
                md.update(0)
            }
            return md.digest().take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
