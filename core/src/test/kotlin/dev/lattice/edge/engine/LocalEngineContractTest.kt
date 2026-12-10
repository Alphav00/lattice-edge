package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalEngineContractTest {
    @Test fun nano_policy_defaults_keep_the_previous_values() {
        val p = NanoPolicy()
        assertEquals("You are Lattice Edge, Chi's concise personal assistant.", p.defaultSystem)
        assertEquals(4_000, p.maxPromptChars)
    }

    @Test fun nano_policy_values_reach_the_prompt() {
        val chat = listOf(ChatMsg(Role.USER, "hi"))
        val p = NanoPolicy(defaultSystem = "Be brief.", maxPromptChars = 100)
        assertEquals("Be brief.\n\nUser: hi\nAssistant:", LocalPrompt.nano(chat, p.defaultSystem, p.maxPromptChars))
        assertThrows(IllegalArgumentException::class.java) { NanoPolicy(maxPromptChars = 0) }
    }

    @Test fun channel_text_becomes_thinking_before_the_answer_token() {
        assertEquals(
            listOf(ChatEvent.Thinking("step 1"), ChatEvent.Token("Answer")),
            LocalStream.events("Answer", linkedMapOf("thought" to "step 1")),
        )
    }

    @Test fun empty_pieces_produce_no_events() {
        assertEquals(emptyList<ChatEvent>(), LocalStream.events("", mapOf("thought" to "")))
        assertEquals(listOf(ChatEvent.Token("x")), LocalStream.events("x"))
    }

    /** The engines live in :app; pin that they use the shared contract instead of their own wiring. */
    @Test fun nano_and_gemma_use_the_shared_contract() {
        var d = File("").absoluteFile
        while (!File(d, "app").isDirectory && d.parentFile != null) d = d.parentFile
        val dir = File(d, "app/src/main/kotlin/dev/lattice/edge/engine")
        val nano = File(dir, "NanoEngine.kt").readText()
        val gemma = File(dir, "GemmaEngine.kt").readText()

        assertTrue("Nano must normalize chunks", "StreamChunkNormalizer()" in nano)
        assertTrue("Nano must read its prompt inputs from NanoPolicy", "policy.defaultSystem" in nano && "policy.maxPromptChars" in nano)
        val buildPrompt = nano.substringAfter("fun buildPrompt(").substringBefore("\n    }")
        assertTrue("Nano must read NanoPolicy (the identity line) for each prompt", "policyProvider()" in buildPrompt)
        assertEquals("Nano must not read NanoPolicy once and keep it", 1, Regex("""policyProvider\(\)""").findAll(nano).count())
        assertTrue("Nano must bind through ToolBinding", "ToolBinding.forNano(tools)" in nano)
        assertTrue("Nano must flush held chunks at the end", "chunks.finish()" in nano)
        assertTrue("the on-device check stays searchable (Runtime verification note in NanoEngine.kt)", "Runtime verification note" in nano)

        assertTrue("Gemma must bind only requested tools", "ToolBinding.forGemma(tools)" in gemma)
        assertTrue("Gemma must run tools through ToolDispatch", "ToolDispatch(" in gemma)
        assertTrue("Gemma must map messages through LocalStream", "LocalStream.events(" in gemma)
        assertFalse("Gemma must not depend on Context", "import android.content.Context" in gemma)
        assertFalse("Gemma must not depend on SettingsRepository", "import dev.lattice.edge.data.SettingsRepository" in gemma)
        assertFalse("Gemma must not bind a whole ToolSet", "tool(toolSet)" in gemma)
    }
}
