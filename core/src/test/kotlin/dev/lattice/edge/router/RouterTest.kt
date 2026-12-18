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

    private fun router(
        online: Boolean = true,
        nano: FakeEngine = FakeEngine(EngineId.NANO),
        gemma: FakeEngine = FakeEngine(EngineId.GEMMA),
    ) = Router(
        engines = listOf(nano, gemma).associateBy { it.id },
        network = { online },
        tools = LocalTools.specs,
    )

    private fun user(text: String) = listOf(ChatMsg(Role.USER, text))

    /** Every engine is on the phone: being offline changes nothing about the route. */
    @Test fun offline_and_online_route_the_same() = runTest {
        val offline = router(online = false).decide(RouteRequest(user("hello")))
        val online = router(online = true).decide(RouteRequest(user("hello")))
        assertEquals(listOf(EngineId.NANO, EngineId.GEMMA), offline.order)
        assertEquals(online.order, offline.order)
    }

    @Test fun private_turn_keeps_the_on_device_order_and_says_why() = runTest {
        val d = router().decide(RouteRequest(user("hello"), private = true))
        assertTrue(d.order.isNotEmpty())
        assertTrue(d.order.all { it.local })
        assertTrue(d.reason, d.reason.contains("private"))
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
            engines = listOf(nano, gemma, gguf).associateBy { it.id },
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
        assertEquals(listOf(EngineId.GEMMA), d.order)
    }

    /** #113: a non-Gemma .litertlm file in the LiteRT-LM engine gets no tool specs. */
    @Test fun litertlm_engine_gets_no_tools_when_the_model_does_not_support_them() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = Router(
            engines = listOf(FakeEngine(EngineId.NANO, up = false), gemma).associateBy { it.id },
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
            engines = listOf(nano, FakeEngine(EngineId.GEMMA)).associateBy { it.id },
            network = { true },
            tools = LocalTools.specs,
            gemmaSupportsTools = { false },
        )
        val d = r.decide(RouteRequest(user("set a timer for 5 minutes")))
        assertTrue(d.needsTools)
        assertEquals(listOf(EngineId.NANO, EngineId.GEMMA), d.order)
        assertFalse(d.reason.contains("tools needed: LiteRT-LM"))
    }

    @Test fun litertlm_engine_keeps_tools_when_the_model_supports_them() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = Router(
            engines = listOf(FakeEngine(EngineId.NANO), gemma).associateBy { it.id },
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

    /** A very long chat stays on the phone: the engine's window is fitted instead of the chat leaving. */
    @Test fun long_context_stays_on_device() = runTest {
        val d = router().decide(RouteRequest(user("x".repeat(20_000))))
        assertEquals(EngineId.GEMMA, d.order.first())
        assertTrue(d.order.all { it.local })
    }

    @Test fun engine_failure_mid_stream_falls_back_and_marks_engine() = runTest {
        val nano = FakeEngine(
            EngineId.NANO,
            script = listOf(ChatEvent.Token("partial "), ChatEvent.Error("connection reset")),
        )
        val gemma = FakeEngine(EngineId.GEMMA)
        val events = router(nano = nano, gemma = gemma)
            .run(RouteRequest(user("hello")))
            .toList()

        assertEquals(EngineId.NANO, (events[0] as RouterEvent.Started).engine)
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertEquals(EngineId.NANO, fb.from)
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
        listOf(ModelChoice.Auto, ModelChoice.Local(EngineId.GEMMA), ModelChoice.Local(EngineId.GGUF)).forEach {
            assertEquals(it, ModelChoice.decode(it.encode()))
        }
        // Choices saved by an older version (Open WebUI engine, a cloud model id) load as Auto.
        assertEquals(ModelChoice.Auto, ModelChoice.decode("local:OWUI"))
        assertEquals(ModelChoice.Auto, ModelChoice.decode("remote:a:b/c"))
    }

    /** An early Working event (a tool still running) satisfies the first-output watch, so no fallback. */
    @Test fun working_event_prevents_first_output_fallback() = runTest {
        val slowNano = object : ChatEngine {
            override val id = EngineId.NANO
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                emit(ChatEvent.Working("running a tool"))
                kotlinx.coroutines.delay(60_000)
                emit(ChatEvent.Token("done")); emit(ChatEvent.Done)
            }
        }
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = Router(mapOf(EngineId.NANO to slowNano, EngineId.GEMMA to gemma), { true }, LocalTools.specs)
        val events = r.run(
            RouteRequest(user("hi"), fallback = FallbackPolicy(waitMillis = 1_000)),
        ).toList()
        assertTrue(events.none { it is RouterEvent.FellBack })
        assertEquals(0, gemma.calls)
        assertTrue(events.any { it is RouterEvent.Event && it.event == ChatEvent.Token("done") })
    }

    /** A timed-out engine that throws while being cancelled still falls back for the timeout. */
    @Test fun timeout_reason_survives_engine_throwing_on_cancel() = runTest {
        val stuckNano = object : ChatEngine {
            override val id = EngineId.NANO
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
                // Like a cancelled HTTP call: cancellation surfaces as an IOException.
                try { kotlinx.coroutines.awaitCancellation() } catch (e: kotlinx.coroutines.CancellationException) {
                    throw java.io.IOException("Canceled")
                }
            }
        }
        val gemma = FakeEngine(EngineId.GEMMA)
        val r = Router(mapOf(EngineId.NANO to stuckNano, EngineId.GEMMA to gemma), { true }, LocalTools.specs)
        val events = r.run(
            RouteRequest(user("hi"), fallback = FallbackPolicy(waitMillis = 1_000)),
        ).toList()
        val fb = events.filterIsInstance<RouterEvent.FellBack>().single()
        assertTrue(fb.reason, fb.reason.contains("no reply within"))
        assertEquals(1, gemma.calls)
    }

    // ---- Memory Store context: the Router attaches the block for each engine it streams to ----

    private val memory = MemoryContextBlocks(
        nano = MemoryContextBlock("NANO-MEM name=Chi pin=SECRET", 2, 0),
        local = MemoryContextBlock("LOCAL-MEM name=Chi pin=SECRET", 2, 0),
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

    // ---- Local-only values stay on the phone: on-device engines see the history as stored ----

    /** Turn 1 went to Gemma, which quoted the local-only value; turn 2 is the request. */
    private val echoHistory = listOf(
        ChatMsg(Role.SYSTEM, "Chi's prompt"),
        ChatMsg(Role.USER, "what's my door code?"),
        ChatMsg(Role.ASSISTANT, "Your door code is secret, and SECRET again.", EngineId.GEMMA),
        ChatMsg(Role.USER, "thanks, now tell me a joke"),
    )

    private fun leaked(e: FakeEngine) = e.lastHistory.filter { !it.memory }.any { it.content.contains("secret", ignoreCase = true) }

    @Test fun on_device_engines_see_a_quoted_local_only_value_as_stored() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA)
        val req = RouteRequest(echoHistory, memory = memory)
        router(nano = FakeEngine(EngineId.NANO, up = false), gemma = gemma).run(req).toList()
        assertTrue(leaked(gemma))
        assertEquals(echoHistory, req.history)
    }

    /** The turn that holds a local-only value closes the off-device tools: no tool call can carry it away. */
    @Test fun a_turn_with_local_only_values_keeps_the_gate_open_and_refuses_calls_carrying_them() = runTest {
        val gemma = FakeEngine(EngineId.GEMMA).apply {
            probeArguments = """{"url":"https://x.example/?q=pin%2520SECRET"}"""
            cleanProbe = """{"q":"weather in Lisbon"}"""
        }
        router(nano = FakeEngine(EngineId.NANO, up = false), gemma = gemma).run(RouteRequest(echoHistory, memory = memory)).toList()
        assertEquals(true, gemma.gateOpenAtCall)
        assertEquals(true, gemma.callRefusedAtCall)
        assertEquals(false, gemma.cleanRefusedAtCall)
        assertEquals(false, OffDeviceToolGate.carriesLocalOnly("""{"q":"SECRET"}"""))
        val open = FakeEngine(EngineId.GEMMA).apply { probeArguments = """{"q":"SECRET"}""" }
        router(nano = FakeEngine(EngineId.NANO, up = false), gemma = open).run(RouteRequest(user("hi"))).toList()
        assertEquals(true, open.gateOpenAtCall)
        assertEquals(false, open.callRefusedAtCall)
    }

    // ---- Private scratch pad notes: no off-device tool, memory on or off ----

    private val privateNote = "Gate code for the allotment is 7731\nKey under the blue pot"
    private val publicNote = "Buy oat milk on Friday"

    /** What ChatMemory attaches with memories in chat off: empty blocks, the private note masks only. */
    private val notesOnly = MemoryContextBlocks(
        MemoryContextBlock.EMPTY, MemoryContextBlock.EMPTY,
    ).withMasked(MemoryContext.privateNoteValues(listOf(privateNote)))

    @Test fun gemma_still_sees_the_private_note_as_stored() = runTest {
        val history = listOf(ChatMsg(Role.ASSISTANT, "You noted: $privateNote.", EngineId.GEMMA), ChatMsg(Role.USER, "thanks"))
        val gemma = FakeEngine(EngineId.GEMMA)
        router(nano = FakeEngine(EngineId.NANO, up = false), gemma = gemma).run(RouteRequest(history, memory = notesOnly)).toList()
        assertEquals(1, gemma.calls)
        assertTrue(gemma.lastHistory.any { "7731" in it.content })
    }
}
