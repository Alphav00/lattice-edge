package dev.lattice.edge.engine

import java.io.File

/**
 * CPU cores grouped by their top clock speed (#147). Phones mix fast and slow cores, and a llama.cpp
 * decode step waits for its slowest thread, so decode runs on the fast clusters only.
 */
class CpuTopology(
    /** Top clock speed per core in kHz, or null for a core whose speed could not be read. */
    val maxFreqKhz: List<Long?>,
) {
    /** Thread count for llama.cpp: every core except the slowest cluster, within 2..8. */
    fun decodeThreads(fallbackCores: Int): Int {
        val known = maxFreqKhz.filterNotNull().filter { it > 0 }
        if (known.isEmpty() || known.size != maxFreqKhz.size) return fallbackCores.coerceIn(MIN_THREADS, MAX_THREADS)
        val slowest = known.min()
        val fast = known.count { it > slowest }
        val pick = if (fast == 0) known.size else fast
        return pick.coerceIn(MIN_THREADS, MAX_THREADS)
    }

    companion object {
        const val MIN_THREADS = 2
        const val MAX_THREADS = 8

        /** Reads `cpu<N>/cpufreq/cpuinfo_max_freq` under [root]. An unreadable core reads as null. */
        fun fromSysfs(root: File = File("/sys/devices/system/cpu")): CpuTopology {
            val cores = root.listFiles { f -> f.isDirectory && CORE_DIR.matches(f.name) }
                ?.sortedBy { it.name.removePrefix("cpu").toInt() }
                .orEmpty()
            return CpuTopology(
                cores.map { core ->
                    runCatching { File(core, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
                },
            )
        }

        private val CORE_DIR = Regex("cpu[0-9]+")
    }
}
