package dev.lattice.edge.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPresetTest {
    @Test fun decision_preset_is_found_by_its_stored_id() {
        assertEquals(ChatPreset.DECISION, ChatPreset.fromId("decision"))
        assertNull(ChatPreset.fromId(null))
        assertNull(ChatPreset.fromId(""))
        assertNull(ChatPreset.fromId("removed-in-a-later-build"))
    }

    @Test fun decision_instruction_is_short_enough_for_nano_and_names_the_steps() {
        val text = ChatPreset.DECISION.instruction
        assertTrue("instruction is ${text.length} chars", text.length in 400..1_500)
        listOf("options", "criteria", "downside", "Recommend", "confidence").forEach {
            assertTrue("missing '$it'", text.contains(it, ignoreCase = true))
        }
    }

    @Test fun map_round_trips() {
        val m = mapOf(3L to ChatPreset.DECISION, 12L to ChatPreset.DECISION)
        assertEquals(m, ChatPreset.decodeMap(ChatPreset.encodeMap(m)))
        assertEquals("", ChatPreset.encodeMap(emptyMap()))
    }

    @Test fun decode_skips_bad_pairs_and_unknown_presets() {
        val got = ChatPreset.decodeMap("3:decision,,x:decision,5:nope,7,9:decision")
        assertEquals(mapOf(3L to ChatPreset.DECISION, 9L to ChatPreset.DECISION), got)
        assertEquals(emptyMap<Long, ChatPreset>(), ChatPreset.decodeMap(null))
        assertEquals(emptyMap<Long, ChatPreset>(), ChatPreset.decodeMap("  "))
        assertNotNull(ChatPreset.DECISION.label)
    }
}
