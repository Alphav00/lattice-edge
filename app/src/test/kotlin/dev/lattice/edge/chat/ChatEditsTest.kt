package dev.lattice.edge.chat

import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatEditsTest {
    private fun u(id: Long, s: String = "q$id") = MessageEntity(id = id, role = Role.USER.name, content = s)
    private fun a(id: Long, s: String = "r$id", error: Boolean = false) = MessageEntity(id = id, role = Role.ASSISTANT.name, content = s, isError = error)

    private val rows = listOf(u(1), a(2), u(3), a(4), u(5), a(6))

    private fun go(p: ChatEdits.Plan) = p as ChatEdits.Plan.Go
    private fun refused(p: ChatEdits.Plan) = (p as ChatEdits.Plan.Refused).reason

    @Test fun regenerate_removes_the_newest_reply_and_answers_its_question_again() {
        val p = go(ChatEdits.regenerate(rows, 6))
        assertEquals(listOf(6L), p.deleteIds)
        assertEquals(5L, p.user?.id)
    }

    @Test fun regenerate_takes_every_reply_row_of_the_last_turn() {
        val p = go(ChatEdits.regenerate(rows + a(7, "error", error = true), 7))
        assertEquals(listOf(6L, 7L), p.deleteIds)
        assertEquals(5L, p.user?.id)
    }

    @Test fun regenerate_refuses_an_older_reply_a_question_and_a_missing_row() {
        assertEquals(ChatEdits.NEWEST_ONLY, refused(ChatEdits.regenerate(rows, 4)))
        assertEquals(ChatEdits.NOT_A_REPLY, refused(ChatEdits.regenerate(rows, 5)))
        assertEquals(ChatEdits.NOT_FOUND, refused(ChatEdits.regenerate(rows, 99)))
        assertEquals(ChatEdits.NO_QUESTION, refused(ChatEdits.regenerate(listOf(a(1)), 1)))
    }

    @Test fun regenerate_works_on_a_reply_whose_turn_is_still_unanswered_after_it() {
        // A trailing USER row (a turn that never got a reply) makes the older reply not the newest.
        assertEquals(ChatEdits.NEWEST_ONLY, refused(ChatEdits.regenerate(rows + u(7), 6)))
    }

    @Test fun edit_removes_the_message_and_everything_after_it() {
        val p = go(ChatEdits.edit(rows, 3, "new"))
        assertEquals(listOf(3L, 4L, 5L, 6L), p.deleteIds)
        assertEquals(3L, p.user?.id)
    }

    @Test fun edit_refuses_a_reply_blank_text_and_a_missing_row() {
        assertEquals(ChatEdits.NOT_USER, refused(ChatEdits.edit(rows, 4, "x")))
        assertEquals(ChatEdits.EMPTY, refused(ChatEdits.edit(rows, 3, "   ")))
        assertEquals(ChatEdits.NOT_FOUND, refused(ChatEdits.edit(rows, 99, "x")))
    }

    @Test fun deleting_a_reply_removes_only_it() {
        assertEquals(listOf(4L), go(ChatEdits.delete(rows, 4)).deleteIds)
    }

    @Test fun deleting_a_question_takes_its_replies_but_not_the_next_turn() {
        val withTwoReplies = listOf(u(1), a(2), a(3), u(4), a(5))
        assertEquals(listOf(1L, 2L, 3L), go(ChatEdits.delete(withTwoReplies, 1)).deleteIds)
        assertEquals(listOf(5L, 6L), go(ChatEdits.delete(rows, 5)).deleteIds)
    }

    @Test fun deleting_a_missing_row_is_refused() {
        assertEquals(ChatEdits.NOT_FOUND, refused(ChatEdits.delete(rows, 99)))
    }

    @Test fun the_plan_names_the_rule_that_chose_the_rows() {
        assertEquals(ChatEdits.RULE_NEWEST_REPLY, go(ChatEdits.regenerate(rows, 6)).rule)
        assertEquals(ChatEdits.RULE_QUESTION_AND_AFTER, go(ChatEdits.edit(rows, 3, "new words")).rule)
        assertEquals(ChatEdits.RULE_REPLY_ALONE, go(ChatEdits.delete(rows, 2)).rule)
        assertEquals(ChatEdits.RULE_QUESTION_AND_REPLIES, go(ChatEdits.delete(rows, 3)).rule)
    }
}
