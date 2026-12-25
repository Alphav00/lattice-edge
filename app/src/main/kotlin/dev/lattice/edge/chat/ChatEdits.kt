package dev.lattice.edge.chat

import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.model.Role

/**
 * Which stored rows Regenerate, Edit and Delete touch (UI.2). Pure rules over one session's rows in id
 * order, so they are tested without Room. The repository applies a plan under the same lock as a send.
 *
 * - Regenerate: the newest reply only. The rows after its USER message go; that USER row stays and is
 *   answered again, keeping its marks (private, on-device only).
 * - Edit: a USER message and everything after it go; the edited text is then sent as a new turn that
 *   keeps the old row's marks.
 * - Delete: a reply goes alone; a USER message goes with the replies that answer it (up to the next USER
 *   message), so no reply is left answering a question that is gone.
 */
/** Thrown by ChatRepository's regenerate, edit and delete when [ChatEdits] refuses; [message] is for Chi. */
class EditRefused(reason: String) : IllegalStateException(reason)

object ChatEdits {
    sealed interface Plan {
        /**
         * Delete [deleteIds]; for Regenerate/Edit, then answer [user] (whose marks the new turn keeps).
         * [rule] names the rule that chose the rows, in one word, for the Debug log (#457): the log
         * says why rows went, never their text.
         */
        data class Go(val deleteIds: List<Long>, val user: MessageEntity? = null, val rule: String = "") : Plan
        data class Refused(val reason: String) : Plan
    }

    /** The rule words, for the Debug log: why the rows went, in one word, never their text (#457). */
    const val RULE_NEWEST_REPLY = "newest_reply"
    const val RULE_QUESTION_AND_AFTER = "question_and_after"
    const val RULE_REPLY_ALONE = "reply_alone"
    const val RULE_QUESTION_AND_REPLIES = "question_and_replies"

    const val NOT_FOUND = "That message is gone."
    const val NEWEST_ONLY = "Regenerate works on the newest reply only."
    const val NOT_A_REPLY = "Only a reply can be regenerated."
    const val NO_QUESTION = "That reply has no question to answer again."
    const val NOT_USER = "Only your own messages can be edited."
    const val EMPTY = "An edited message cannot be empty."

    fun regenerate(rows: List<MessageEntity>, replyId: Long): Plan {
        val at = rows.indexOfFirst { it.id == replyId }
        if (at < 0) return Plan.Refused(NOT_FOUND)
        if (rows[at].role != Role.ASSISTANT.name) return Plan.Refused(NOT_A_REPLY)
        // Newest only: no USER message after it (a later reply in the same turn is the same turn).
        if (rows.drop(at + 1).any { it.role == Role.USER.name }) return Plan.Refused(NEWEST_ONLY)
        val userAt = (at - 1 downTo 0).firstOrNull { rows[it].role == Role.USER.name } ?: return Plan.Refused(NO_QUESTION)
        return Plan.Go(rows.drop(userAt + 1).map { it.id }, rows[userAt], RULE_NEWEST_REPLY)
    }

    fun edit(rows: List<MessageEntity>, userId: Long, newText: String): Plan {
        val at = rows.indexOfFirst { it.id == userId }
        if (at < 0) return Plan.Refused(NOT_FOUND)
        if (rows[at].role != Role.USER.name) return Plan.Refused(NOT_USER)
        if (newText.isBlank()) return Plan.Refused(EMPTY)
        return Plan.Go(rows.drop(at).map { it.id }, rows[at], RULE_QUESTION_AND_AFTER)
    }

    fun delete(rows: List<MessageEntity>, id: Long): Plan {
        val at = rows.indexOfFirst { it.id == id }
        if (at < 0) return Plan.Refused(NOT_FOUND)
        if (rows[at].role != Role.USER.name) return Plan.Go(listOf(id), rule = RULE_REPLY_ALONE)
        val end = (at + 1 until rows.size).firstOrNull { rows[it].role == Role.USER.name } ?: rows.size
        return Plan.Go(rows.subList(at, end).map { it.id }, rule = RULE_QUESTION_AND_REPLIES)
    }
}
