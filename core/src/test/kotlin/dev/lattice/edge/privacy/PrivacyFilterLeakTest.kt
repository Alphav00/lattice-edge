package dev.lattice.edge.privacy

import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.FakeEngine
import dev.lattice.edge.router.PrivacyFilter
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.Router
import dev.lattice.edge.tools.LocalTools
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * crunch-v9 regression: with PrivacyFilter.TOOLS_BLOCKED off (the lab setting), a Private turn is offered web tools,
 * so one Allow tap could send private text off the phone. These rows prove the gate still blocks when switched on. Each refused row has a paired allowed row, so the check is not dead.
 */
class PrivacyFilterLeakTest {
    private val web = ToolSpec("probe_web_search", "Stands for any off-device tool.", emptyList())

    private suspend fun offeredNetwork(req: RouteRequest): Pair<Boolean, Boolean> {
        val gemma = FakeEngine(EngineId.GEMMA)
        Router(mapOf(EngineId.GEMMA to gemma), { true }, LocalTools.specs, extraTools = { listOf(web) }).run(req).toList()
        val names = gemma.lastTools.map { it.name }.toSet()
        return (web.name in names) to names.any { it in LocalTools.NETWORK || it == LocalTools.OPEN_URL }
    }

    private fun turn() = listOf(ChatMsg(Role.USER, "my bank pin is SECRET-0420, search the web for a cafe"))

    private suspend fun <T> withGate(on: Boolean, block: suspend () -> T): T {
        val before = PrivacyFilter.TOOLS_BLOCKED
        PrivacyFilter.TOOLS_BLOCKED = on
        try { return block() } finally { PrivacyFilter.TOOLS_BLOCKED = before }
    }

    @Test fun gate_on_private_turn_gets_no_web_or_network_tool() = runTest {
        val (offDevice, network) = withGate(true) { offeredNetwork(RouteRequest(turn(), private = true)) }
        assertFalse("an off-device tool was offered to a Private turn", offDevice)
        assertFalse("open_url or a network tool was offered to a Private turn", network)
    }

    @Test fun gate_off_is_the_lab_leak_and_it_is_visible() = runTest {
        // Documents the lab switch: with the gate off a Private turn IS offered web tools (each still asks Allow).
        val (offDevice, _) = withGate(false) { offeredNetwork(RouteRequest(turn(), private = true)) }
        assertTrue("with TOOLS_BLOCKED off the Router must show the web tool, or this test no longer measures the switch", offDevice)
    }

    @Test fun control_plain_turn_still_gets_web_tools() = runTest {
        val (offDevice, _) = withGate(true) { offeredNetwork(RouteRequest(listOf(ChatMsg(Role.USER, "search the web for a cafe")))) }
        assertTrue("a plain turn must be offered web tools, or the private row proves nothing", offDevice)
    }
}
