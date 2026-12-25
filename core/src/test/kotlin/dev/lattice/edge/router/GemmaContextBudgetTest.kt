package dev.lattice.edge.router

import dev.lattice.edge.context.ContextEnvelope
import dev.lattice.edge.context.OperatingMode
import dev.lattice.edge.context.ThreadMessage
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.KeyboardPrompt
import dev.lattice.edge.ime.KeyboardSettings
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.memory.MemoryCanonicalizer
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryProvenance
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemorySearch
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryVerificationReceipt
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ParamType
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolParamSpec
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.screen.ScreenContext
import dev.lattice.edge.screen.ScreenNode
import dev.lattice.edge.screen.ScreenSnapshot
import dev.lattice.edge.screen.ScreenSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Issue #483: Gemma context budget and memory filter fixes, tests (a) through (e). */
class GemmaContextBudgetTest {
    private class Fake(override val id: EngineId, override val contextTokens: Int?) : ChatEngine {
        var lastHistory: List<ChatMsg> = emptyList()
        var lastTools: List<ToolSpec> = emptyList()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            lastHistory = history
            lastTools = tools
            emit(ChatEvent.Token("ok"))
            emit(ChatEvent.Done)
        }
    }

    private fun tools(n: Int = 13): List<ToolSpec> = (0 until n).map { i ->
        ToolSpec(
            name = "tool_$i",
            description = "Local tool number $i that reads a small value from the phone.",
            params = listOf(ToolParamSpec("arg", ParamType.STRING, "Input value for tool $i.")),
            example = "tool_$i {\"arg\":\"x\"}",
        )
    }

    private fun memoryRecords(n: Int = 30): List<MemoryRecord> = (0 until n).map { i ->
        val value = JsonPrimitive("memory value $i " + "x".repeat(190))
        val tags = emptyList<String>()
        val updated = "2026-12-${(i % 20) + 1}T00:00:00Z"
        MemoryRecord(
            recordId = "ctx_budget_mem_$i",
            namespace = "user",
            key = "fact_$i",
            value = value,
            tags = tags,
            provenance = MemoryProvenance(
                MemorySourceType.EXPLICIT_USER_INPUT, "test", "tester",
                MemoryCanonicalizer.computeRecordStateHash("user", "fact_$i", value, 1, true, tags, null),
            ),
            verification = MemoryVerificationReceipt(
                MemoryVerificationStatus.VERIFIED, "test", "0".repeat(64), "2026-12-10T00:00:00Z",
            ),
            createdAt = updated,
            updatedAt = updated,
        )
    }

    private fun screenSnapshot(): ScreenSnapshot = ScreenSnapshot(
        ScreenSource.ACCESSIBILITY, "com.android.chrome", "Chrome", null,
        (0 until 300).map { ScreenNode("screen line $it " + "s".repeat(100)) },
    )

    /** (a) Reduced and full windows with 13 schemas, screen, memory, summary and 30 turns stay in budget. */
    @Test fun reduced_window_with_tools_screen_memory_summary_and_thirty_turns_stays_in_budget() = runTest {
        assertEquals(2_868, ContextBudget.windowFor(4_096, null).inputBudget)
        assertEquals(6_759, ContextBudget.windowFor(8_192, null).inputBudget)
        for (windowSize in listOf(4_096, 8_192)) {
            val engine = Fake(EngineId.GEMMA, windowSize)
            val router = Router(mapOf(EngineId.GEMMA to engine), network = { false }, tools = tools())
            val now = Instant.parse("2026-12-24T12:00:00Z")
            val memory = MemoryContext.blocks(
                memoryRecords(), now,
                maxCharsLocal = MemoryContext.localMaxChars(windowSize),
            )
            val screen = ScreenContext.blocks(screenSnapshot(), ScreenContext.localMaxChars(windowSize))
            val system = ChatMsg(Role.SYSTEM, "You are concise.\n\nAGENTS.md:\n" + "Follow repo rules. ".repeat(40))
            val summary = ChatMsg(Role.SYSTEM, ContextBudget.summaryMaxChars(ContextBudget.windowFor(windowSize, null)).let { cap ->
                "Earlier in this conversation (30 older exchanges, summarised on this phone):\n- " +
                    "summary fact ".repeat(cap / 14)
            }, summary = true)
            val turns = (0 until 30).flatMap { i ->
                listOf(
                    ChatMsg(Role.USER, "question $i " + "q".repeat(220)),
                    ChatMsg(Role.ASSISTANT, "answer $i " + "a".repeat(220)),
                )
            }
            val lastUser = ChatMsg(Role.USER, "current question " + "z".repeat(300))
            val history = listOf(system, summary) + turns + lastUser
            val req = RouteRequest(
                history = history,
                private = true,
                toolsEnabled = true,
                toolsWanted = true,
                memory = memory,
                screen = screen,
            )
            router.run(req).toList()

            val inputBudget = ContextBudget.windowFor(windowSize, null).inputBudget
            val total = ContextBudget.estimate(engine.lastHistory) + ContextBudget.toolSchemaTokens(engine.lastTools)
            assertTrue("window=$windowSize total=$total budget=$inputBudget", total <= inputBudget)
            assertEquals(13, engine.lastTools.size)
            assertEquals(Role.USER, engine.lastHistory.last().role)
            assertTrue(engine.lastHistory.last().content.isNotEmpty())
        }
        // Window-scaled summary cap and system header bound.
        assertEquals(1_600, ContextBudget.summaryMaxChars(ContextBudget.windowFor(4_096, null)))
        assertEquals(2_400, ContextBudget.summaryMaxChars(ContextBudget.windowFor(8_192, null)))
        assertTrue(ContextBudget.systemHeaderMaxChars(4_096) < ContextBudget.systemHeaderMaxChars(8_192))
    }

    /** (b) Memories below MIN_SCORE inject zero characters; the floor is a hard exclusion. */
    @Test fun below_threshold_memories_inject_zero_chars() {
        val now = Instant.parse("2026-12-24T12:00:00Z")
        val memory = memoryRecords(1).single().copy(
            key = "secret",
            value = JsonPrimitive("the secret fact"),
        )
        val below = MemoryContext.blocks(
            listOf(memory), now,
            relevance = mapOf(memory.recordId to MemorySearch.MIN_SCORE - 0.01f),
        )
        assertEquals("", below.local.text)
        assertEquals("", below.nano.text)
        assertEquals(0, below.local.used)
        assertTrue(below.nano.isEmpty)
        val cleared = MemoryContext.blocks(listOf(memory), now, relevance = mapOf(memory.recordId to 0f))
        assertEquals("", cleared.local.text)
        val passing = MemoryContext.blocks(
            listOf(memory), now,
            relevance = mapOf(memory.recordId to MemorySearch.MIN_SCORE),
        )
        assertTrue(passing.local.text.contains("the secret fact"))
    }

    /** (c) The screen block cap shrinks on the reduced window. */
    @Test fun screen_cap_shrinks_reduced() {
        val snap = screenSnapshot()
        val full = ScreenContext.blocks(snap)
        val reduced = ScreenContext.blocks(snap, ScreenContext.localMaxChars(4_096))
        assertEquals(ScreenContext.LOCAL_MAX_CHARS, full.local.text.length)
        assertEquals(ScreenContext.REDUCED_MAX_CHARS, reduced.local.text.length)
        assertTrue(reduced.local.text.length <= 2_400)
        assertTrue(reduced.local.text.length < full.local.text.length)
        assertEquals(ScreenContext.REDUCED_MAX_CHARS, ScreenContext.localMaxChars(4_096))
        assertEquals(ScreenContext.LOCAL_MAX_CHARS, ScreenContext.localMaxChars(8_192))
        assertEquals(ScreenContext.LOCAL_MAX_CHARS, ScreenContext.localMaxChars(null))
    }

    /** (d) The Secretary envelope is capped at 4,000 chars and keeps the newest messages. */
    @Test fun secretary_envelope_is_capped_and_keeps_the_newest_messages() {
        val messages = (1..25).map { i ->
            ThreadMessage("sender$i", "m$i " + "x".repeat(2_000), i.toLong(), i % 2 == 0)
        }
        val envelope = ContextEnvelope(
            activePackage = "com.whatsapp",
            threadId = "thread-1",
            recentMessages = messages,
            mode = OperatingMode.SECRETARY,
        )
        val payload = envelope.toPromptPayload()
        assertTrue("payload=${payload.length}", payload.length <= ContextEnvelope.SECRETARY_MAX_PAYLOAD_CHARS)
        assertTrue(payload.contains("m25 "))
        assertFalse(payload.contains("m1 "))
        assertTrue(payload.contains("<mode>SECRETARY</mode>"))
    }

    /** (e) The keyboard bare path stays untouched at about 133 tokens. */
    @Test fun keyboard_bare_path_stays_small_and_unchanged() {
        val text = "hey so i just wanted to say that i think we should maybe move the call to friday"
        val spec = PromptBuilder.Spec(refine = RefineAction.TIGHTEN)
        val req = ImeRouterPolicy.request(
            KeyboardPrompt.system(spec, KeyboardSettings(), null),
            KeyboardPrompt.user(spec, text),
        )
        val tokens = ContextBudget.estimate(req.history)
        assertTrue("bare keyboard prompt tokens=$tokens", tokens in 130..140)
        assertEquals(listOf(Role.SYSTEM, Role.USER), req.history.map { it.role })
        assertFalse(req.toolsEnabled)
        assertTrue(req.private)
        assertEquals(null, req.memory)
        assertEquals(null, req.screen)
    }
}
