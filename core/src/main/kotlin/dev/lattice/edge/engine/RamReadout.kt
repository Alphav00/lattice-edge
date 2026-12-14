package dev.lattice.edge.engine

import java.util.Locale

/** One line of the Status RAM panel. */
data class RamRow(val label: String, val value: String)

/**
 * The RAM panel in Status > Debug: what the phone has, what must stay free, and how large one more
 * model could be at a given context window, all by the [MemoryBudget] rule the engines already obey.
 * Pure numbers; the app feeds it ActivityManager.MemoryInfo.
 */
object RamReadout {
    /** Context windows the panel sizes an extra model for. */
    val WINDOWS = listOf(4_096, 8_192, 16_384, 32_768)

    /** Free memory left for more models once the reserve is kept; never negative. */
    fun headroomBytes(availBytes: Long, totalBytes: Long, lowMemoryThresholdBytes: Long): Long =
        (availBytes - MemoryBudget.reserveBytes(totalBytes, lowMemoryThresholdBytes)).coerceAtLeast(0)

    /**
     * The largest model file that [MemoryBudget.fitsAlongside] accepts at [contextTokens] with
     * [headroomBytes] to spend; 0 when even an empty model does not fit.
     */
    fun largestModelBytes(headroomBytes: Long, contextTokens: Int): Long {
        val left = headroomBytes - MemoryBudget.BASE_OVERHEAD_BYTES - contextTokens.toLong() * MemoryBudget.KV_BYTES_PER_TOKEN
        return if (left <= 0) 0 else (left / MemoryBudget.RESIDENT_FACTOR).toLong()
    }

    /** The panel rows; empty for unknown (non-positive) inputs. [appBytes] is this app's own use, when known. */
    fun rows(totalBytes: Long, availBytes: Long, lowMemoryThresholdBytes: Long, appBytes: Long? = null): List<RamRow> {
        if (totalBytes <= 0 || availBytes <= 0) return emptyList()
        val headroom = headroomBytes(availBytes, totalBytes, lowMemoryThresholdBytes)
        val out = mutableListOf(
            RamRow("Phone RAM", gb(totalBytes)),
            RamRow("Free now", gb(availBytes)),
            RamRow("Must stay free", gb(MemoryBudget.reserveBytes(totalBytes, lowMemoryThresholdBytes))),
            RamRow("Room for more models", gb(headroom)),
        )
        if (appBytes != null && appBytes > 0) out += RamRow("This app uses", gb(appBytes))
        for (w in WINDOWS) {
            val fit = largestModelBytes(headroom, w)
            out += RamRow("Largest extra model, $w-token window", if (fit <= 0) "none fits" else gb(fit))
        }
        return out
    }

    /** [bytes] as "5.2 GB", or "340 MB" under one gigabyte. */
    fun gb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024) String.format(Locale.ROOT, "%.1f GB", mb / 1024) else String.format(Locale.ROOT, "%.0f MB", mb)
    }
}
