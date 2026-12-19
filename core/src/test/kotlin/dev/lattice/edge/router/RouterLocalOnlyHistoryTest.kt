package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.screen.LocalOnlyRows
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rows of a screen turn stay on the phone: no Open WebUI request ever carries them (#123). */
class RouterLocalOnlyHistoryTest {
    private class Fake(override val id: EngineId, val fail: Boolean = false) : ChatEngine {
        var calls = 0
        var sent: List<ChatMsg> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++; sent = history
            if (fail) emit(ChatEvent.Error("boom")) else { emit(ChatEvent.Token("ok")); emit(ChatEvent.Done) }
        }
    }

    private val secret = "Your bank code is the thing on screen"
    private val mixed = listOf(
        ChatMsg(Role.SYSTEM, "sys"),
        ChatMsg(Role.USER, "hello"),
        ChatMsg(Role.ASSISTANT, "hi", EngineId.NANO),
        ChatMsg(Role.USER, "what does this say", localOnly = true),
        ChatMsg(Role.ASSISTANT, secret, EngineId.GEMMA, localOnly = true),
        ChatMsg(Role.USER, "and one more thing"),
        ChatMsg(Role.ASSISTANT, "sure", EngineId.NANO),
        ChatMsg(Role.USER, "thanks"),
    )

    private fun rig(nano: Fake = Fake(EngineId.NANO), gemma: Fake = Fake(EngineId.GEMMA)) =
        Triple(Router(listOf(nano, gemma).associateBy { it.id }, { true }, emptyList()), nano, gemma)

    @Test fun on_device_engines_still_see_the_marked_rows() = runTest {
        val (router, _, gemma) = rig(nano = Fake(EngineId.NANO, fail = true))
        router.run(RouteRequest(mixed, mode = RouteMode.LOCAL)).toList()
        assertTrue(gemma.sent.any { it.content == secret })
    }

    // Chi 2026-12-19: an earlier marked row no longer closes the gate for the whole chat; its words are refused
    // per call instead. A marked row in the message being answered still closes it.
    @Test fun an_earlier_marked_row_leaves_the_gate_open_but_guards_its_words() = runTest {
        assertTrue(RouteRequest(mixed).offDeviceToolsAllowed())
        val words = PhoneOnlyWords.from(PhoneOnlyWords.earlierPhoneOnlyRows(mixed))
        assertTrue(words.toString(), "screen" in words && "thing" !in words)
        assertTrue("bank" !in words) // under MIN_WORD
    }

    @Test fun a_marked_row_in_this_message_closes_the_off_device_gate_for_the_turn() = runTest {
        val now = mixed.dropLast(1) + ChatMsg(Role.USER, "thanks", localOnly = true)
        assertFalse(RouteRequest(now).offDeviceToolsAllowed())
        assertTrue(RouteRequest(now.filterNot { it.localOnly }).offDeviceToolsAllowed())
    }

    @Test fun the_fallback_chain_keeps_every_marked_row_on_the_phone() = runTest {
        val (router, nano, gemma) = rig(nano = Fake(EngineId.NANO, fail = true))
        val events = router.run(RouteRequest(mixed)).toList()
        assertEquals(1, nano.calls)
        assertEquals(1, gemma.calls)
        assertTrue(events.filterIsInstance<RouterEvent.FellBack>().single().to.local)
    }

    @Test fun marker_round_trips_through_a_route_reason() {
        assertFalse(LocalOnlyRows.isMarked(null))
        assertFalse(LocalOnlyRows.isMarked("auto; trimmed: 2"))
        val m = LocalOnlyRows.mark("auto; trimmed: 2")
        assertTrue(LocalOnlyRows.isMarked(m))
        assertEquals(m, LocalOnlyRows.mark(m))
        assertTrue(LocalOnlyRows.isMarked(LocalOnlyRows.mark(null)))
    }

    @Test fun taint_rules() {
        assertTrue(LocalOnlyRows.taints(screenTurn = true, historyHadMarked = false))
        assertTrue(LocalOnlyRows.taints(false, historyHadMarked = true))
        assertFalse(LocalOnlyRows.taints(false, false))
    }

    @Test fun screen_turn_error_text_is_hidden() {
        val t = ReplyTracker(hideErrorText = true)
        t.on(RouterEvent.Event(null, ChatEvent.Error("prompt was: $secret")))
        val r = t.finish()
        assertFalse(r.content.contains(secret))
        assertTrue(r.isError)
        assertFalse(ReplyTracker(hideErrorText = true).finish("threw $secret").content.contains(secret))
        val plain = ReplyTracker(); plain.on(RouterEvent.Event(null, ChatEvent.Error("boom")))
        assertTrue(plain.finish().content.contains("boom"))
    }
}
