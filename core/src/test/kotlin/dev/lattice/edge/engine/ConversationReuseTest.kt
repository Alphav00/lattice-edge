package dev.lattice.edge.engine

import dev.lattice.edge.engine.ConversationReuse.Decision
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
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
}
