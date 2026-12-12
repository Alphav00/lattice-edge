package dev.lattice.edge.engine

/**
 * Whether a second heavy local model may load while another stays loaded (Chi, 2026-12-12: keep a
 * small LiteRT-LM and a GGUF side by side so Auto stops paying a cold load per engine). Pure numbers,
 * so the rule is unit-tested on the JVM; the app feeds it ActivityManager.MemoryInfo.
 *
 * Conservative on purpose: a model is assumed to take its file size times [RESIDENT_FACTOR] plus
 * [OVERHEAD_BYTES] (runtime, KV cache, activations), and after the load the phone must still have
 * [reserveBytes] free. Two 2.5-3 GB models on a 12 GB phone do not pass; a 0.5 GB and a 2 GB one do.
 */
object MemoryBudget {
    const val RESIDENT_FACTOR = 1.25
    const val OVERHEAD_BYTES = 512L * 1024 * 1024
    /** Share of total memory that must stay free after the load. */
    const val RESERVE_PERCENT = 20

    /** Bytes a model file of [fileBytes] is expected to take once loaded. */
    fun residentBytes(fileBytes: Long): Long = (fileBytes * RESIDENT_FACTOR).toLong() + OVERHEAD_BYTES

    /** Memory that must stay free: the larger of twice the system's low-memory threshold and [RESERVE_PERCENT] of total. */
    fun reserveBytes(totalBytes: Long, lowMemoryThresholdBytes: Long): Long =
        maxOf(lowMemoryThresholdBytes * 2, totalBytes / 100 * RESERVE_PERCENT)

    /**
     * True when a model of [nextFileBytes] can load with [availBytes] free now (other models already
     * loaded are counted in it) and still leave [reserveBytes]. False for any unknown (non-positive) input.
     */
    fun fitsAlongside(nextFileBytes: Long, availBytes: Long, totalBytes: Long, lowMemoryThresholdBytes: Long): Boolean {
        if (nextFileBytes <= 0 || availBytes <= 0 || totalBytes <= 0) return false
        return availBytes - residentBytes(nextFileBytes) >= reserveBytes(totalBytes, lowMemoryThresholdBytes)
    }
}
