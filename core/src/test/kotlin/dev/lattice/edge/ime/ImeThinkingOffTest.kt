package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.Router
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Chi 2026-12-19 (keyboard Tone "Can't apply"): a keyboard rewrite's short output cap was spent on thinking.
 * Keyboard turns carry thinking = false to the engine; a chat turn leaves the user's setting alone.
 */
class ImeThinkingOffTest {
    private class Recording(override val id: EngineId) : ChatEngine {
        var turn: TurnContext? = null
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = stream(history, tools, TurnContext())
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
            this@Recording.turn = turn
            emit(ChatEvent.Token("ok")); emit(ChatEvent.Done)
        }
    }

    @Test fun a_keyboard_turn_reaches_the_engine_with_thinking_off() = runTest {
        val gemma = Recording(EngineId.GEMMA)
        Router(mapOf(EngineId.GEMMA to gemma), { true }, emptyList()).run(ImeRouterPolicy.request("Rewrite.", "some text", maxTokens = 128)).toList()
        assertEquals(false, gemma.turn!!.thinking)
        assertEquals(128, gemma.turn!!.maxTokens)
    }

    @Test fun a_chat_turn_keeps_the_thinking_setting() = runTest {
        val gemma = Recording(EngineId.GEMMA)
        Router(mapOf(EngineId.GEMMA to gemma), { true }, emptyList()).run(RouteRequest(listOf(ChatMsg(Role.USER, "hi")))).toList()
        assertNull(gemma.turn!!.thinking)
    }

    @Test fun with_thinking_overrides_only_when_set() {
        val on = GenerationOptions(thinking = true)
        assertEquals(false, on.withThinking(false).thinking)
        assertEquals(true, on.withThinking(null).thinking)
    }

    @Test fun router_forwards_keyboard_sampling_options_and_thinking_to_engine() = runTest {
        val gemma = Recording(EngineId.GEMMA)
        val opts = GenerationOptions(temperature = 0.4, topK = 32, topP = 0.85)
        val req = ImeRouterPolicy.request("Rewrite.", "some text", maxTokens = 256, thinking = true, options = opts)
        Router(mapOf(EngineId.GEMMA to gemma), { true }, emptyList()).run(req).toList()
        assertEquals(true, gemma.turn!!.thinking)
        assertEquals(opts, gemma.turn!!.options)
    }

    @Test fun keyboard_prompt_uses_custom_tone_line_when_configured() {
        val settings = KeyboardSettings(toneLines = mapOf(Tone.FORMAL.name to "Write like a terse legal memo."))
        val sys = KeyboardPrompt.system(PromptBuilder.Spec(tone = Tone.FORMAL), settings, context = null)
        assertEquals(true, sys.contains("Write like a terse legal memo."))
        assertEquals(false, sys.contains(Tone.FORMAL.fragment!!))
    }

    @Test fun keyboard_settings_options_respects_useOpenChatSettings() {
        val own = KeyboardSettings(useOpenChatSettings = false, sampling = KeyboardSampling(temperature = 0.3, topK = 24, topP = 0.8))
        assertEquals(GenerationOptions(temperature = 0.3, topK = 24, topP = 0.8), own.options(null))
        val borrowed = own.copy(useOpenChatSettings = true)
        assertNull(borrowed.options(null))
    }
}
