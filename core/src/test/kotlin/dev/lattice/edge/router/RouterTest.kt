package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryContextBlock
import dev.lattice.edge.memory.MemoryContextBlocks
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.LocalTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterTest {

    private class FakeEngine(
        override val id: EngineId,
        var up: Boolean = true,
        val script: List<ChatEvent> = listOf(ChatEvent.Token("hi from ${id.name}"), ChatEvent.Done),
    ) : ChatEngine {
        var calls = 0
        var lastTools: List<ToolSpec> = emptyList()
        var lastHistory: List<ChatMsg> = emptyList()
        override suspend fun available() = up
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            calls++; lastTools = tools; lastHistory = history
            script.forEach { emit(it) }
        }
    }

    private fun router(
        online: Boolean = true,
        nano: FakeEngine = FakeEngine(EngineId.NANO),
        gemma: FakeEngine = FakeEngine(EngineId.GEMMA),
        owui: FakeEngine = FakeEngine(EngineId.OWUI),
    ) = Router(
        engines = listOf(nano, gemma, owui).associateBy { it.id },
        network = { online },
        tools = LocalTools.specs,
    )

    private fun user(text: String) = listOf(ChatMsg(Role.USER, text))

    @Test fun offline_routes_local_only() = runTest {
        val d = router(online = false).decide(RouteRequest(user("hello"), choice = ModelChoice.Remote("gpt")))
        assertEquals(listOf(EngineId.NANO, EngineId.GEMMA), d.order)
        assertTrue(d.reason.contains("offline"))
    }

    @Test fun remote_override_with_failed_health_goes_local() = runTest {
        val d = router(owui = FakeEngine(EngineId.OWUI, up = false))
            .decide(RouteRequest(user("hello"), mode = RouteMode.REMOTE))
        assertFalse(EngineId.OWUI in d.order)
        assertTrue(d.reason.contains("health"))
    }

    @Test fun private_stays_local_even_with_remote_override_and_cloud_model() = runTest {
        val d = router().decide(
            RouteRequest(user("hello"), mode = RouteMode.REMOTE, private = true, choice = ModelChoice.Remote("big")),
        )
        assertFalse(EngineId.OWUI in d.order)
        assertTrue(d.order.isNotEmpty())
    }

    @Test fun tools_needed_routes_gemma_first_with_tools() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = router(gemma = gemma)
        val req = RouteRequest(user("set a timer for 5 minutes"))
        val d = r.decide(req)
        assertTrue(d.needsTools)
        assertEquals(EngineId.GEMMA, d.order.first())
        r.run(req).toList()
        assertEquals(LocalTools.specs, gemma.lastTools)
    }

    /** #282: a picked GGUF must not take a tool turn; only Gemma can call tools. */
    @Test fun picked_gguf_does_not_take_a_tool_turn() = runTest {
        val nano = FakeEngine(EngineId.NANO)
        val gemma = FakeEngine(EngineId.GEMMA)
        val gguf = FakeEngine(EngineId.GGUF)
        val r = Router(
            engines = listOf(nano, gemma, gguf, FakeEngine(EngineId.OWUI)).associateBy { it.id },
            network = { true },
            tools = LocalTools.specs,
        )
        val req = RouteRequest(
            user("set a timer for 5 minutes"),
            choice = ModelChoice.Local(EngineId.GGUF),
        )
        val d = r.decide(req)
        assertTrue(d.needsTools)
        assertEquals(EngineId.GEMMA, d.order.first())
        assertFalse(EngineId.GGUF in d.order)
        assertFalse(EngineId.NANO in d.order)
        assertTrue(d.reason, d.reason.contains("picked GGUF Local cannot use tools"))
        r.run(req).toList()
        assertEquals(LocalTools.specs, gemma.lastTools)
        assertEquals(0, gguf.calls)
        assertEquals(0, nano.calls)
    }

    /** #282: a tool turn does not fall through to Nano or GGUF after Gemma. */
    @Test fun tool_turn_keeps_non_tool_engines_out_of_the_local_chain() = runTest {
        val d = router().decide(RouteRequest(user("set a timer for 5 minutes")))
        assertTrue(d.needsTools)
        assertEquals(listOf(EngineId.GEMMA, EngineId.OWUI), d.order)
    }

    /** #113: a non-Gemma .litertlm file in the LiteRT-LM engine gets no tool specs. */
    @Test fun litertlm_engine_gets_no_tools_when_the_model_does_not_support_them() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = Router(
            engines = listOf(FakeEngine(EngineId.NANO, up = false), gemma, FakeEngine(EngineId.OWUI)).associateBy { it.id },
            network = { true },
            tools = LocalTools.specs,
            gemmaSupportsTools = { false },
        )
        val req = RouteRequest(user("set a timer for 5 minutes"))
        r.run(req).toList()
        assertEquals(1, gemma.calls)
        assertTrue(gemma.lastTools.isEmpty())
    }

    /** #113: without tool support the LiteRT-LM engine is not preferred for a tool request. */
    @Test fun tools_needed_without_litertlm_tool_support_follows_normal_order() = runTest {
        val nano = FakeEngine(EngineId.NANO)
        val r = Router(
            engines = listOf(nano, FakeEngine(EngineId.GEMMA), FakeEngine(EngineId.OWUI)).associateBy { it.id },
            network = { true },
            tools = LocalTools.specs,
            gemmaSupportsTools = { false },
        )
        val d = r.decide(RouteRequest(user("set a timer for 5 minutes")))
        assertTrue(d.needsTools)
        assertEquals(listOf(EngineId.NANO, EngineId.GEMMA, EngineId.OWUI), d.order)
        assertFalse(d.reason.contains("tools needed: Gemma"))
    }

    @Test fun litertlm_engine_keeps_tools_when_the_model_supports_them() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = Router(
            engines = listOf(FakeEngine(EngineId.NANO), gemma, FakeEngine(EngineId.OWUI)).associateBy { it.id },
            network = { true },
            tools = LocalTools.specs,
            gemmaSupportsTools = { true },
        )
        r.run(RouteRequest(user("set a timer for 5 minutes"))).toList()
        assertEquals(LocalTools.specs, gemma.lastTools)
    }

    @Test fun nano_never_gets_tools_and_short_chat_prefers_nano() = runTest {
        val nano = FakeEngine(EngineId.NANO)
        val r = router(nano = nano)
        val d = r.decide(RouteRequest(user("hello there")))
        assertEquals(EngineId.NANO, d.order.first())
        r.run(RouteRequest(user("hello there"))).toList()
        assertTrue(nano.lastTools.isEmpty())
    }

    @Test fun nano_unavailable_uses_gemma() = runTest {
        val d = router(nano = FakeEngine(EngineId.NANO, up = false)).decide(RouteRequest(user("hello")))
        assertEquals(EngineId.GEMMA, d.order.first())
    }

    @Test fun long_context_goes_to_owui() = runTest {
        val d = router().decide(RouteRequest(user("x".repeat(20_000))))
        assertEquals(EngineId.OWUI, d.order.first())
    }

    @Test fun remote_failure_mid_stream_falls_back_and_marks_engine() = runTest {
        val owui = FakeEngine(
            EngineId.OWUI,
            script = listOf(ChatEvent.Token("partial "), ChatEvent.Error("connection reset")),
        )
        val gemma = FakeEngine(EngineId.GEMMA)
        val events = router(owui = owui, gemma = gemma)
            .run(RouteRequest(user("hello"), mode = RouteMode.REMOTE))
            .toList()

        assertEquals(EngineId.OWUI, (events[0] as RouterEvent.Started).engine)
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertEquals(EngineId.OWUI, fb.from)
        assertTrue(fb.reason.contains("connection reset"))
        val last = events.last() as RouterEvent.Event
        assertEquals(ChatEvent.Done, last.event)
        assertEquals(fb.to, last.engine)
        assertTrue(fb.to.local)
    }

    @Test fun all_engines_fail_reports_error() = runTest {
        val bad = listOf(ChatEvent.Error("boom"))
        val events = router(
            nano = FakeEngine(EngineId.NANO, script = bad),
            gemma = FakeEngine(EngineId.GEMMA, script = bad),
        ).run(RouteRequest(user("hi"), mode = RouteMode.LOCAL)).toList()
        val last = events.last() as RouterEvent.Event
        assertTrue(last.event is ChatEvent.Error)
    }

    @Test fun no_engines_at_all_reports_error() = runTest {
        val events = router(
            online = false,
            nano = FakeEngine(EngineId.NANO, up = false),
            gemma = FakeEngine(EngineId.GEMMA, up = false),
        ).run(RouteRequest(user("hi"))).toList()
        assertTrue((events.single() as RouterEvent.Event).event is ChatEvent.Error)
    }

    @Test fun model_choice_round_trips() {
        listOf(ModelChoice.Auto, ModelChoice.Local(EngineId.GEMMA), ModelChoice.Remote("a:b/c")).forEach {
            assertEquals(it, ModelChoice.decode(it.encode()))
        }
        assertEquals(ModelChoice.Auto, ModelChoice.decode("local:OWUI"))
    }

    /** Server-side tools: an early Working event satisfies the first-output watch, so no fallback. */
    @Test fun working_event_prevents_first_output_fallback() = runTest {
        val slowOwui = object : ChatEngine {
            override val id = EngineId.OWUI
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                emit(ChatEvent.Working("Open WebUI is running tools"))
                kotlinx.coroutines.delay(60_000)
                emit(ChatEvent.Token("done")); emit(ChatEvent.Done)
            }
        }
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = Router(mapOf(EngineId.OWUI to slowOwui, EngineId.GEMMA to gemma), { true }, LocalTools.specs)
        val events = r.run(
            dev.lattice.edge.router.RouteRequest(
                listOf(ChatMsg(dev.lattice.edge.model.Role.USER, "hi")),
                mode = dev.lattice.edge.model.RouteMode.REMOTE,
                fallback = FallbackPolicy(waitMillis = 1_000),
            ),
        ).toList()
        assertTrue(events.none { it is RouterEvent.FellBack })
        assertEquals(0, gemma.calls)
        assertTrue(events.any { it is RouterEvent.Event && it.event == ChatEvent.Token("done") })
    }

    @Test fun ephemeral_request_runs_engine_with_owui_ephemeral_context() = runTest {
        var seen: Boolean? = null
        val owui = object : ChatEngine {
            override val id = EngineId.OWUI
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                seen = kotlinx.coroutines.currentCoroutineContext()[dev.lattice.edge.engine.OwuiEphemeralKey] != null
                emit(ChatEvent.Done)
            }
        }
        val r = Router(mapOf(EngineId.OWUI to owui), { true }, emptyList())
        r.run(RouteRequest(listOf(ChatMsg(dev.lattice.edge.model.Role.USER, "x")), mode = dev.lattice.edge.model.RouteMode.REMOTE, ephemeral = true)).toList()
        assertEquals(true, seen)
        r.run(RouteRequest(listOf(ChatMsg(dev.lattice.edge.model.Role.USER, "x")), mode = dev.lattice.edge.model.RouteMode.REMOTE)).toList()
        assertEquals(false, seen)
    }

    /** A timed-out engine that throws while being cancelled still falls back for the timeout. */
    @Test fun timeout_reason_survives_engine_throwing_on_cancel() = runTest {
        val stuckOwui = object : ChatEngine {
            override val id = EngineId.OWUI
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                // Like a cancelled HTTP call: cancellation surfaces as an IOException.
                try { kotlinx.coroutines.awaitCancellation() } catch (e: kotlinx.coroutines.CancellationException) {
                    throw java.io.IOException("Canceled")
                }
            }
        }
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = Router(mapOf(EngineId.OWUI to stuckOwui, EngineId.GEMMA to gemma), { true }, LocalTools.specs)
        val events = r.run(
            RouteRequest(user("hi"), mode = RouteMode.REMOTE, fallback = FallbackPolicy(waitMillis = 1_000)),
        ).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertTrue(fb.reason, fb.reason.contains("no reply within"))
        assertEquals(1, gemma.calls)
    }

    // ---- Memory Store context: the Router attaches the block for each engine it streams to ----

    private val memory = MemoryContextBlocks(
        nano = MemoryContextBlock("NANO-MEM name=Chi pin=SECRET", 2, 0),
        local = MemoryContextBlock("LOCAL-MEM name=Chi pin=SECRET", 2, 0),
        cloud = MemoryContextBlock("CLOUD-MEM name=Chi", 1, 0),
        localOnlyValues = setOf("SECRET"),
    )

    private fun memoryText(e: FakeEngine): String? = e.lastHistory.singleOrNull { it.memory }?.content

    private fun sawSecret(e: FakeEngine) = e.lastHistory.any { "SECRET" in it.content }

    @Test fun on_device_engines_get_their_local_block_after_the_system_messages() = runTest {
        val nano = FakeEngine(EngineId.NANO)
        val history = listOf(ChatMsg(Role.SYSTEM, "Chi's prompt"), ChatMsg(Role.USER, "what's my name?"))
        router(nano = nano).run(RouteRequest(history, memory = memory)).toList()
        assertEquals("NANO-MEM name=Chi pin=SECRET", memoryText(nano))
        assertEquals(listOf("Chi's prompt", "NANO-MEM name=Chi pin=SECRET", "what's my name?"), nano.lastHistory.map { it.content })
        assertEquals(Role.SYSTEM, nano.lastHistory[1].role)

        val gemma = FakeEngine(EngineId.GEMMA)
        router(nano = FakeEngine(EngineId.NANO, up = false), gemma = gemma).run(RouteRequest(user("hi"), memory = memory)).toList()
        assertEquals("LOCAL-MEM name=Chi pin=SECRET", memoryText(gemma))
    }

    @Test fun owui_gets_the_cloud_block_never_a_local_only_record() = runTest {
        val owui = FakeEngine(EngineId.OWUI)
        val req = RouteRequest(user("hi"), mode = RouteMode.REMOTE, memory = memory)
        router(owui = owui).run(req).toList()
        assertEquals(1, owui.calls)
        assertEquals("CLOUD-MEM name=Chi", memoryText(owui))
        assertFalse(sawSecret(owui))
        // The shared history itself is untouched.
        assertEquals(user("hi"), req.history)
    }

    @Test fun fallback_from_gemma_to_owui_switches_to_the_cloud_block() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA, script = listOf(ChatEvent.Error("boom")))
        val owui = FakeEngine(EngineId.OWUI)
        val events = router(nano = FakeEngine(EngineId.NANO, up = false), gemma = gemma, owui = owui)
            .run(RouteRequest(user("hi"), memory = memory)).toList()
        assertEquals(EngineId.OWUI, events.filterIsInstance<RouterEvent.FellBack>().single().to)
        assertEquals("LOCAL-MEM name=Chi pin=SECRET", memoryText(gemma))
        assertEquals("CLOUD-MEM name=Chi", memoryText(owui))
        assertFalse(sawSecret(owui))
    }

    @Test fun pinned_owui_gets_the_cloud_block() = runTest {
        val owui = FakeEngine(EngineId.OWUI)
        val nano = FakeEngine(EngineId.NANO)
        router(nano = nano, owui = owui)
            .run(RouteRequest(user("hi"), fallback = FallbackPolicy(pin = EngineId.OWUI), memory = memory)).toList()
        assertEquals(1, owui.calls)
        assertEquals(0, nano.calls)
        assertEquals("CLOUD-MEM name=Chi", memoryText(owui))
        assertFalse(sawSecret(owui))
    }

    @Test fun empty_cloud_block_attaches_nothing_to_owui() = runTest {
        val owui = FakeEngine(EngineId.OWUI)
        val onlyLocal = memory.copy(cloud = MemoryContextBlock.EMPTY)
        router(owui = owui).run(RouteRequest(user("hi"), mode = RouteMode.REMOTE, memory = onlyLocal)).toList()
        assertEquals(user("hi"), owui.lastHistory)
    }

    @Test fun local_block_never_changes_the_owui_route_decision() = runTest {
        // ~2,751 tokens of history: under localTokenLimit (3,000); the 2,400-char block (~600) would push it over.
        val history = user("x".repeat(11_000))
        val big = memory.copy(local = MemoryContextBlock("m".repeat(2_400), 30, 0))
        val r = router()
        val without = r.decide(RouteRequest(history))
        val withMem = r.decide(RouteRequest(history, memory = big))
        assertTrue(withMem.reason, withMem.reason.startsWith("short plain chat"))
        assertEquals(without.order, withMem.order)
        assertEquals(EngineId.OWUI, withMem.order.last())
    }

    @Test fun nano_block_counts_toward_the_nano_limit() = runTest {
        // ~476 tokens (within Nano's whole-turn budget): Nano without memory; +750 for the 3,000-char
        // Nano block goes past nanoTokenLimit (1,200).
        val history = user("x".repeat(1_900))
        val big = memory.copy(nano = MemoryContextBlock("m".repeat(3_000), 10, 0))
        assertEquals(EngineId.NANO, router().decide(RouteRequest(history)).order.first())
        assertEquals(EngineId.GEMMA, router().decide(RouteRequest(history, memory = big)).order.first())
        // The larger Gemma block is not what Nano gets, so it does not push the chat off Nano.
        val bigLocalOnly = memory.copy(local = MemoryContextBlock("m".repeat(2_400), 30, 0))
        assertEquals(EngineId.NANO, router().decide(RouteRequest(history, memory = bigLocalOnly)).order.first())
    }

    // ---- A local-only value quoted in an earlier on-device reply is masked before Open WebUI ----

    /** Turn 1 went to Gemma, which quoted the local-only value; turn 2 is the request. */
    private val echoHistory = listOf(
        ChatMsg(Role.SYSTEM, "Chi's prompt"),
        ChatMsg(Role.USER, "what's my door code?"),
        ChatMsg(Role.ASSISTANT, "Your door code is secret, and SECRET again.", EngineId.GEMMA),
        ChatMsg(Role.USER, "thanks, now tell me a joke"),
    )

    private fun leaked(e: FakeEngine) = e.lastHistory.filter { !it.memory }.any { it.content.contains("secret", ignoreCase = true) }

    private fun assertMasked(owui: FakeEngine) {
        assertFalse(owui.lastHistory.toString(), leaked(owui))
        assertEquals(
            "Your door code is ${MemoryContext.REDACTED}, and ${MemoryContext.REDACTED} again.",
            owui.lastHistory.single { it.role == Role.ASSISTANT }.content,
        )
        assertEquals("CLOUD-MEM name=Chi", memoryText(owui))
    }

    @Test fun fallback_from_gemma_to_owui_masks_a_quoted_local_only_value() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA, script = listOf(ChatEvent.Error("boom")))
        val owui = FakeEngine(EngineId.OWUI)
        val req = RouteRequest(echoHistory, memory = memory)
        router(nano = FakeEngine(EngineId.NANO, up = false), gemma = gemma, owui = owui).run(req).toList()
        assertEquals(1, owui.calls)
        assertMasked(owui)
        // On-device engines see the history as stored; the request itself is untouched.
        assertTrue(leaked(gemma))
        assertEquals(echoHistory, req.history)
    }

    @Test fun pinned_owui_masks_a_quoted_local_only_value() = runTest {
        val owui = FakeEngine(EngineId.OWUI)
        router(owui = owui)
            .run(RouteRequest(echoHistory, fallback = FallbackPolicy(pin = EngineId.OWUI), memory = memory)).toList()
        assertEquals(1, owui.calls)
        assertMasked(owui)
    }

    @Test fun remote_masks_a_quoted_local_only_value_even_with_no_cloud_block() = runTest {
        val owui = FakeEngine(EngineId.OWUI)
        router(owui = owui).run(RouteRequest(echoHistory, mode = RouteMode.REMOTE, memory = memory)).toList()
        assertEquals(1, owui.calls)
        assertMasked(owui)

        val bare = FakeEngine(EngineId.OWUI)
        router(owui = bare).run(
            RouteRequest(echoHistory, mode = RouteMode.REMOTE, memory = memory.copy(cloud = MemoryContextBlock.EMPTY)),
        ).toList()
        assertFalse(leaked(bare))
        assertTrue(bare.lastHistory.none { it.memory })
    }

    // ---- Private scratch pad notes: masked in every message to Open WebUI, memory on or off ----

    private val privateNote = "Gate code for the allotment is 7731\nKey under the blue pot"
    private val publicNote = "Buy oat milk on Friday"

    /** What ChatMemory attaches with memories in chat off: empty blocks, the private note masks only. */
    private val notesOnly = MemoryContextBlocks(
        MemoryContextBlock.EMPTY, MemoryContextBlock.EMPTY, MemoryContextBlock.EMPTY,
    ).withMasked(MemoryContext.privateNoteValues(listOf(privateNote)))

    @Test fun a_gemma_reply_quoting_a_private_note_is_masked_on_a_later_owui_turn() = runTest {
        // Turn 1 ran on Gemma, which recalled the private note and quoted it (whole, then one line).
        val history = listOf(
            ChatMsg(Role.USER, "what did I note about the allotment?"),
            ChatMsg(Role.ASSISTANT, "You noted: $privateNote. Also: key under the blue pot.", EngineId.GEMMA),
            ChatMsg(Role.USER, "and what about shopping? $publicNote, right?"),
        )
        val owui = FakeEngine(EngineId.OWUI)
        router(owui = owui).run(RouteRequest(history, mode = RouteMode.REMOTE, memory = notesOnly)).toList()
        assertEquals(1, owui.calls)
        val sent = owui.lastHistory.joinToString("\n") { it.content }
        assertFalse(sent, "7731" in sent)
        assertFalse(sent, "blue pot" in sent)
        assertTrue(MemoryContext.REDACTED in owui.lastHistory.single { it.role == Role.ASSISTANT }.content)
        // A note that is not private is not masked, and no empty memory block is added.
        assertTrue(sent, publicNote in sent)
        assertTrue(owui.lastHistory.none { it.memory })
    }

    @Test fun gemma_still_sees_the_private_note_as_stored() = runTest {
        val history = listOf(ChatMsg(Role.ASSISTANT, "You noted: $privateNote.", EngineId.GEMMA), ChatMsg(Role.USER, "thanks"))
        val gemma = FakeEngine(EngineId.GEMMA)
        router(nano = FakeEngine(EngineId.NANO, up = false), gemma = gemma).run(RouteRequest(history, memory = notesOnly)).toList()
        assertEquals(1, gemma.calls)
        assertTrue(gemma.lastHistory.any { "7731" in it.content })
    }
}
