package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeRouterPolicyTest {
    private class Counting(override val id: EngineId) : ChatEngine {
        var calls = 0
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> {
            calls++; return flowOf(ChatEvent.Token("ok"), ChatEvent.Done)
        }
    }

    @Test fun no_rule_means_private() = runTest {
        val owui = Counting(EngineId.OWUI); val gemma = Counting(EngineId.GEMMA)
        val router = Router(mapOf(EngineId.OWUI to owui, EngineId.GEMMA to gemma), { true }, emptyList())
        val allowed = ImeRouterPolicy.cloudAllowed(emptyList(), "com.app", ImeAction.Refine(RefineAction.POLISH))
        val req = ImeRouterPolicy.request("s", "u", allowed)
        assertTrue(req.private); assertFalse(req.toolsEnabled); assertTrue(req.ephemeral)
        assertEquals("private: on-device only", router.decide(req).reason)
        router.run(req).toList()
        assertEquals(0, owui.calls); assertEquals(1, gemma.calls)
    }

    @Test fun rule_allows_cloud_only_for_matching_pkg_and_action() {
        val rules = listOf(CloudRule("com.app", "POLISH", true), CloudRule("com.off", "POLISH", false))
        assertTrue(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Refine(RefineAction.POLISH)))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Refine(RefineAction.TIGHTEN)))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.other", ImeAction.Refine(RefineAction.POLISH)))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.off", ImeAction.Refine(RefineAction.POLISH)))
        assertFalse(ImeRouterPolicy.cloudAllowed(rules, "com.app", ImeAction.Refine(RefineAction.POLISH), savedAllowsCloud = false))
        assertFalse(ImeRouterPolicy.request("s", "u", true).private)
    }
}
