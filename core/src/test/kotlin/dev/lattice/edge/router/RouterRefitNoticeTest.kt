package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An engine that drops messages on its own after the Router's fit (GGUF re-fit) still shows "trimmed: N". */
class RouterRefitNoticeTest {
    /** Drops [drops] messages through [TurnContext.onRefit] before its first token, like GgufEngine's retry. */
    private class Refitting(override val contextTokens: Int?, private val drops: List<Int>) : ChatEngine {
        override val id = EngineId.GGUF
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = stream(history, tools, TurnContext())
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
            drops.forEach(turn.onRefit)
            emit(ChatEvent.Token("ok")); emit(ChatEvent.Done)
        }
    }

    private val shortChat = listOf(
        ChatMsg(Role.SYSTEM, "sys"), ChatMsg(Role.USER, "a"), ChatMsg(Role.ASSISTANT, "b"), ChatMsg(Role.USER, "c"),
    )
    private val longChat: List<ChatMsg> = listOf(ChatMsg(Role.SYSTEM, "sys")) + (0 until 30).flatMap { i ->
        listOf(ChatMsg(Role.USER, "u$i " + "a".repeat(600)), ChatMsg(Role.ASSISTANT, "r$i " + "b".repeat(600)))
    } + ChatMsg(Role.USER, "last")

    private suspend fun run(engine: ChatEngine, history: List<ChatMsg>) =
        Router(mapOf(EngineId.GGUF to engine), network = { false }, tools = emptyList()).run(RouteRequest(history)).toList()

    @Test fun a_refit_on_a_chat_the_fit_left_whole_shows_a_trimmed_notice() = runTest {
        val events = run(Refitting(null, listOf(2)), shortChat)
        val trimmed = events.filterIsInstance<RouterEvent.ContextTrimmed>().single()
        assertEquals(2, trimmed.turns)
        // The notice comes before the reply text, so the chat shows it with the reply.
        assertTrue(events.indexOf(trimmed) < events.indexOfFirst { it is RouterEvent.Event })
    }

    @Test fun a_refit_adds_to_the_count_of_the_routers_own_trim() = runTest {
        val events = run(Refitting(4096, listOf(2, 2)), longChat)
        val notices = events.filterIsInstance<RouterEvent.ContextTrimmed>()
        assertEquals(2, notices.size)
        assertEquals(notices[0].turns + 4, notices[1].turns)
    }

    @Test fun no_refit_means_no_extra_notice() = runTest {
        val events = run(Refitting(null, emptyList()), shortChat)
        assertTrue(events.none { it is RouterEvent.ContextTrimmed })
    }
}
