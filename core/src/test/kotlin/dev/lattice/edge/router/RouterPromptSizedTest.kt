package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.PromptPart
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterPromptSizedTest {
    private class Fake(
        override val id: EngineId,
        val fail: Boolean = false,
        override val contextTokens: Int? = null,
        override val backendLabel: String? = null,
        override val modelFileLabel: String? = null,
    ) : ChatEngine {
        var seen: List<ChatMsg> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            seen = history
            if (fail) emit(ChatEvent.Error("down")) else { emit(ChatEvent.Token("ok")); emit(ChatEvent.Done) }
        }
    }

    private val history = listOf(ChatMsg(Role.SYSTEM, "Be brief."), ChatMsg(Role.USER, "a private question"))

    @Test fun each_engine_tried_gets_one_size_before_its_first_token() = runTest {
        val owui = Fake(EngineId.OWUI, fail = true)
        val gemma = Fake(EngineId.GEMMA, contextTokens = 4_096, backendLabel = "GPU")
        val router = Router(listOf(owui, gemma).associateBy { it.id }, { true }, emptyList())
        val events = router.run(RouteRequest(history, mode = RouteMode.REMOTE, toolsEnabled = false)).toList()

        val started = events.filterIsInstance<RouterEvent.Started>().single()
        val fellBack = events.filterIsInstance<RouterEvent.FellBack>().single()
        val first = events.indexOfFirst { it is RouterEvent.Event && it.event is ChatEvent.Token }
        assertTrue(events.indexOf(fellBack) < first)

        val owuiSize = assertNotNullAndGet(started.prompt)
        assertEquals(ContextBudget.estimate(history), owuiSize.estTokens)
        assertEquals(setOf(PromptPart.SYSTEM, PromptPart.USER), owuiSize.parts.keys)
        assertNull(owuiSize.window)
        assertNull(owuiSize.backend)

        val gemmaSize = assertNotNullAndGet(fellBack.prompt)
        assertEquals(ContextBudget.estimate(gemma.seen), gemmaSize.estTokens)
        assertEquals(4_096, gemmaSize.window)
        assertEquals("GPU", gemmaSize.backend)
        assertEquals(0, gemmaSize.trimmed)
        assertFalse(gemmaSize.toString().contains("private"))
    }

    @Test fun sizes_and_events_hold_no_message_text() = runTest {
        val gemma = Fake(EngineId.GEMMA, contextTokens = 4_096, backendLabel = "GPU", modelFileLabel = "/sdcard/models/gemma.task")
        val router = Router(mapOf(EngineId.GEMMA to gemma), { true }, emptyList())
        val events = router.run(RouteRequest(history, mode = RouteMode.LOCAL, toolsEnabled = false)).toList()
        val started = events.filterIsInstance<RouterEvent.Started>().single()
        val size = assertNotNullAndGet(started.prompt)
        assertEquals("gemma.task", size.modelFile)
        listOf(size.toString(), started.toString()).forEach {
            assertFalse(it.contains("private"))
            assertFalse(it.contains("question"))
            assertFalse(it.contains("Be brief"))
            assertFalse(it.contains("/sdcard"))
        }
    }

    @Test fun broken_stat_labels_still_send_started_and_finish() = runTest {
        val gemma = object : ChatEngine {
            override val id = EngineId.GEMMA
            override val backendLabel: String get() = error("broken")
            override val modelFileLabel: String get() = error("broken")
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                emit(ChatEvent.Token("ok")); emit(ChatEvent.Done)
            }
        }
        val router = Router(mapOf(EngineId.GEMMA to gemma), { true }, emptyList())
        val events = router.run(RouteRequest(history, mode = RouteMode.LOCAL, toolsEnabled = false)).toList()
        val started = events.filterIsInstance<RouterEvent.Started>().single()
        // The readers are guarded, so the size still comes, without the backend or file.
        val size = assertNotNullAndGet(started.prompt)
        assertNull(size.backend)
        assertNull(size.modelFile)
        assertTrue(events.any { it is RouterEvent.Event && it.event == ChatEvent.Done })
    }

    private fun <T> assertNotNullAndGet(v: T?): T {
        assertNotNull(v)
        return v!!
    }
}
