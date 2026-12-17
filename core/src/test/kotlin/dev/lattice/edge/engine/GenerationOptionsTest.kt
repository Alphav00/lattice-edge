package dev.lattice.edge.engine

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationOptionsTest {
    private val defaults = GenerationOptions(temperature = 0.7, topK = 40, maxTokens = 512, stop = listOf("###"))

    @Test fun chat_values_override_defaults_field_by_field() {
        val chat = GenerationOptions(temperature = 0.2, seed = 7)
        assertEquals(
            GenerationOptions(temperature = 0.2, topK = 40, maxTokens = 512, seed = 7, stop = listOf("###")),
            defaults.overriddenBy(chat),
        )
        assertEquals(defaults, defaults.overriddenBy(null))
    }

    @Test fun clamped_pulls_values_into_range_and_drops_blank_stops() {
        val c = GenerationOptions(temperature = 9.0, topP = -1.0, topK = 0, maxTokens = 99_999, repeatPenalty = 0.5, seed = -3,
            stop = listOf("", "a", "b", "c", "d", "e")).clamped()
        assertEquals(GenerationOptions(2.0, 0.0, 1, 32768, 1.0, 0, listOf("a", "b", "c", "d")), c)
    }

    @Test fun owui_params_leave_out_ollama_only_keys_for_openai_models() {
        val o = GenerationOptions(temperature = 0.5, topK = 20, repeatPenalty = 1.1, maxTokens = 100, stop = listOf("END"))
        val openai = o.owuiParams(ollama = false)!!
        assertEquals(setOf("temperature", "max_tokens", "stop"), openai.keys)
        assertEquals("END", openai["stop"]!!.jsonArray[0].jsonPrimitive.content)
        val ollama = o.owuiParams(ollama = true)!!
        assertEquals(JsonPrimitive(20), ollama["top_k"])
        assertEquals(JsonPrimitive(1.1), ollama["repeat_penalty"])
    }

    @Test fun default_options_send_nothing() {
        assertNull(GenerationOptions().owuiParams(ollama = true))
        assertTrue(GenerationOptions().isDefault)
        assertFalse(defaults.isDefault)
    }

    @Test fun json_round_trip_and_per_chat_map() {
        assertEquals(defaults, GenerationOptions.decode(defaults.encode()))
        assertEquals(GenerationOptions(), GenerationOptions.decode("not json"))
        val m = mapOf(3L to defaults, 9L to GenerationOptions(seed = 1))
        assertEquals(m, GenerationOptions.decodeMap(GenerationOptions.encodeMap(m)))
        assertEquals(emptyMap<Long, GenerationOptions>(), GenerationOptions.decodeMap(null))
    }

    @Test fun thinking_off_maps_to_think_false_for_ollama_and_reasoning_effort_none_otherwise() {
        val off = GenerationOptions(thinking = false)
        assertEquals(JsonPrimitive(false), off.owuiParams(ollama = true)!!["think"])
        assertEquals(JsonPrimitive("none"), off.owuiParams(ollama = false)!!["reasoning_effort"])
        assertEquals(JsonPrimitive(true), GenerationOptions(thinking = true).owuiParams(ollama = true)!!["think"])
        assertNull(GenerationOptions(thinking = true).owuiParams(ollama = false))
        assertEquals(false, GenerationOptions(thinking = true).overriddenBy(off).thinking)
        assertEquals(true, GenerationOptions(thinking = true).overriddenBy(GenerationOptions()).thinking)
    }

    @Test fun context_size_is_a_field_like_any_other() {
        val app = GenerationOptions(contextTokens = 8192)
        assertEquals(8192, app.overriddenBy(null).contextTokens)
        assertEquals(4096, app.overriddenBy(GenerationOptions(contextTokens = 4096)).contextTokens)
        // A chat that sets nothing keeps the app default, like every other field.
        assertEquals(8192, app.overriddenBy(GenerationOptions()).contextTokens)
    }

    @Test fun context_size_is_clamped_into_the_known_windows() {
        assertEquals(32768, GenerationOptions(contextTokens = 99_999).clamped().contextTokens)
        assertEquals(1024, GenerationOptions(contextTokens = 10).clamped().contextTokens)
        assertNull(GenerationOptions().clamped().contextTokens)
    }
}
