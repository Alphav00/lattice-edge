package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.ContextCompressor
import dev.lattice.edge.engine.LocalPrompt
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import dev.lattice.edge.screen.ScreenContext
import dev.lattice.edge.screen.ScreenContextBlocks
import dev.lattice.edge.screen.ScreenNode
import dev.lattice.edge.screen.ScreenPicture
import dev.lattice.edge.screen.ScreenSnapshot
import dev.lattice.edge.screen.ScreenSource
import dev.lattice.edge.screen.ScreenTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCapGapsTest {
    @Test fun effective_window_resolves_user_cap_and_loaded_window() {
        assertNull(ContextBudget.effectiveWindow(null, null))
        assertEquals(4_096, ContextBudget.effectiveWindow(null, 4_096))
        assertEquals(8_192, ContextBudget.effectiveWindow(null, 8_192))
        assertEquals(4_096, ContextBudget.effectiveWindow(4_096, 8_192))
        assertEquals(4_096, ContextBudget.effectiveWindow(8_192, 4_096))
        assertEquals(2_048, ContextBudget.effectiveWindow(2_048, 8_192))
    }

    @Test fun loaded_reduced_window_with_null_user_cap_uses_reduced_caps() {
        val w = ContextBudget.effectiveWindow(null, 4_096)
        assertEquals(2_000, ContextBudget.systemHeaderMaxChars(w))
        assertEquals(1_200, MemoryContext.localMaxChars(w))
        assertEquals(2_400, ScreenContext.localMaxChars(w))
    }

    @Test fun loaded_full_window_with_null_user_cap_uses_full_caps() {
        val w = ContextBudget.effectiveWindow(null, 8_192)
        assertEquals(4_000, ContextBudget.systemHeaderMaxChars(w))
        assertEquals(2_400, MemoryContext.localMaxChars(w))
        assertEquals(8_000, ScreenContext.localMaxChars(w))
    }

    @Test fun sub_rung_user_cap_uses_reduced_caps() {
        val w = ContextBudget.effectiveWindow(2_048, 8_192)
        assertEquals(2_048, w)
        assertEquals(2_000, ContextBudget.systemHeaderMaxChars(w))
        assertEquals(1_200, MemoryContext.localMaxChars(w))
        assertEquals(2_400, ScreenContext.localMaxChars(w))
    }

    @Test fun loaded_local_window_uses_loaded_engine_only() {
        assertNull(ContextBudget.loadedLocalWindow(listOf(null to false, 4_096 to false)))
        assertEquals(4_096, ContextBudget.loadedLocalWindow(listOf(null to false, 4_096 to true)))
        assertEquals(4_096, ContextBudget.loadedLocalWindow(listOf(4_096 to true, 8_192 to true)))
        assertEquals(8_192, ContextBudget.loadedLocalWindow(listOf(8_192 to true, 4_096 to false)))
    }

    private fun screenBlocks(): ScreenContextBlocks {
        val snap = ScreenSnapshot(
            ScreenSource.ACCESSIBILITY, "com.android.chrome", "Chrome", null,
            (0 until 100).map { ScreenNode("screen line $it " + "s".repeat(100)) },
        )
        return ScreenContext.blocks(snap)
    }

    @Test fun attach_caps_screen_block_to_reduced_window() {
        val req = RouteRequest(listOf(ChatMsg(Role.USER, "q")), contextTokens = 4_096)
        val out = ScreenTurn.attach(req, screenBlocks())
        assertTrue(out.screen!!.local.text.length <= ScreenContext.REDUCED_MAX_CHARS)
    }

    @Test fun attach_keeps_reduced_block_when_full_window() {
        val reduced = screenBlocks().capped(ScreenContext.REDUCED_MAX_CHARS)
        val req = RouteRequest(listOf(ChatMsg(Role.USER, "q")), contextTokens = 8_192)
        val out = ScreenTurn.attach(req, reduced)
        assertEquals(reduced.local.text, out.screen!!.local.text)
    }

    @Test fun picture_keeps_line_whole_under_reduced_cap() {
        val desc = "A photo of a red bicycle leaning on a wall."
        val out = ScreenPicture.withPicture(
            screenBlocks(), "Maps", desc, maxCharsLocal = ScreenContext.REDUCED_MAX_CHARS,
        )
        assertTrue(out.local.text.length <= ScreenContext.REDUCED_MAX_CHARS)
        assertTrue(out.local.text.endsWith(ScreenPicture.LINE_PREFIX + desc))
    }

    @Test fun attach_after_picture_reduced_keeps_line() {
        val desc = "A photo of a red bicycle leaning on a wall."
        val blocks = ScreenPicture.withPicture(
            screenBlocks(), "Maps", desc, maxCharsLocal = ScreenContext.REDUCED_MAX_CHARS,
        )
        val req = RouteRequest(listOf(ChatMsg(Role.USER, "q")), contextTokens = 4_096)
        val out = ScreenTurn.attach(req, blocks)
        assertTrue(out.screen!!.local.text.length <= ScreenContext.REDUCED_MAX_CHARS)
        assertTrue(out.screen!!.local.text.endsWith(ScreenPicture.LINE_PREFIX + desc))
    }

    private class OverheadFake(
        override val id: EngineId,
        override val contextTokens: Int,
        private val overhead: String,
    ) : ChatEngine {
        var lastHistory: List<ChatMsg> = emptyList()
        var lastTools: List<ToolSpec> = emptyList()
        override suspend fun available() = true
        override fun systemOverhead(history: List<ChatMsg>, tools: List<ToolSpec>) = overhead
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            lastHistory = history
            lastTools = tools
            emit(ChatEvent.Token("ok"))
            emit(ChatEvent.Done)
        }
    }

    @Test fun default_system_line_only_when_no_plain_system_message() {
        val user = ChatMsg(Role.USER, "hi")
        val plain = ChatMsg(Role.SYSTEM, "You are concise.")
        val context = ChatMsg(Role.SYSTEM, "memory block", memory = true)
        assertEquals("ID", LocalPrompt.defaultSystem(listOf(user, context), "ID"))
        assertEquals("", LocalPrompt.defaultSystem(listOf(plain, user), "ID"))
        assertEquals("ID", LocalPrompt.defaultSystem(listOf(ChatMsg(Role.SYSTEM, "  "), user), "ID"))
        assertEquals("", LocalPrompt.defaultSystem(listOf(user), ""))
    }

    @Test fun fit_counts_engine_added_system_text() = runTest {
        val overhead = "R".repeat(3_000)
        val engine = OverheadFake(EngineId.GEMMA, 4_096, overhead)
        val router = Router(mapOf(EngineId.GEMMA to engine), network = { false }, tools = emptyList())
        val history = (0 until 20).flatMap { i ->
            listOf(ChatMsg(Role.USER, "question $i " + "q".repeat(220)), ChatMsg(Role.ASSISTANT, "answer $i " + "a".repeat(220)))
        } + ChatMsg(Role.USER, "current question")
        router.run(RouteRequest(history, private = true)).toList()
        val budget = ContextBudget.windowFor(4_096, null).inputBudget
        val total = ContextBudget.estimate(engine.lastHistory) + ContextBudget.estimate(overhead)
        assertTrue("total=$total budget=$budget", total <= budget)
        assertTrue(engine.lastHistory.size < history.size)
    }

    @Test fun compression_trigger_counts_system_overhead_tokens() = runTest {
        val compressor = ContextCompressor()
        val history = (0 until ContextCompressor.BLOCK_GROUPS).flatMap { i ->
            listOf(
                ChatMsg(Role.USER, "question $i " + "q".repeat(650)),
                ChatMsg(Role.ASSISTANT, "answer $i " + "a".repeat(650)),
            )
        } + ChatMsg(Role.USER, "current question")
        val block = compressor.blocks(history).single()
        compressor.remember(block, "earlier summary fact")

        val budget = ContextBudget.windowFor(4_096, null).inputBudget
        val overhead = "R".repeat(3_500)
        assertTrue(ContextBudget.estimate(history) <= budget)
        assertTrue(ContextBudget.estimate(history) + ContextBudget.estimate(overhead) > budget)

        val engine = OverheadFake(EngineId.GEMMA, 4_096, overhead)
        val router = Router(
            mapOf(EngineId.GEMMA to engine),
            network = { false },
            tools = emptyList(),
            compressor = compressor,
        )
        val events = router.run(RouteRequest(history, private = true)).toList()
        val trimmed = events.filterIsInstance<RouterEvent.ContextTrimmed>().single()
        assertEquals(ContextCompressor.BLOCK_GROUPS, trimmed.summarised)
        assertTrue(engine.lastHistory.any { it.summary && it.content.contains("earlier summary fact") })
    }
}
