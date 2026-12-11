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

    @Test fun decode_span_starts_at_the_first_output_when_thinking_comes_first() {
        // Thinking from 1.0 s, first reply token at 3.4 s: 180 tokens over 17.0 s, prefill over 0.1 s.
        val thinking = full.copy(firstOutputMs = 1_000)
        assertEquals(180 * 1000.0 / 17_000, thinking.decodeTokPerSec!!, 1e-9)
        assertEquals(4_440 * 1000.0 / 100, thinking.prefillTokPerSec!!, 1e-9)
        assertEquals("~4.4k tok in · TTFT 3.4 s · ~10 tok/s · 18 s", thinking.replyLine())
        assertEquals(thinking, TurnStats.decode(thinking.encode()))
    }

    @Test fun backwards_clock_and_load_after_first_token_give_no_rate() {
        assertNull(full.copy(totalMs = 1_000).decodeTokPerSec)
        assertNull(full.copy(firstOutputMs = 2_000, totalMs = 1_000).decodeTokPerSec)
        assertNull(full.copy(ttftMs = -500).prefillTokPerSec)
        assertNull(full.copy(loadMs = 4_000).prefillTokPerSec)
        assertNull(full.copy(firstOutputMs = 800).prefillTokPerSec)
    }

    @Test fun a_long_line_drops_whole_pairs_and_never_cuts_a_number() {
        val long = full.copy(modelFile = "m".repeat(40), backend = "b".repeat(40), engine = "e".repeat(40),
            parts = PromptPart.entries.associateWith { 1_234_567_890 }, engineTokens = 1_234_567_890)
        val line = long.encode()
        assertTrue(line.length <= TurnStats.MAX_ENCODED)
        line.split(' ').forEach { pair ->
            val v = pair.substringAfter('=')
            if (pair.startsWith("p.")) assertEquals("1234567890", v)
        }
        val back = TurnStats.decode(line)!!
        back.parts.values.forEach { assertEquals(1_234_567_890, it) }
        assertEquals(long.totalMs, back.totalMs)
    }

    @Test fun model_file_is_a_name_never_a_path() {
        val f = full.copy(modelFile = TurnStats.fileWord("/data/user/0/app/files/models/gemma-3n E2B.task"))
        assertEquals("gemma-3n_E2B.task", TurnStats.decode(f.encode())!!.modelFile)
        assertFalse(f.encode().contains("/"))
    }

    @Test fun reply_and_hub_lines() {
        assertEquals("~4.4k tok in · TTFT 3.4 s · ~12 tok/s · 18 s", full.replyLine())
        assertEquals("~4.4k prompt · mem 1.2k · screen 900 · ~12 tok/s", full.hubLine())
        val counted = TurnStats(engine = "OWUI", promptTokensEst = 900, ttftMs = 400, totalMs = 2_400, engineTokens = 10)
        assertEquals("~900 tok in · TTFT 0.4 s · 5.0 tok/s · 2.4 s", counted.replyLine())
        assertEquals("~900 tok in · 0.0 s", TurnStats(engine = "NANO", promptTokensEst = 900).replyLine())
    }

    @Test fun tokens_never_rounds_up_to_ten_point_zero_k() {
        assertEquals("999", TurnStats.tokens(999))
        assertEquals("1.0k", TurnStats.tokens(1_000))
        assertEquals("9.9k", TurnStats.tokens(9_949))
        assertEquals("10k", TurnStats.tokens(9_950))
        assertEquals("10k", TurnStats.tokens(9_960))
        assertEquals("10k", TurnStats.tokens(9_999))
        assertEquals("10k", TurnStats.tokens(10_000))
        assertEquals("12k", TurnStats.tokens(12_999))
    }

    @Test fun seconds_never_rounds_up_to_ten_point_zero() {
        assertEquals("0.4 s", TurnStats.seconds(400))
        assertEquals("9.9 s", TurnStats.seconds(9_949))
        assertEquals("10 s", TurnStats.seconds(9_950))
        assertEquals("10 s", TurnStats.seconds(9_999))
        assertEquals("10 s", TurnStats.seconds(10_000))
        assertEquals("18 s", TurnStats.seconds(18_999))
    }

    @Test fun rate_never_rounds_up_to_ten_point_zero() {
        // engineTokens over 100 s of decode: 994 -> 9.94 tok/s, 997 -> 9.97 tok/s.
        fun line(tokens: Int) = TurnStats(engine = "OWUI", ttftMs = 0, totalMs = 100_000, engineTokens = tokens).replyLine()
        assertEquals("~0 tok in · TTFT 0.0 s · 9.9 tok/s · 100 s", line(994))
        assertEquals("~0 tok in · TTFT 0.0 s · 10 tok/s · 100 s", line(997))
        assertEquals("~0 tok in · TTFT 0.0 s · 10 tok/s · 100 s", line(1_000))
        assertEquals("~0 tok in · TTFT 0.0 s · 12 tok/s · 100 s", line(1_299))
    }

    @Test fun backend_word_cannot_break_the_line() {
        val odd = full.copy(backend = "GPU fast=1")
        assertEquals("GPU_fast_1", TurnStats.decode(odd.encode())!!.backend)
    }
}
