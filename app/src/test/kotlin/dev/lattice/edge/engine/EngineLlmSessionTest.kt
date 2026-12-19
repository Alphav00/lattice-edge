package dev.lattice.edge.engine

import dev.lattice.edge.context.PrivacyState
import dev.lattice.edge.context.RawContext
import dev.lattice.edge.context.ThreadMessage
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.AegisLocalRouter
import dev.lattice.edge.router.RouteOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EngineLlmSessionTest {
    private class Call(val history: List<ChatMsg>, val tools: List<ToolSpec>, val turn: TurnContext)

    private class FakeEngine(
        override val id: EngineId = EngineId.GEMMA,
        private val events: List<ChatEvent> = listOf(ChatEvent.Token("""{"reply_chips":["Yes"]}"""), ChatEvent.Done),
    ) : ChatEngine {
        val calls = mutableListOf<Call>()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = error("the turn context is required")
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> {
            calls += Call(history, tools, turn)
            return flowOf(*events.toTypedArray())
        }
    }

    private fun TestScope.router(session: EngineLlmSession, timeoutMs: Long = 12_000) = AegisLocalRouter(
        session, { PrivacyState(neverAi = emptySet(), ownPackage = "dev.lattice.edge", privateMode = false) },
        backgroundScope, StandardTestDispatcher(testScheduler), timeoutMs,
    )

    private fun raw(app: String, text: String) = RawContext(app, listOf(ThreadMessage("Sam", text, 1L, false)))

    private suspend fun failure(block: suspend () -> Unit): String? =
        try { block(); null } catch (e: IllegalStateException) { e.message }

    @Test fun nothing_from_app_a_reaches_app_b() = runTest {
        val engine = FakeEngine()
        val router = router(EngineLlmSession(engine, { null }, backgroundScope))
        assertEquals(RouteOutcome.OK, router.route(raw("com.app.a", "the spare key is under the fern")).outcome)
        assertEquals(RouteOutcome.OK, router.route(raw("com.app.b", "lunch?")).outcome)

        val (a, b) = engine.calls
        assertTrue(a.history.last().content.contains("fern"))
        assertFalse(b.history.any { it.content.contains("fern") || it.content.contains("com.app.a") })
        for (call in engine.calls) {
            // No conversation id is what makes the engine start from empty and keep nothing (ConversationReuse).
            assertNull(call.turn.conversationId)
            assertEquals(listOf(Role.SYSTEM, Role.USER), call.history.map { it.role })
            assertTrue(call.tools.isEmpty())
            assertEquals(EngineLlmSession.REPLY_MAX_TOKENS, call.turn.maxTokens)
        }
    }

    @Test fun the_reply_is_the_tokens_only() = runTest {
        val engine = FakeEngine(events = listOf(ChatEvent.Thinking("hmm"), ChatEvent.Token("a"), ChatEvent.Token("b"), ChatEvent.Done))
        assertEquals("ab", EngineLlmSession(engine, { null }, backgroundScope).generate("s", "u"))
    }

    @Test fun an_engine_error_or_a_failed_load_throws() = runTest {
        val broken = FakeEngine(events = listOf(ChatEvent.Token("half"), ChatEvent.Error("stalled")))
        assertEquals("stalled", failure { EngineLlmSession(broken, { null }, backgroundScope).generate("s", "u") })

        val unused = FakeEngine()
        val noModel = EngineLlmSession(unused, { "Model file not found" }, backgroundScope)
        assertEquals("model not loaded: Model file not found", failure { noModel.generate("s", "u") })
        assertTrue(unused.calls.isEmpty())
    }

    @Test fun a_load_that_outlasts_the_timeout_finishes_once_and_serves_the_next_call() = runTest {
        var started = 0
        var finished = 0
        val engine = FakeEngine()
        val session = EngineLlmSession(engine, { if (finished == 0) { started++; delay(300); finished++ }; null }, backgroundScope)
        val router = router(session, timeoutMs = 100)
        assertEquals(RouteOutcome.TIMED_OUT, router.route(raw("com.app.a", "hi")).outcome)
        val second = async { router.route(raw("com.app.a", "hi")).outcome }
        assertEquals(RouteOutcome.TIMED_OUT, second.await())
        advanceTimeBy(200)
        assertEquals(RouteOutcome.OK, router.route(raw("com.app.a", "hi")).outcome)
        assertEquals(1, started)
        assertEquals(1, finished)
        assertEquals(1, engine.calls.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun a_cloud_engine_is_refused() {
        EngineLlmSession(FakeEngine(id = EngineId.OWUI), { null }, TestScope())
    }
}
