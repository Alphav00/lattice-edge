package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.Attachment
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.screen.LocalOnlyRows
import dev.lattice.edge.vision.BlockCause
import dev.lattice.edge.vision.ImageGate
import dev.lattice.edge.vision.VisionSupport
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
    private class Fake(override val id: EngineId, val ok: Boolean = true, val ctx: Int? = null) : ChatEngine {
        override val contextTokens: Int? get() = ctx
        var calls = 0
        var sent: List<ChatMsg> = emptyList()
        override suspend fun available() = ok
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++; sent = history
            emit(ChatEvent.Token("ok")); emit(ChatEvent.Done)
        }
    }

    private val image = listOf(Attachment("img1"))
    private val withImage = listOf(
        ChatMsg(Role.SYSTEM, "sys"),
        ChatMsg(Role.USER, "hello"),
        ChatMsg(Role.ASSISTANT, "hi", EngineId.NANO),
        ChatMsg(Role.USER, "what is this", attachments = image),
    )

    private fun rig(
        vision: VisionSupport = VisionSupport.Supported,
        gemmaOk: Boolean = true,
        gemmaCtx: Int? = null,
    ): Pair<Router, Map<EngineId, Fake>> {
        val fakes = EngineId.entries.associateWith { Fake(it, ok = it != EngineId.GEMMA || gemmaOk, ctx = if (it == EngineId.GEMMA) gemmaCtx else null) }
        return Router(fakes, { true }, emptyList(), gemmaVision = { vision }) to fakes
    }

    private val later = withImage + ChatMsg(Role.ASSISTANT, "a cat", EngineId.GEMMA) + ChatMsg(Role.USER, "thanks")

    private suspend fun errors(router: Router, req: RouteRequest) =
        router.run(req).toList().mapNotNull { ((it as? RouterEvent.Event)?.event as? ChatEvent.Error)?.message }

    @Test fun an_image_turn_goes_only_to_gemma() = runTest {
        val (router, f) = rig()
        val d = router.decide(RouteRequest(withImage))
        assertEquals(listOf(EngineId.GEMMA), d.order)
        router.run(RouteRequest(withImage)).toList()
        assertEquals(0, f.getValue(EngineId.NANO).calls)
        assertEquals(0, f.getValue(EngineId.GGUF).calls)
        assertEquals(1, f.getValue(EngineId.GEMMA).calls)
        assertEquals(image, f.getValue(EngineId.GEMMA).sent.last().attachments)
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

    @Test fun no_vision_file_blocks_an_image_turn_and_never_streams() = runTest {
        val (router, f) = rig(vision = VisionSupport.NoVision("no encoder"))
        val req = RouteRequest(withImage)
        val gate = router.imageGate(req)
        assertTrue(gate is ImageGate.Blocked)
        gate as ImageGate.Blocked
        assertEquals(BlockCause.NO_VISION, gate.cause)
        assertTrue(gate.notice.contains("no encoder"))
        assertTrue(gate.textOnly.none { it.attachments.isNotEmpty() })
        assertTrue(router.decide(req).order.isEmpty())
        assertEquals(listOf(gate.notice), errors(router, req))
        assertTrue(f.values.all { it.calls == 0 })
    }

    @Test fun no_vision_file_does_not_block_a_text_turn() = runTest {
        val (router, f) = rig(vision = VisionSupport.NoVision("x"))
        router.run(RouteRequest(later.dropLast(3) + ChatMsg(Role.USER, "plain"), mode = RouteMode.LOCAL)).toList()
        assertEquals(ImageGate.Allowed, router.imageGate(RouteRequest(listOf(ChatMsg(Role.USER, "plain")))))
        assertEquals(1, f.values.sumOf { it.calls })
    }

    @Test fun a_pin_on_gemma_cannot_unblock_a_no_vision_image_turn() = runTest {
        val (router, f) = rig(vision = VisionSupport.NoVision("x"))
        val req = RouteRequest(withImage, fallback = FallbackPolicy(pin = EngineId.GEMMA))
        assertTrue(router.decide(req).order.isEmpty())
        router.run(req).toList()
        assertTrue(f.values.all { it.calls == 0 })
    }

    @Test fun gemma_unavailable_gives_an_image_message_and_uses_no_other_engine() = runTest {
        val (router, f) = rig(gemmaOk = false)
        val msgs = errors(router, RouteRequest(withImage))
        assertEquals(1, msgs.size)
        assertTrue(msgs[0].contains("vision") && msgs[0].contains("never leave the phone"))
        assertTrue(f.values.all { it.calls == 0 })
    }

    @Test fun preferred_nano_or_gguf_still_goes_only_to_gemma() = runTest {
        for (e in listOf(EngineId.NANO, EngineId.GGUF)) {
            val (router, f) = rig()
            router.run(RouteRequest(withImage, choice = ModelChoice.Local(e))).toList()
            assertEquals(1, f.getValue(EngineId.GEMMA).calls)
            assertEquals(0, f.getValue(e).calls)
        }
    }

    @Test fun pin_gguf_is_ignored_and_fallback_off_keeps_gemma_only() = runTest {
        val (router, _) = rig()
        val d = router.decide(RouteRequest(withImage, fallback = FallbackPolicy(enabled = false, pin = EngineId.GGUF)))
        assertEquals(listOf(EngineId.GEMMA), d.order)
        assertTrue(d.reason.contains("pin GGUF Local ignored: image needs LiteRT-LM"))
    }

    @Test fun private_with_an_image_stays_on_gemma() = runTest {
        val (router, f) = rig()
        router.run(RouteRequest(withImage, private = true)).toList()
        assertEquals(1, f.getValue(EngineId.GEMMA).calls)
        assertEquals(0, f.getValue(EngineId.NANO).calls)
    }

    @Test fun too_many_images_are_blocked_with_a_count_notice() = runTest {
        val (router, f) = rig()
        val many = listOf(ChatMsg(Role.USER, "x", attachments = (1..5).map { Attachment("i$it") }))
        val gate = router.imageGate(RouteRequest(many)) as ImageGate.Blocked
        assertEquals(BlockCause.TOO_MANY_IMAGES, gate.cause)
        assertEquals(listOf(gate.notice), errors(router, RouteRequest(many)))
        assertTrue(f.values.all { it.calls == 0 })
    }

    @Test fun a_window_too_small_for_the_images_is_blocked_as_over_budget() = runTest {
        val (router, f) = rig(gemmaCtx = 600)
        val gate = router.imageGate(RouteRequest(withImage)) as ImageGate.Blocked
        assertEquals(BlockCause.OVER_BUDGET, gate.cause)
        assertTrue(gate.notice.contains("window"))
        router.run(RouteRequest(withImage)).toList()
        assertTrue(f.values.all { it.calls == 0 })
    }

    @Test fun a_roomy_window_lets_the_image_turn_run() = runTest {
        val (router, f) = rig(gemmaCtx = 4096)
        assertEquals(ImageGate.Allowed, router.imageGate(RouteRequest(withImage)))
        router.run(RouteRequest(withImage)).toList()
        assertEquals(1, f.getValue(EngineId.GEMMA).calls)
    }
}
