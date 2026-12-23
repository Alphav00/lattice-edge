package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.NetworkMonitor
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.Router
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class RewriteCapTest {
    @Test
    fun short_source_uses_floor_and_long_source_scales_by_1_5x() {
        assertEquals(RewriteCap.FLOOR, RewriteCap.maxTokens("Fix this."))

        val longText = "word ".repeat(212) // ~1060 chars, matching #83/#95 baseline
        val expected = ceil(ContextBudget.estimate(longText) * RewriteCap.MULTIPLIER).toInt()
        assertTrue(expected > RewriteCap.FLOOR)
        assertEquals(expected, RewriteCap.maxTokens(longText))

        val hugeText = "a".repeat(100_000)
        assertEquals(GenerationOptions.RANGES.maxTokens.last, RewriteCap.maxTokens(hugeText))
    }

    @Test
    fun cjk_source_uses_dense_token_estimate() {
        val cjk = "漢".repeat(120)
        val expected = ceil(120 * RewriteCap.MULTIPLIER).toInt()
        assertEquals(expected, RewriteCap.maxTokens(cjk))
    }

    @Test
    fun forRun_applies_only_to_in_place_rewrites() {
        val text = "word ".repeat(120)
        assertNotNull(RewriteCap.forRun(PromptBuilder.Spec(refine = RefineAction.TIGHTEN), text))
        assertNotNull(RewriteCap.forRun(PromptBuilder.Spec(refine = RefineAction.POLISH), text))
        assertNotNull(RewriteCap.forRun(PromptBuilder.Spec(tone = Tone.FORMAL), text))
        assertNotNull(RewriteCap.forRun(PromptBuilder.Spec(length = Length.SHORTER), text))

        assertNull(RewriteCap.forRun(PromptBuilder.Spec(refine = RefineAction.DECONSTRUCT), text))
        assertNull(RewriteCap.forRun(PromptBuilder.Spec(macros = setOf(Macro.AUDIT)), text))
        assertNull(RewriteCap.forRun(PromptBuilder.Spec(translateTo = "Spanish"), text))
        assertNull(RewriteCap.forRun(PromptBuilder.Spec(savedBody = "Summarize: {{text}}"), text))
    }

    @Test
    fun generation_options_cappedAt_respects_tighter_user_limit() {
        val uncapped = GenerationOptions()
        assertEquals(uncapped, uncapped.cappedAt(null))
        assertEquals(200, uncapped.cappedAt(200).maxTokens)

        val tighter = GenerationOptions(maxTokens = 64)
        assertEquals(64, tighter.cappedAt(200).maxTokens)

        val looser = GenerationOptions(maxTokens = 2048)
        assertEquals(200, looser.cappedAt(200).maxTokens)
    }

    @Test
    fun ime_router_policy_carries_and_logs_maxTokens() {
        val req = ImeRouterPolicy.request("sys", "usr", maxTokens = 256)
        assertEquals(256, req.maxTokens)

        assertEquals("on-device; maxTokens=256", ImeRouterPolicy.logWords(maxTokens = 256))
        assertEquals("on-device", ImeRouterPolicy.logWords(maxTokens = null))
        assertEquals("on-device; private=on", ImeRouterPolicy.logWords(privateMode = true))
    }

    @Test
    fun router_forwards_request_maxTokens_into_engine_turn_context() = runTest {
        var seenTurn: TurnContext? = null
        val fake = object : ChatEngine {
            override val id: EngineId = EngineId.GEMMA
            override suspend fun available(): Boolean = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
                flowOf(ChatEvent.Token("ok"), ChatEvent.Done)
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> {
                seenTurn = turn
                return stream(history, tools)
            }
        }
        val router = Router(
            engines = mapOf(EngineId.GEMMA to fake),
            network = NetworkMonitor { false },
            tools = emptyList(),
        )
        router.run(
            RouteRequest(
                history = listOf(ChatMsg(Role.USER, "hello")),
                mode = RouteMode.LOCAL,
                private = true,
                toolsEnabled = false,
                maxTokens = 192,
            ),
        ).collect()

        assertEquals(192, seenTurn?.maxTokens)
    }

    @Test
    fun forRun_honors_custom_multiplier_and_floor() {
        val short = "Fix this."
        assertEquals(256, RewriteCap.forRun(PromptBuilder.Spec(refine = RefineAction.TIGHTEN), short, multiplier = 1.0, floor = 256))
        val longText = "word ".repeat(200)
        val expected = ceil(ContextBudget.estimate(longText) * 2.0).toInt()
        assertEquals(expected, RewriteCap.forRun(PromptBuilder.Spec(refine = RefineAction.POLISH), longText, multiplier = 2.0, floor = 64))
    }
}
