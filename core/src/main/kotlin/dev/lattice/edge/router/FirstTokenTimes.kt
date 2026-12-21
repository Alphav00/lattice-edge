package dev.lattice.edge.router

import dev.lattice.edge.model.EngineId

/**
 * Measured first-token and model-load times per engine and backend (#274). Numbers and engine words only,
 * never text. Kept as one short string (see [encode]) so it fits one setting.
 *
 * A turn's first-token time includes a cold model load. It is split here: the load goes in [Samples.load],
 * the rest in [Samples.warm], so a warm engine's wait never carries the cost of a load it will not do.
 */
object FirstTokenTimes {
    /** Recent samples kept per list. */
    const val KEEP = 9

    /** Warm samples needed before a measured wait replaces the constants. */
    const val MIN_SAMPLES = 3

    data class Samples(val warm: List<Long> = emptyList(), val load: List<Long> = emptyList())

    /** The setting key for [engine] on [backend] (a backend word such as NPU, or null). */
    fun key(engine: EngineId, backend: String?): String =
        if (backend.isNullOrBlank()) engine.name else "${engine.name}|$backend"

    /** Adds one finished turn. A turn without a first token, or with a non-positive warm time, adds nothing. */
    fun record(all: Map<String, Samples>, key: String, ttftMs: Long?, loadMs: Long?): Map<String, Samples> {
        if (ttftMs == null) return all
        val load = loadMs?.takeIf { it > 0 }
        val warm = ttftMs - (load ?: 0)
        if (warm <= 0) return all
        val old = all[key] ?: Samples()
        val next = Samples(
            warm = (old.warm + warm).takeLast(KEEP),
            load = if (load != null) (old.load + load).takeLast(KEEP) else old.load,
        )
        return all + (key to next)
    }

    fun median(values: List<Long>): Long? {
        if (values.isEmpty()) return null
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** `KEY:w1,w2:l1,l2;KEY2:w1:l1` (warm times, then load times) */
    fun encode(all: Map<String, Samples>): String =
        all.entries.joinToString(";") { (k, v) -> "$k:${v.warm.joinToString(",")}:${v.load.joinToString(",")}" }

    /** Reads [encode]'s string; anything unreadable is skipped. */
    fun parse(text: String): Map<String, Samples> =
        text.split(';').mapNotNull { entry ->
            val parts = entry.split(':')
            if (parts.size != 3 || parts[0].isEmpty()) return@mapNotNull null
            fun nums(s: String) = s.split(',').mapNotNull { it.toLongOrNull()?.takeIf { n -> n > 0 } }.takeLast(KEEP)
            parts[0] to Samples(nums(parts[1]), nums(parts[2]))
        }.toMap()
}
