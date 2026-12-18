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

    @Test fun json_round_trip_and_per_chat_map() {
        assertEquals(defaults, GenerationOptions.decode(defaults.encode()))
        assertEquals(GenerationOptions(), GenerationOptions.decode("not json"))
        val m = mapOf(3L to defaults, 9L to GenerationOptions(seed = 1))
        assertEquals(m, GenerationOptions.decodeMap(GenerationOptions.encodeMap(m)))
        assertEquals(emptyMap<Long, GenerationOptions>(), GenerationOptions.decodeMap(null))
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

    @Test fun default_options_are_default_and_thinking_overrides() {
        assertTrue(GenerationOptions().isDefault)
        val off = GenerationOptions(thinking = false)
        assertEquals(false, GenerationOptions(thinking = true).overriddenBy(off).thinking)
        assertEquals(true, GenerationOptions(thinking = true).overriddenBy(GenerationOptions()).thinking)
    }
}
