package dev.lattice.edge.router

import dev.lattice.edge.model.Attachment
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OffDeviceToolsTest {
    private val hi = listOf(ChatMsg(Role.USER, "hi"))

    @Test fun ordinary_turn_allows_mcp_tools() = assertTrue(RouteRequest(hi).offDeviceToolsAllowed())

    @Test fun private_turn_gets_no_mcp_tools() = assertFalse(RouteRequest(hi, private = true).offDeviceToolsAllowed())

    @Test fun local_only_history_gets_no_mcp_tools() {
        val history = listOf(ChatMsg(Role.ASSISTANT, "built on the screen", localOnly = true), ChatMsg(Role.USER, "and now?"))
        assertFalse(RouteRequest(history).offDeviceToolsAllowed())
    }

    @Test fun a_picture_turn_gets_no_off_device_tools() {
        assertFalse(RouteRequest(listOf(ChatMsg(Role.USER, "what is this?", attachments = listOf(Attachment("a1"))))).offDeviceToolsAllowed())
    }

    @Test fun a_follow_up_to_a_picture_gets_no_off_device_tools() {
        val history = listOf(
            ChatMsg(Role.ASSISTANT, "A receipt from the pharmacy.", EngineId.GEMMA, imageDerived = true),
            ChatMsg(Role.USER, "search the web for that"),
        )
        assertFalse(RouteRequest(history).offDeviceToolsAllowed())
    }

    @Test fun gate_closes_while_a_local_turn_runs_and_reopens() {
        assertTrue(OffDeviceToolGate.open)
        OffDeviceToolGate.enter(); assertFalse(OffDeviceToolGate.open)
        OffDeviceToolGate.exit(); assertTrue(OffDeviceToolGate.open)
        OffDeviceToolGate.exit(); assertTrue(OffDeviceToolGate.open)
    }

    @Test fun phone_only_memory_no_longer_takes_web_tools_away() {
        val mem = dev.lattice.edge.memory.MemoryContextBlocks(
            nano = dev.lattice.edge.memory.MemoryContextBlock.EMPTY,
            local = dev.lattice.edge.memory.MemoryContextBlock("m", 1, 0),
            localOnlyValues = setOf("locker 2141"),
        )
        assertTrue(RouteRequest(hi, memory = mem).offDeviceToolsAllowed())
    }

    @Test fun a_call_carrying_a_phone_only_value_is_caught() {
        val v = setOf("Locker 2141", "Maple Street 9")
        OffDeviceToolGate.mask(v)
        try {
            assertTrue(OffDeviceToolGate.carriesLocalOnly("""{"query":"where is locker 2141"}"""))
            assertTrue(OffDeviceToolGate.carriesLocalOnly("""{"url":"https://x.example/?q=Maple%20Street%209"}"""))
            assertTrue(OffDeviceToolGate.carriesLocalOnly("""{"url":"https://x.example/?q=Maple+Street+9"}"""))
            assertFalse(OffDeviceToolGate.carriesLocalOnly("""{"query":"weather in Lisbon"}"""))
        } finally {
            OffDeviceToolGate.unmask(v)
        }
        assertFalse(OffDeviceToolGate.carriesLocalOnly("""{"query":"where is locker 2141"}"""))
    }
}
