package dev.lattice.edge.engine

import dev.lattice.edge.engine.ConversationReuse.Decision
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationReuseTest {
    private val key = ConversationReuse.Key("chat:1", "/m.litertlm", "GPU", "sys", listOf("get_time"), "opts")
    private val u1 = ChatMsg(Role.USER, "hi")
    private val a1 = ChatMsg(Role.ASSISTANT, "hello")
    private val u2 = ChatMsg(Role.USER, "how are you")
    private val seen = listOf(u1, a1).map(ConversationReuse::fingerprint)
    private val history = listOf(ChatMsg(Role.SYSTEM, "sys"), u1, a1, u2)

    private fun decide(
        liveKey: ConversationReuse.Key? = key,
        liveSeen: List<Long> = seen,
        liveTokens: Int = 100,
        k: ConversationReuse.Key? = key,
        h: List<ChatMsg> = history,
        trimmed: Boolean = false,
        backendOk: Boolean = true,
        budget: Int = 2800,
    ) = ConversationReuse.decide(liveKey, liveSeen, liveTokens, k, h, trimmed, backendOk, budget)

    private fun rebuilt(d: Decision, reason: String) {
        assertTrue("expected rebuild, got $d", d is Decision.Rebuild)
        assertEquals(reason, (d as Decision.Rebuild).reason)
    }

    @Test fun continues_on_exact_prefix_plus_one_user() {
        assertEquals(Decision.Continue(u2), decide())
    }

    @Test fun rebuilds_without_conversation_id() = rebuilt(decide(k = null), "no conversation id")

    @Test fun rebuilds_on_npu() = rebuilt(decide(backendOk = false), "backend rebuilds every turn")

    @Test fun rebuilds_when_trimmed() = rebuilt(decide(trimmed = true), "history trimmed")

    @Test fun rebuilds_without_live_conversation() = rebuilt(decide(liveKey = null, liveSeen = emptyList()), "no live conversation")

    @Test fun rebuilds_on_key_changes() {
        for (changed in listOf(
            key.copy(systemText = "sys + quick macro"),
            key.copy(systemText = "sys + memory"),
            key.copy(tools = emptyList()),
            key.copy(settings = "other"),
            key.copy(model = "/other.litertlm"),
            key.copy(backend = "CPU"),
            key.copy(conversationId = "chat:2"),
        )) rebuilt(decide(k = changed), "settings changed")
    }

    @Test fun rebuilds_when_history_differs() {
        rebuilt(decide(h = listOf(u1, ChatMsg(Role.ASSISTANT, "edited"), u2)), "history changed")
        // An error row was dropped, so the stored turns are fewer than the conversation has seen.
        rebuilt(decide(h = listOf(u1, u2)), "history changed")
    }

    @Test fun rebuilds_when_window_is_full() = rebuilt(decide(liveTokens = 2799), "window full")

    @Test fun rebuilds_when_last_message_is_not_user() =
        rebuilt(decide(h = listOf(u1, a1)), "no new user message")

    @Test fun continues_when_the_new_message_exactly_fills_the_budget() {
        val exact = 2800 - ContextBudget.estimate(u2)
        assertEquals(Decision.Continue(u2), decide(liveTokens = exact))
        rebuilt(decide(liveTokens = exact + 1), "window full")
    }

    @Test fun turn_tokens_count_thinking_text() {
        // MAJOR-3 (PR #194 review): thoughts are decoded into the kept conversation and must count.
        val thoughts = "t".repeat(3_500)
        val without = ConversationReuse.turnTokens(u2, "fine", "")
        assertEquals(without + 1_000, ConversationReuse.turnTokens(u2, "fine", thoughts))
    }

    @Test fun thinking_fills_the_window_and_forces_a_rebuild() {
        val base = 1_500
        val reply = "fine, thanks"
        val thoughts = "t".repeat(7_000)
        val u3 = ChatMsg(Role.USER, "and now?")
        val seen2 = seen + listOf(u2, ChatMsg(Role.ASSISTANT, reply)).map(ConversationReuse::fingerprint)
        val h2 = history + ChatMsg(Role.ASSISTANT, reply) + u3
        // Counting the reply alone would continue.
        val replyOnly = base + ConversationReuse.turnTokens(u2, reply, "")
        assertEquals(Decision.Continue(u3), decide(liveSeen = seen2, liveTokens = replyOnly, h = h2))
        // With the 2,000 tokens of thinking counted, the window is full.
        val withThinking = base + ConversationReuse.turnTokens(u2, reply, thoughts)
        rebuilt(decide(liveSeen = seen2, liveTokens = withThinking, h = h2), "window full")
    }

    private fun keep(
        id: Boolean = true,
        backendOk: Boolean = true,
        trimmed: Boolean = false,
        finished: Boolean = true,
        reply: String = "an answer",
        out: Int = 50,
        cap: Int? = null,
    ) = ConversationReuse.keepAfterTurn(id, backendOk, trimmed, finished, reply, out, cap)

    @Test fun keeps_only_a_conversation_the_next_turn_can_continue() {
        assertTrue(keep())
        assertTrue(keep(cap = 100, out = 89))
        assertFalse(keep(id = false))
        assertFalse(keep(backendOk = false))
        assertFalse(keep(trimmed = true))
        assertFalse(keep(finished = false))
        assertFalse(keep(reply = "  "))
        // A reply at 90 % of the output cap probably stopped at the cap.
        assertFalse(keep(cap = 100, out = 90))
    }
}
