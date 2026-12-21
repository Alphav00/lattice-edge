package dev.lattice.edge.router

import dev.lattice.edge.model.Attachment
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolOfferTest {
    private val hi = listOf(ChatMsg(Role.USER, "hi"))
    private val local = listOf("save_note", "decide")
    private val net = listOf("fetch_url", "web_search")

    @Test fun an_ordinary_gemma_turn_offers_everything() {
        val o = ToolOffer.of(EngineId.GEMMA, RouteRequest(hi), local, net, gemmaTools = true)
        assertEquals(local + net, o.offered)
        assertTrue(o.heldBack.isEmpty())
        assertNull(o.reason)
        assertEquals("gemma: save_note,decide,fetch_url,web_search", o.line())
    }

    @Test fun nano_and_gguf_get_none_and_say_why() {
        for (e in listOf(EngineId.NANO, EngineId.GGUF)) {
            val o = ToolOffer.of(e, RouteRequest(hi), local, net, gemmaTools = true)
            assertTrue(o.offered.isEmpty())
            assertTrue(o.line(), o.line().contains("has no tool calling"))
        }
    }

    @Test fun a_gemma_file_without_tool_calling_says_so() {
        val o = ToolOffer.of(EngineId.GEMMA, RouteRequest(hi), local, net, gemmaTools = false)
        assertTrue(o.offered.isEmpty())
        assertTrue(o.reason!!.contains("model file"))
    }

    @Test fun tools_off_says_where_they_are_turned_off() {
        val o = ToolOffer.of(EngineId.GEMMA, RouteRequest(hi, toolsEnabled = false), local, net, gemmaTools = true)
        assertTrue(o.offered.isEmpty())
        assertTrue(o.reason!!.contains("tools are off"))
    }

    @Test fun a_picture_message_keeps_local_tools_and_holds_back_web_tools() {
        val pic = listOf(ChatMsg(Role.USER, "what is this?", attachments = listOf(Attachment("a1"))))
        val o = ToolOffer.of(EngineId.GEMMA, RouteRequest(pic), local, net, gemmaTools = true)
        assertEquals(local, o.offered)
        assertEquals(net, o.heldBack)
        assertTrue(o.line(), o.line().contains("held back fetch_url,web_search"))
        assertTrue(o.reason!!.contains("picture"))
    }

    @Test fun private_mode_is_named_as_the_reason() {
        val o = ToolOffer.of(EngineId.GEMMA, RouteRequest(hi, private = true), local, net, gemmaTools = true)
        assertTrue(o.reason!!.contains("Private mode"))
    }

    @Test fun the_block_agrees_with_the_router_gate() {
        val cases = listOf(
            RouteRequest(hi),
            RouteRequest(hi, private = true),
            RouteRequest(listOf(ChatMsg(Role.ASSISTANT, "x", localOnly = true))),
            RouteRequest(listOf(ChatMsg(Role.ASSISTANT, "x", EngineId.GEMMA, imageDerived = true))),
            RouteRequest(listOf(ChatMsg(Role.USER, "x", localOnly = true))),
            RouteRequest(listOf(ChatMsg(Role.ASSISTANT, "x", localOnly = true), ChatMsg(Role.USER, "y"))),
        )
        for (r in cases) assertEquals(r.offDeviceToolsAllowed(), ToolOffer.offDeviceBlock(r) == null)
    }

    @Test fun a_private_turn_names_the_phone_tools_it_offers_and_what_it_holds() {
        val line = ToolOffer.privateTurn(EngineId.GEMMA, listOf("get_time", "remember")).line()
        assertEquals("private | gemma: get_time,remember | open_url and web tools held back in Private mode", line)
        assertFalse(line, line.contains("fetch_url") || line.contains("web_search"))
    }

    @Test fun the_gate_judges_only_the_message_being_answered() {
        val earlierPic = listOf(
            ChatMsg(Role.USER, "what is this?", attachments = listOf(Attachment("a1"))),
            ChatMsg(Role.ASSISTANT, "A cat.", EngineId.GEMMA, imageDerived = true),
            ChatMsg(Role.USER, "now read https://example.com"),
        )
        assertTrue(RouteRequest(earlierPic).offDeviceToolsAllowed())
        assertEquals(null, ToolOffer.offDeviceBlock(RouteRequest(earlierPic)))
        val nowPic = earlierPic.dropLast(1) + ChatMsg(Role.USER, "and this?", attachments = listOf(Attachment("a2")))
        assertFalse(RouteRequest(nowPic).offDeviceToolsAllowed())
        assertEquals("this message has a picture (pictures never leave the phone)", ToolOffer.offDeviceBlock(RouteRequest(nowPic)))
    }
}
