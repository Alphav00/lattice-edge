package dev.lattice.edge.ui

import dev.lattice.edge.chat.RetryGate
import dev.lattice.edge.chat.userTurnBefore
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.memory.EmojiKey
import dev.lattice.edge.memory.EmojiLexicon
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReactionPaletteTest {
    private val heart = "\u2764"
    private val fire = "\uD83D\uDD25"
    private val unicorn = "\uD83E\uDD84"

    @Test fun defaults_come_first_then_lexicon_by_use() {
        val p = reactionPalette(listOf(heart, fire, unicorn, EmojiLexicon.DEFAULT_EMOJIS[0]), mapOf(unicorn to 3, fire to 1))
        // Lexicon keys carry no variation selector; the row shows them with U+FE0F.
        assertEquals(EmojiLexicon.DEFAULT_EMOJIS + listOf(unicorn, fire, heart).map(EmojiKey::display), p)
    }

    @Test fun palette_is_capped() {
        val many = (0 until 20).map { String(Character.toChars(0x1F600 + it)) }
        assertEquals(8, reactionPalette(many, emptyMap()).size)
    }

    private fun msg(id: Long, role: Role, text: String) = MessageEntity(id = id, role = role.name, content = text, sessionId = 1)

    @Test fun retry_resends_the_user_turn_before_the_reply() {
        val rows = listOf(
            msg(1, Role.USER, "first"), msg(2, Role.ASSISTANT, "a1"),
            msg(3, Role.USER, "second"), msg(4, Role.ASSISTANT, "a2"),
        )
        assertEquals("first", userTurnBefore(rows, 2))
        assertEquals("second", userTurnBefore(rows, 4))
        assertNull(userTurnBefore(rows, 1))
        assertNull(userTurnBefore(rows, 99))
        assertNull(userTurnBefore(listOf(msg(5, Role.ASSISTANT, "only")), 5))
    }

    private val chat = listOf(
        msg(1, Role.USER, "first"), msg(2, Role.ASSISTANT, "a1"),
        msg(3, Role.USER, "second"), msg(4, Role.ASSISTANT, "a2"),
    )

    @Test fun retry_is_only_offered_on_the_newest_reply_while_nothing_streams() {
        val gate = RetryGate()
        assertEquals(RetryGate.Decision.Blocked(RetryGate.NEWEST_ONLY), gate.tryRetry(chat, 2, streaming = false))
        assertEquals(RetryGate.Decision.Blocked(RetryGate.WAIT), gate.tryRetry(chat, 4, streaming = true))
        // The newest reply re-sends the last user turn.
        assertEquals(RetryGate.Decision.Go("second"), gate.tryRetry(chat, 4, streaming = false))
    }

    @Test fun retry_never_doubles_a_turn() {
        val gate = RetryGate()
        assertEquals(RetryGate.Decision.Go("second"), gate.tryRetry(chat, 4, streaming = false))
        // A second tap before the first retry's reply starts streaming is dropped.
        assertEquals(RetryGate.Decision.Blocked(RetryGate.WAIT), gate.tryRetry(chat, 4, streaming = false))
        gate.end()
        // A Send in flight blocks a Retry too, until it returns.
        gate.beginSend()
        assertEquals(RetryGate.Decision.Blocked(RetryGate.WAIT), gate.tryRetry(chat, 4, streaming = false))
        gate.end()
        assertEquals(RetryGate.Decision.Go("second"), gate.tryRetry(chat, 4, streaming = false))
        gate.end()
        // An extra end never lets two retries through.
        gate.end()
        assertEquals(RetryGate.Decision.Go("second"), gate.tryRetry(chat, 4, streaming = false))
        assertEquals(RetryGate.Decision.Blocked(RetryGate.WAIT), gate.tryRetry(chat, 4, streaming = false))
    }

    @Test fun explain_uses_the_retry_gate_and_sends_a_fixed_turn() {
        val gate = RetryGate()
        assertEquals(RetryGate.Decision.Blocked(RetryGate.NEWEST_ONLY), gate.tryExplain(chat, 2, streaming = false))
        assertEquals(RetryGate.Decision.Blocked(RetryGate.WAIT), gate.tryExplain(chat, 4, streaming = true))
        assertEquals(RetryGate.Decision.Go(RetryGate.EXPLAIN_PROMPT), gate.tryExplain(chat, 4, streaming = false))
        assertEquals("Explain your last answer.", RetryGate.EXPLAIN_PROMPT)
        // One turn at a time: a Retry or a second Explain waits.
        assertEquals(RetryGate.Decision.Blocked(RetryGate.WAIT), gate.tryRetry(chat, 4, streaming = false))
        assertEquals(RetryGate.Decision.Blocked(RetryGate.WAIT), gate.tryExplain(chat, 4, streaming = false))
        gate.end()
        assertEquals(RetryGate.Decision.Go("second"), gate.tryRetry(chat, 4, streaming = false))
    }
}
