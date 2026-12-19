package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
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

/** Every keyboard run is private, tool-free and on the phone (the cloud keyboard engine was removed with N1). */
class ImeRouterPolicyTest {
    private class Counting(override val id: EngineId) : ChatEngine {
        var calls = 0
        var tools: List<ToolSpec> = listOf(ToolSpec("x", "x"))
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> {
            calls++; this.tools = tools; return flowOf(ChatEvent.Token("ok"), ChatEvent.Done)
        }
    }

    @Test fun the_request_is_private_local_and_has_no_tools() {
        val r = ImeRouterPolicy.request("sys", "user text", maxTokens = 123)
        assertTrue(r.private)
        assertEquals(RouteMode.LOCAL, r.mode)
        assertFalse(r.toolsEnabled)
        assertTrue(r.ephemeral)
        assertEquals(ModelChoice.Auto, r.choice)
        assertEquals(123, r.maxTokens)
        assertEquals(listOf(Role.SYSTEM, Role.USER), r.history.map { it.role })
        assertEquals(listOf("sys", "user text"), r.history.map { it.content })
    }

    @Test fun the_request_reaches_an_on_device_engine_and_gives_it_no_tools() = runTest {
        val gemma = Counting(EngineId.GEMMA)
        val router = Router(mapOf(EngineId.GEMMA to gemma), { true }, listOf(ToolSpec("t", "t")))
        val events = router.run(ImeRouterPolicy.request("sys", "u")).toList()
        assertEquals(1, gemma.calls)
        assertTrue(gemma.tools.isEmpty())
        assertTrue(events.isNotEmpty())
    }

    @Test fun log_words_say_private_only_when_it_applied() {
        assertEquals("on-device; private=on", ImeRouterPolicy.logWords(privateMode = true))
        assertEquals("on-device", ImeRouterPolicy.logWords())
        assertEquals("on-device; maxTokens=64", ImeRouterPolicy.logWords(maxTokens = 64))
    }

    @Test fun log_words_carry_no_text_or_app() {
        val words = ImeRouterPolicy.logWords(privateMode = true, maxTokens = 10)
        assertFalse(words.contains("."))
        assertEquals("on-device; private=on; maxTokens=10", words)
    }
}
