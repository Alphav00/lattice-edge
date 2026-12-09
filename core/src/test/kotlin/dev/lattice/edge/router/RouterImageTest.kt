package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.Attachment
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

/** Images stay on the phone and only Gemma sees them (#149). */
class RouterImageTest {
    private class Fake(override val id: EngineId) : ChatEngine {
        var calls = 0
        var sent: List<ChatMsg> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++; sent = history
            emit(ChatEvent.Token("ok")); emit(ChatEvent.Done)
        }
    }

    private val image = listOf(Attachment("img1"))
    private val withImage = listOf(
        ChatMsg(Role.SYSTEM, "sys"),
        ChatMsg(Role.USER, "hello"),
        ChatMsg(Role.ASSISTANT, "hi", EngineId.OWUI),
        ChatMsg(Role.USER, "what is this", attachments = image),
    )

    private fun rig(): Pair<Router, Map<EngineId, Fake>> {
        val fakes = EngineId.entries.associateWith { Fake(it) }
        return Router(fakes, { true }, emptyList()) to fakes
    }

    @Test fun remote_mode_with_an_image_still_goes_only_to_gemma() = runTest {
        val (router, f) = rig()
        val d = router.decide(RouteRequest(withImage, mode = RouteMode.REMOTE))
        assertEquals(listOf(EngineId.GEMMA), d.order)
        router.run(RouteRequest(withImage, mode = RouteMode.REMOTE)).toList()
        assertEquals(0, f.getValue(EngineId.OWUI).calls)
        assertEquals(1, f.getValue(EngineId.GEMMA).calls)
        assertEquals(image, f.getValue(EngineId.GEMMA).sent.last().attachments)
    }

    @Test fun a_pinned_owui_is_ignored_for_an_image_turn() = runTest {
        val (router, _) = rig()
        val d = router.decide(RouteRequest(withImage, fallback = FallbackPolicy(pin = EngineId.OWUI)))
        assertFalse(EngineId.OWUI in d.order)
        assertTrue(d.reason.contains("pin OWUI ignored: image"))
    }

    @Test fun a_later_text_turn_sends_owui_no_row_with_an_attachment() = runTest {
        val (router, f) = rig()
        val h = withImage + ChatMsg(Role.ASSISTANT, "a cat", EngineId.GEMMA) + ChatMsg(Role.USER, "thanks")
        router.run(RouteRequest(h, mode = RouteMode.REMOTE)).toList()
        val sent = f.getValue(EngineId.OWUI).sent
        assertEquals(1, f.getValue(EngineId.OWUI).calls)
        assertTrue(sent.none { it.attachments.isNotEmpty() || it.content == "what is this" })
    }

    @Test fun a_later_local_turn_replays_the_older_image_as_omitted() = runTest {
        val (router, f) = rig()
        val h = withImage + ChatMsg(Role.ASSISTANT, "a cat", EngineId.GEMMA) + ChatMsg(Role.USER, "thanks")
        router.run(RouteRequest(h, mode = RouteMode.LOCAL)).toList()
        val sent = f.values.first { it.calls == 1 }.sent
        assertTrue(sent.none { it.attachments.isNotEmpty() })
        assertTrue(sent.any { it.content == "what is this\n[image omitted]" })
    }

    @Test fun neutral_marker_and_legacy_rows_are_both_local_only() {
        assertEquals("on-device only", LocalOnlyRows.MARKER)
        assertTrue(LocalOnlyRows.isMarked("auto; screen: on-device only"))
        assertTrue(LocalOnlyRows.isMarked("on-device only"))
        assertEquals("screen: on-device only", LocalOnlyRows.mark("screen: on-device only"))
        assertEquals("auto; on-device only", LocalOnlyRows.mark("auto"))
        assertFalse(LocalOnlyRows.isMarked("on-device only extra"))
    }
}
