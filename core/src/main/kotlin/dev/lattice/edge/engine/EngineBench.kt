package dev.lattice.edge.engine

import java.util.Locale

/**
 * One timed benchmark run (#144): prefill and decode speed for a synthetic prompt, by numbers only.
 * Times are milliseconds, speeds are tokens per second.
 */
data class BenchRun(
    /** Engine start-up for this run, or null when the engine does not report it. */
    val initMs: Double? = null,
    /** Time to the first generated token. */
    val ttftMs: Double,
    val prefillTokens: Int,
    val decodeTokens: Int,
    val prefillTps: Double,
    val decodeTps: Double,
)

/** Lower quartile, median and upper quartile of one measure across runs. */
data class Spread(val p25: Double, val median: Double, val p75: Double) {
    /** True when the upper quartile is more than twice the lower one: the runs disagree too much to trust. */
    val wide: Boolean get() = p25 > 0.0 && p75 > 2.0 * p25
}

/** The runs of one engine, reduced to spreads. */
data class BenchSummary(
    val runs: Int,
    val ttftMs: Spread,
    val prefillTps: Spread,
    val decodeTps: Spread,
    val initMs: Spread?,
) {
    /** True when any measure that decides speed is too spread out to compare against another build. */
    val unstable: Boolean get() = ttftMs.wide || decodeTps.wide
}

/** Reduces [BenchRun]s to a summary and writes it as text. Pure, so the JVM tests cover it. */
object EngineBench {
    const val DEFAULT_RUNS = 5
    const val DEFAULT_PREFILL_TOKENS = 256
    const val DEFAULT_DECODE_TOKENS = 128

    /**
     * A run from raw timings [prefill ms, first-token ms, decode ms, decoded tokens, prompt tokens], as a
     * native benchmark returns them. Null when the array is short or a time is not positive.
     */
    fun fromTimings(t: DoubleArray): BenchRun? {
        if (t.size < 5) return null
        val (prefillMs, ttftMs, decodeMs) = Triple(t[0], t[1], t[2])
        val decoded = t[3].toInt()
        val prompt = t[4].toInt()
        if (prefillMs <= 0.0 || ttftMs <= 0.0 || decodeMs <= 0.0 || decoded <= 0 || prompt <= 0) return null
        return BenchRun(
            ttftMs = ttftMs,
            prefillTokens = prompt,
            decodeTokens = decoded,
            prefillTps = prompt * 1000.0 / prefillMs,
            decodeTps = decoded * 1000.0 / decodeMs,
        )
    }

    /** Quantile by linear interpolation between the two nearest ranks; [q] is 0..1. */
    fun quantile(values: List<Double>, q: Double): Double {
        require(values.isNotEmpty()) { "no values" }
        val sorted = values.sorted()
        if (sorted.size == 1) return sorted[0]
        val pos = q.coerceIn(0.0, 1.0) * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = minOf(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }

    fun spread(values: List<Double>): Spread =
        Spread(quantile(values, 0.25), quantile(values, 0.5), quantile(values, 0.75))

    /** Summary of [runs], or null when there are none. */
    fun summarize(runs: List<BenchRun>): BenchSummary? {
        if (runs.isEmpty()) return null
        val inits = runs.mapNotNull { it.initMs }
        return BenchSummary(
            runs = runs.size,
            ttftMs = spread(runs.map { it.ttftMs }),
            prefillTps = spread(runs.map { it.prefillTps }),
            decodeTps = spread(runs.map { it.decodeTps }),
            initMs = if (inits.size == runs.size) spread(inits) else null,
        )
    }

    /**
     * One Debug-log detail line: engine, backend, model file name, then the medians.
     * Names and numbers only, never a path or any text.
     */
    fun line(engine: String, backend: String?, modelFile: String?, s: BenchSummary): String = buildString {
        append(engine)
        if (!backend.isNullOrBlank()) append(' ').append(backend)
        if (!modelFile.isNullOrBlank()) append(' ').append(modelFile)
        append(" runs=").append(s.runs)
        append(" ttft=").append(ms(s.ttftMs.median))
        append(" prefill=").append(tps(s.prefillTps.median))
        append(" decode=").append(tps(s.decodeTps.median))
        s.initMs?.let { append(" init=").append(ms(it.median)) }
        if (s.unstable) append(" unstable")
    }

    /** Short readout for the Settings card. */
    fun readout(label: String, s: BenchSummary): String = buildString {
        append(label).append(": first token ").append(ms(s.ttftMs.median))
        append(", read ").append(tps(s.prefillTps.median))
        append(", write ").append(tps(s.decodeTps.median))
        append(" (").append(s.runs).append(if (s.runs == 1) " run" else " runs").append(')')
        if (s.unstable) append(" - runs differ a lot, try again")
    }

    private fun ms(v: Double): String =
        if (v >= 1000.0) String.format(Locale.US, "%.2f s", v / 1000.0) else String.format(Locale.US, "%.0f ms", v)

    private fun tps(v: Double): String = String.format(Locale.US, "%.1f tok/s", v)
}
