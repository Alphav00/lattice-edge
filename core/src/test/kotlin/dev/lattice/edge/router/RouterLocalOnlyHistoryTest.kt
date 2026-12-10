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
        ChatMsg(Role.ASSISTANT, "hi", EngineId.OWUI),
        ChatMsg(Role.USER, "what does this say", localOnly = true),
        ChatMsg(Role.ASSISTANT, secret, EngineId.GEMMA, localOnly = true),
        ChatMsg(Role.USER, "and one more thing"),
        ChatMsg(Role.ASSISTANT, "sure", EngineId.OWUI),
        ChatMsg(Role.USER, "thanks"),
    )

    private fun rig(nano: Fake = Fake(EngineId.NANO), gemma: Fake = Fake(EngineId.GEMMA), owui: Fake = Fake(EngineId.OWUI)) =
        Triple(Router(listOf(nano, gemma, owui).associateBy { it.id }, { true }, emptyList()), owui, gemma)

    @Test fun cloud_request_after_a_mixed_conversation_has_no_marked_row() = runTest {
        val (router, owui, _) = rig()
        router.run(RouteRequest(mixed, mode = RouteMode.REMOTE)).toList()
        assertEquals(1, owui.calls)
        assertTrue(owui.sent.none { it.content == secret || it.content == "what does this say" })
        assertEquals(listOf("sys", "hello", "hi", "and one more thing", "sure", "thanks"), owui.sent.map { it.content })
    }

    @Test fun on_device_engines_still_see_the_marked_rows() = runTest {
        val (router, owui, gemma) = rig(nano = Fake(EngineId.NANO, fail = true))
        router.run(RouteRequest(mixed, mode = RouteMode.LOCAL)).toList()
        assertEquals(0, owui.calls)
        assertTrue(gemma.sent.any { it.content == secret })
    }

    @Test fun cloud_request_after_a_fallback_from_local_has_no_marked_row() = runTest {
        val (router, owui, _) = rig(nano = Fake(EngineId.NANO, fail = true), gemma = Fake(EngineId.GEMMA, fail = true))
        val events = router.run(RouteRequest(mixed)).toList()
        assertEquals(1, owui.calls); assertTrue(owui.sent.none { it.localOnly || it.content == secret })
        assertTrue(events.isNotEmpty())
    }

    @Test fun all_marked_history_leaves_no_marked_text_for_owui_even_with_memory_free_request() = runTest {
        val (router, owui, _) = rig()
        val onlyMarked = listOf(ChatMsg(Role.SYSTEM, "sys"), ChatMsg(Role.USER, "q", localOnly = true), ChatMsg(Role.ASSISTANT, secret, localOnly = true), ChatMsg(Role.USER, "next"))
        router.run(RouteRequest(onlyMarked, mode = RouteMode.REMOTE)).toList()
        assertFalse(owui.sent.any { it.content == secret })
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
        assertTrue(LocalOnlyRows.taints(screenTurn = true, historyHadMarked = false, answeredByCloud = true))
        assertTrue(LocalOnlyRows.taints(false, historyHadMarked = true, answeredByCloud = false))
        assertFalse(LocalOnlyRows.taints(false, historyHadMarked = true, answeredByCloud = true))
        assertFalse(LocalOnlyRows.taints(false, false, false))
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
