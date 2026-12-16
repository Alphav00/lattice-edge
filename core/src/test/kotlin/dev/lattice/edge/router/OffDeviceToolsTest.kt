package dev.lattice.edge.router

import dev.lattice.edge.model.ChatMsg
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

    @Test fun gate_closes_while_a_local_turn_runs_and_reopens() {
        assertTrue(OffDeviceToolGate.open)
        OffDeviceToolGate.enter(); assertFalse(OffDeviceToolGate.open)
        OffDeviceToolGate.exit(); assertTrue(OffDeviceToolGate.open)
        OffDeviceToolGate.exit(); assertTrue(OffDeviceToolGate.open)
    }
}
