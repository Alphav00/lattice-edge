package dev.lattice.edge.context

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalRouterSeamTest {
    @Test fun route_sends_instruction_and_payload_as_separate_parts() = runTest {
        var system = ""
        var user = ""
        val router = LocalRouter(LocalLlmSession { s, u ->
            system = s
            user = u
            """{"action":"NONE"}"""
        })
        val env = ContextEnvelope("com.whatsapp", "t1", listOf(ThreadMessage("A", "hello", 1L, false)))
        router.route(env)
        assertEquals(LocalRouter.SYSTEM_INSTRUCTION, system)
        assertEquals(env.toPromptPayload(), user)
    }
}
