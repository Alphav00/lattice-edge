package dev.lattice.edge.engine

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class EngineBenchTest {
    private fun run(ttft: Double, decode: Double, prefill: Double = 100.0, init: Double? = null) =
        BenchRun(initMs = init, ttftMs = ttft, prefillTokens = 256, decodeTokens = 128, prefillTps = prefill, decodeTps = decode)

    @Test
    fun quantile_interpolates_between_ranks() {
        val v = listOf(10.0, 20.0, 30.0, 40.0, 50.0)
        assertEquals(10.0, EngineBench.quantile(v, 0.0), 1e-9)
        assertEquals(20.0, EngineBench.quantile(v, 0.25), 1e-9)
        assertEquals(30.0, EngineBench.quantile(v, 0.5), 1e-9)
        assertEquals(40.0, EngineBench.quantile(v, 0.75), 1e-9)
        assertEquals(25.0, EngineBench.quantile(listOf(10.0, 20.0, 30.0, 40.0), 0.5), 1e-9)
    }

    @Test
    fun quantile_of_one_value_is_that_value() {
        assertEquals(7.0, EngineBench.quantile(listOf(7.0), 0.75), 1e-9)
    }

    @Test
    fun quantile_ignores_input_order() {
        assertEquals(30.0, EngineBench.quantile(listOf(50.0, 10.0, 30.0, 40.0, 20.0), 0.5), 1e-9)
    }

    @Test
    fun summarize_of_no_runs_is_null() {
        assertNull(EngineBench.summarize(emptyList()))
    }

    @Test
    fun summarize_takes_medians_and_counts_runs() {
        val s = EngineBench.summarize(
            listOf(run(300.0, 20.0), run(100.0, 22.0), run(200.0, 21.0)),
        )!!
        assertEquals(3, s.runs)
        assertEquals(200.0, s.ttftMs.median, 1e-9)
        assertEquals(21.0, s.decodeTps.median, 1e-9)
        assertNull(s.initMs)
    }

    @Test
    fun init_spread_needs_every_run_to_report_it() {
        val all = EngineBench.summarize(listOf(run(1.0, 1.0, init = 10.0), run(1.0, 1.0, init = 30.0)))!!
        assertEquals(20.0, all.initMs!!.median, 1e-9)
        val some = EngineBench.summarize(listOf(run(1.0, 1.0, init = 10.0), run(1.0, 1.0)))!!
        assertNull(some.initMs)
    }

    @Test
    fun close_runs_are_stable_and_scattered_runs_are_not() {
        val steady = EngineBench.summarize(listOf(run(100.0, 20.0), run(105.0, 21.0), run(110.0, 20.5)))!!
        assertFalse(steady.unstable)
        val noisy = EngineBench.summarize(listOf(run(100.0, 20.0), run(400.0, 8.0), run(900.0, 4.0), run(150.0, 18.0)))!!
        assertTrue(noisy.unstable)
    }

    @Test
    fun line_has_names_and_numbers_only() {
        val s = EngineBench.summarize(listOf(run(250.0, 18.0, prefill = 120.0, init = 2000.0)))!!
        val line = EngineBench.line("gguf", "cpu", "model-q4.gguf", s)
        assertEquals("gguf cpu model-q4.gguf runs=1 ttft=250 ms prefill=120.0 tok/s decode=18.0 tok/s init=2.00 s", line)
    }

    @Test
    fun line_marks_unstable_runs_and_skips_missing_names() {
        val s = EngineBench.summarize(listOf(run(100.0, 20.0), run(900.0, 4.0), run(950.0, 3.0)))!!
        val line = EngineBench.line("litertlm", null, null, s)
        assertTrue(line.startsWith("litertlm runs=3"))
        assertTrue(line.endsWith(" unstable"))
    }

    @Test
    fun readout_names_the_measures_in_plain_words() {
        val s = EngineBench.summarize(listOf(run(1500.0, 12.0, prefill = 80.0)))!!
        val text = EngineBench.readout("GGUF", s)
        assertEquals("GGUF: first token 1.50 s, read 80.0 tok/s, write 12.0 tok/s (1 run)", text)
    }

    @Test
    fun timings_become_token_rates() {
        val r = EngineBench.fromTimings(doubleArrayOf(500.0, 560.0, 4000.0, 128.0, 256.0))!!
        assertEquals(512.0, r.prefillTps, 1e-9)
        assertEquals(32.0, r.decodeTps, 1e-9)
        assertEquals(560.0, r.ttftMs, 1e-9)
        assertEquals(256, r.prefillTokens)
        assertEquals(128, r.decodeTokens)
    }

    @Test
    fun short_or_zero_timings_are_rejected() {
        assertNull(EngineBench.fromTimings(doubleArrayOf(500.0, 560.0, 4000.0, 128.0)))
        assertNull(EngineBench.fromTimings(doubleArrayOf(0.0, 560.0, 4000.0, 128.0, 256.0)))
        assertNull(EngineBench.fromTimings(doubleArrayOf(500.0, 560.0, 4000.0, 0.0, 256.0)))
    }
}
