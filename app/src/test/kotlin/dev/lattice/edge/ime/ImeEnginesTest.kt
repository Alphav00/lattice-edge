package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.ime.ai.NanoState
import dev.lattice.edge.ime.ai.SessionNano
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeEnginesTest {
    private fun fakeNano(vararg events: ChatEvent) = object : ChatEngine {
        override val id = EngineId.NANO
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
            flowOf(*events)
    }

    @Test fun error_code_30_locks_out_session_nano() = runTest {
        val session = SessionNano(
            fakeNano(
                ChatEvent.Error(
                    "[ErrorCode 30] Background usage is blocked. Please use the API when your app is in the foreground instead.",
                ),
            ),
        )
        assertTrue(session.available())
        session.stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(NanoState.BLOCKED, session.state)
        assertFalse(session.available())

        session.newSession()
        assertEquals(NanoState.READY, session.state)
    }

    @Test fun quota_and_busy_errors_update_nano_state() = runTest {
        val quota = SessionNano(fakeNano(ChatEvent.Error("QUOTA exceeded")))
        quota.stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(NanoState.QUOTA, quota.state)
        assertFalse(quota.available())

        val busy = SessionNano(fakeNano(ChatEvent.Error("AICore BUSY")))
        busy.stream(listOf(ChatMsg(Role.USER, "hi")), emptyList()).toList()
        assertEquals(NanoState.BUSY, busy.state)
    }

    @Test fun background_blocked_nano_is_never_called_and_survives_new_session() = runTest {
        var availableCalls = 0
        var streamCalls = 0
        val inner = object : ChatEngine {
            override val id = EngineId.NANO
            override suspend fun available(): Boolean { availableCalls++; return true }
            override fun stream(history: List<ChatMsg>, tools: List<dev.lattice.edge.model.ToolSpec>) =
                flowOf<ChatEvent>(ChatEvent.Done).also { streamCalls++ }
        }
        val session = SessionNano(inner, backgroundBlocked = true)
        assertEquals(NanoState.BLOCKED, session.state)
        assertFalse(session.available())

        session.newSession()
        assertEquals(NanoState.BLOCKED, session.state)
        assertFalse(session.available())
        assertEquals(0, availableCalls)
        assertEquals(0, streamCalls)
    }
}
