package dev.lattice.edge.router

import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstTokenTimesTest {
    private fun samples(vararg warm: Long, load: List<Long> = emptyList()) =
        mapOf(FirstTokenTimes.key(EngineId.GGUF, null) to FirstTokenTimes.Samples(warm.toList(), load))

    @Test fun medianOfOddAndEven() {
        assertEquals(3L, FirstTokenTimes.median(listOf(5, 1, 3)))
        assertEquals(2L, FirstTokenTimes.median(listOf(1, 3)))
        assertNull(FirstTokenTimes.median(emptyList()))
    }

    @Test fun recordSplitsTheLoadOutOfTheFirstTokenTime() {
        val m = FirstTokenTimes.record(emptyMap(), "GEMMA|NPU", ttftMs = 9_000, loadMs = 6_000)
        assertEquals(listOf(3_000L), m.getValue("GEMMA|NPU").warm)
        assertEquals(listOf(6_000L), m.getValue("GEMMA|NPU").load)
    }

    @Test fun recordIgnoresTurnsWithoutAFirstTokenOrAWarmTime() {
        assertEquals(emptyMap<String, FirstTokenTimes.Samples>(), FirstTokenTimes.record(emptyMap(), "NANO", null, null))
        assertEquals(emptyMap<String, FirstTokenTimes.Samples>(), FirstTokenTimes.record(emptyMap(), "NANO", 5_000, 5_000))
    }

    @Test fun recordKeepsOnlyTheNewestSamples() {
        var m: Map<String, FirstTokenTimes.Samples> = emptyMap()
        for (i in 1..20) m = FirstTokenTimes.record(m, "GGUF", i * 100L, null)
        assertEquals(FirstTokenTimes.KEEP, m.getValue("GGUF").warm.size)
        assertEquals(2_000L, m.getValue("GGUF").warm.last())
    }

    @Test fun encodeAndParseRoundTripAndSkipJunk() {
        val m = mapOf("GEMMA|NPU" to FirstTokenTimes.Samples(listOf(1, 2), listOf(9)), "NANO" to FirstTokenTimes.Samples(listOf(5), emptyList()))
        assertEquals(m, FirstTokenTimes.parse(FirstTokenTimes.encode(m)))
        assertEquals(emptyMap<String, FirstTokenTimes.Samples>(), FirstTokenTimes.parse("garbage;;:::;x:y"))
        assertEquals(emptyMap<String, FirstTokenTimes.Samples>(), FirstTokenTimes.parse(""))
    }

    @Test fun tooFewSamplesKeepTheConfiguredWait() {
        val base = FallbackPolicy(waitMillis = 20_000)
        val p = FallbackWaits.measured(base, samples(40_000, 50_000), { null }, { true })
        assertEquals(20_000L, p.waitFor(EngineId.GGUF))
    }

    @Test fun slowEngineWaitComesFromItsMedianWithMargin() {
        val base = FallbackPolicy(waitMillis = 20_000)
        val p = FallbackWaits.measured(base, samples(10_000, 12_000, 14_000), { null }, { true })
        assertEquals(36_000L, p.waitFor(EngineId.GGUF)) // 12 s x 3
    }

    @Test fun coldEngineAddsItsLoadTimeWarmDoesNot() {
        val base = FallbackPolicy(waitMillis = 20_000)
        val s = samples(10_000, 10_000, 10_000, load = listOf(30_000, 34_000))
        assertEquals(30_000L, FallbackWaits.measured(base, s, { null }, { true }).waitFor(EngineId.GGUF))
        assertEquals(62_000L, FallbackWaits.measured(base, s, { null }, { false }).waitFor(EngineId.GGUF)) // 30 s + median load 32 s
    }

    @Test fun measuredWaitNeverShortensTheUsersWaitAndStaysInLimits() {
        val fast = FallbackWaits.measured(FallbackPolicy(waitMillis = 20_000), samples(500, 600, 700), { null }, { true })
        assertEquals(20_000L, fast.waitFor(EngineId.GGUF))
        val huge = FallbackWaits.measured(FallbackPolicy(waitMillis = 5_000), samples(90_000, 90_000, 90_000), { null }, { true })
        assertEquals(FallbackWaits.MAX_MEASURED_WAIT_MILLIS, huge.waitFor(EngineId.GGUF))
        val tiny = FallbackWaits.measured(FallbackPolicy(waitMillis = 1_000), samples(100, 100, 100), { null }, { true })
        assertEquals(FallbackWaits.MIN_MEASURED_WAIT_MILLIS, tiny.waitFor(EngineId.GGUF))
    }

    @Test fun otherEnginesAreUntouched() {
        val p = FallbackWaits.measured(FallbackPolicy(waitMillis = 20_000), samples(30_000, 30_000, 30_000), { null }, { true })
        assertEquals(20_000L, p.waitFor(EngineId.NANO))
        assertTrue(p.waitFor(EngineId.GGUF) > 20_000L)
    }

    @Test fun backendWordSeparatesSamples() {
        val m = FirstTokenTimes.record(emptyMap(), FirstTokenTimes.key(EngineId.GEMMA, "NPU"), 50_000, null)
        assertTrue(FirstTokenTimes.key(EngineId.GEMMA, "GPU") !in m)
    }
}
