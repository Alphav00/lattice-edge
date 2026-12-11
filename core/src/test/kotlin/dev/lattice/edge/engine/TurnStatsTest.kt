package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnStatsTest {
    private val full = TurnStats(
        engine = "GEMMA", backend = "GPU",
        parts = mapOf(PromptPart.SYSTEM to 300, PromptPart.MEMORY to 1_200, PromptPart.SCREEN to 900, PromptPart.HISTORY to 2_000, PromptPart.USER to 40),
        promptTokensEst = 4_440, windowTokens = 8_192, trimmedCount = 2, loadMs = 900, ttftMs = 3_400, totalMs = 18_000,
        outputChars = 700, thinkingChars = 20,
    )

    @Test fun decode_rate_uses_time_after_the_first_token() {
        // (700 + 20) / 4 = 180 tokens over 14.6 s.
        assertEquals(180, full.outputTokens)
        assertEquals(180 * 1000.0 / 14_600, full.decodeTokPerSec!!, 1e-9)
        assertEquals(4_440 * 1000.0 / 2_500, full.prefillTokPerSec!!, 1e-9)
    }

    @Test fun rates_are_null_when_not_computable() {
        assertNull(full.copy(outputChars = 0, thinkingChars = 0).decodeTokPerSec)
        assertNull(full.copy(ttftMs = null).decodeTokPerSec)
        assertNull(full.copy(totalMs = 3_420).decodeTokPerSec)
        assertNull(full.copy(loadMs = 5_000).prefillTokPerSec)
        assertNull(full.copy(promptTokensEst = 0).prefillTokPerSec)
        assertEquals(4_440 * 1000.0 / 3_400, full.copy(loadMs = null).prefillTokPerSec!!, 1e-9)
    }

    @Test fun engine_token_count_beats_the_estimate() {
        val counted = full.copy(engineTokens = 250)
        assertEquals(250, counted.outputTokens)
        assertFalse(counted.outputEstimated)
        assertTrue(full.outputEstimated)
    }

    @Test fun encode_round_trips_and_stays_short() {
        assertEquals(full, TurnStats.decode(full.encode()))
        val bare = TurnStats(engine = "OWUI", totalMs = 10)
        assertEquals(bare, TurnStats.decode(bare.encode()))
        val counted = full.copy(engineTokens = 99)
        assertEquals(counted, TurnStats.decode(counted.encode()))
        val all = full.copy(parts = PromptPart.entries.associateWith { 123_456 }, engineTokens = 123_456, backend = "B".repeat(80))
        assertTrue(all.encode().length <= TurnStats.MAX_ENCODED)
        assertNull(TurnStats.decode("in=5 total=9"))
    }

    @Test fun reply_and_hub_lines() {
        assertEquals("~4.4k tok in · TTFT 3.4 s · ~12 tok/s · 18 s", full.replyLine())
        assertEquals("~4.4k prompt · mem 1.2k · screen 900 · ~12 tok/s", full.hubLine())
        val counted = TurnStats(engine = "OWUI", promptTokensEst = 900, ttftMs = 400, totalMs = 2_400, engineTokens = 10)
        assertEquals("~900 tok in · TTFT 0.4 s · 5.0 tok/s · 2.4 s", counted.replyLine())
        assertEquals("~900 tok in · 0.0 s", TurnStats(engine = "NANO", promptTokensEst = 900).replyLine())
    }

    @Test fun backend_word_cannot_break_the_line() {
        val odd = full.copy(backend = "GPU fast=1")
        assertEquals("GPU_fast_1", TurnStats.decode(odd.encode())!!.backend)
    }
}
