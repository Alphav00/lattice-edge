package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.vision.ImageInput

/**
 * Whether an on-device engine may send only the new USER message to the conversation it kept from
 * the previous turn, or must build a new one from the whole (fitted) history (#142).
 *
 * Continue only when: the turn has a conversation id, the backend allows reuse (NPU rebuilds every
 * turn), nothing was trimmed by [ContextBudget] this turn, the [Key] (model, backend, system text,
 * tools, generation settings, conversation id) is unchanged, the history's USER/ASSISTANT turns are
 * exactly the turns the live conversation has seen plus one new USER message, and the window still
 * has room. Anything else rebuilds, so a wrong guess costs time, never a wrong prompt.
 */
object ConversationReuse {
    data class Key(
        val conversationId: String,
        val model: String,
        val backend: String,
        val systemText: String,
        val tools: List<String>,
        val settings: String,
        /** Speculative decoding mode applied to the loaded engine (#148); a change rebuilds. */
        val speculative: SpeculativeMode = SpeculativeMode.OFF,
    )

    sealed interface Decision {
        data class Continue(val newUser: ChatMsg) : Decision
        data class Rebuild(val reason: String) : Decision
    }

    /** The turns a conversation holds: USER and ASSISTANT messages, in order. */
    fun turns(history: List<ChatMsg>): List<ChatMsg> = history.filter { it.role == Role.USER || it.role == Role.ASSISTANT }

    fun fingerprint(m: ChatMsg): Long {
        val base = (m.role.ordinal.toLong() shl 56) xor (m.content.length.toLong() shl 32) xor (m.content.hashCode().toLong() and 0xffffffffL)
        if (m.attachments.isEmpty()) return base
        // Attachment ids are part of the fingerprint (#149): the same text with another image is another turn.
        return base xor (m.attachments.map { it.id }.hashCode().toLong() * 0x9E3779B97F4A7C15uL.toLong())
    }

    /**
     * [liveKey]/[liveSeen]/[liveTokens]: the kept conversation (null key when there is none) and the
     * estimated tokens it holds. [key] null means the turn has no conversation id (keyboard): never reuse.
     * [inputBudget]: the window's room for input ([ContextBudget.Window.inputBudget]).
     */
    fun decide(
        liveKey: Key?,
        liveSeen: List<Long>,
        liveTokens: Int,
        key: Key?,
        history: List<ChatMsg>,
        trimmed: Boolean,
        backendAllowsReuse: Boolean,
        inputBudget: Int,
    ): Decision {
        if (key == null) return Decision.Rebuild("no conversation id")
        if (!backendAllowsReuse) return Decision.Rebuild("backend rebuilds every turn")
        if (trimmed) return Decision.Rebuild("history trimmed")
        if (liveKey == null) return Decision.Rebuild("no live conversation")
        if (liveKey != key) return Decision.Rebuild("settings changed")
        val t = turns(history)
        val newUser = t.lastOrNull()?.takeIf { it.role == Role.USER } ?: return Decision.Rebuild("no new user message")
        // Never reuse a conversation once the history holds an image (#149). Replayed history counts too:
        // ImageInput.replay clears attachments but leaves its marker in the text, so either one trips this.
        if (t.any { ImageInput.holdsImage(it) }) return Decision.Rebuild("history holds an image")
        if (t.size != liveSeen.size + 1) return Decision.Rebuild("history changed")
        for (i in liveSeen.indices) if (fingerprint(t[i]) != liveSeen[i]) return Decision.Rebuild("history changed")
        if (liveTokens + ContextBudget.estimate(newUser) > inputBudget) return Decision.Rebuild("window full")
        return Decision.Continue(newUser)
    }

    /**
     * Estimated tokens one finished turn adds to a kept conversation: the USER message, the reply and
     * the thinking text the model decoded. The kept conversation's cache holds the thoughts too, so
     * leaving them out would let the window fill unseen while thinking is on.
     */
    fun turnTokens(user: ChatMsg, reply: String, thinking: String): Int =
        ContextBudget.estimate(user) + ContextBudget.estimate(ChatMsg(Role.ASSISTANT, reply)) +
            (if (thinking.isEmpty()) 0 else ContextBudget.estimate(thinking))

    /**
     * Whether to keep the conversation for the chat's next turn. Only one that the next turn could
     * continue is kept: a clean finish with a visible reply, a conversation id, a backend that allows
     * reuse and an untrimmed history. A reply whose estimated output ([outputTokens]: reply plus
     * thinking) reached 90 % of [outputCap] probably stopped at the cap, so it is not kept either.
     */
    fun keepAfterTurn(
        hasConversationId: Boolean,
        backendAllowsReuse: Boolean,
        trimmed: Boolean,
        finished: Boolean,
        reply: String,
        outputTokens: Int,
        outputCap: Int?,
        /**
         * The turn carried an image (#149): its conversation is never kept. Pass [ImageInput.isImageTurn] of the
         * history as the turn arrived, before [ImageInput.replay]; the default only keeps older callers compiling.
         */
        hadImages: Boolean = false,
    ): Boolean {
        if (hadImages) return false
        if (!hasConversationId || !backendAllowsReuse || trimmed || !finished || reply.isBlank()) return false
        if (outputCap != null && outputTokens.toLong() * 10 >= outputCap.toLong() * 9) return false
        return true
    }
}
