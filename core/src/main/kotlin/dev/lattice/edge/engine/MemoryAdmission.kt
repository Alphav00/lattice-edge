package dev.lattice.edge.engine

/**
 * Whether a heavy local model may start loading now (#145). Without this a 2.5-3 GB load on a phone low
 * on memory failed late with "Not enough memory", or the process was killed mid-load.
 *
 * Refuses only when the load clearly cannot work, so a phone that loads a model today never gets a false
 * refusal: the model needs more than the whole phone can give ([MemoryBudget.residentBytes] over total
 * memory minus the system's low-memory threshold), or the system already reports low memory and the
 * model needs more than is free. A load that only might be tight is allowed and logged ([Verdict.Warn]).
 * Unknown (non-positive) inputs always allow the load.
 */
object MemoryAdmission {
    sealed interface Verdict {
        data object Ok : Verdict
        /** Allowed, but the model needs more than is free right now; Android may have to close other apps. */
        data class Warn(val neededBytes: Long, val availBytes: Long) : Verdict
        data class Refuse(val message: String) : Verdict
    }

    fun check(
        fileBytes: Long,
        contextTokens: Int?,
        availBytes: Long,
        totalBytes: Long,
        lowMemoryThresholdBytes: Long,
        lowMemory: Boolean,
    ): Verdict {
        if (fileBytes <= 0 || totalBytes <= 0) return Verdict.Ok
        capacity(fileBytes, contextTokens, totalBytes, lowMemoryThresholdBytes)?.let { return Verdict.Refuse(it) }
        val need = MemoryBudget.residentBytes(fileBytes, contextTokens)
        if (availBytes <= 0) return Verdict.Ok
        if (need > availBytes) {
            return if (lowMemory) {
                Verdict.Refuse(
                    "Not enough free memory to load the model (needs about ${gb(need)} GB, ${gb(availBytes)} GB free). Close other apps and try again.",
                )
            } else Verdict.Warn(need, availBytes)
        }
        return Verdict.Ok
    }

    /**
     * The static part of [check]: a message when the model needs more than the whole phone can give (total
     * memory minus the low-memory threshold), so no amount of freeing helps; else null. Unknown
     * (non-positive) inputs allow the load. The coordinator asks this before it releases another engine.
     */
    fun capacity(fileBytes: Long, contextTokens: Int?, totalBytes: Long, lowMemoryThresholdBytes: Long): String? {
        if (fileBytes <= 0 || totalBytes <= 0) return null
        val need = MemoryBudget.residentBytes(fileBytes, contextTokens)
        if (need <= totalBytes - lowMemoryThresholdBytes.coerceAtLeast(0)) return null
        return "This model needs about ${gb(need)} GB of memory and this phone has ${gb(totalBytes)} GB. Pick a smaller model."
    }

    /**
     * Whether background work may open a second conversation on a model already loaded for chat (the
     * background model, Chi 2026-12-17). The weights are shared, so only that conversation's KV cache is new:
     * [contextTokens] times [MemoryBudget.KV_BYTES_PER_TOKEN] (the engine's whole window, the conservative
     * case). Stricter than a cold load because this work is optional and Gemini Nano can do it instead: refused
     * when the system reports low memory, or when it would leave less than [MemoryBudget.reserveBytes] free.
     * Null to go ahead. Unlike [check], unknown (non-positive) memory figures refuse ([MEMORY_UNKNOWN]).
     */
    fun secondConversation(
        contextTokens: Int?,
        availBytes: Long,
        totalBytes: Long,
        lowMemoryThresholdBytes: Long,
        lowMemory: Boolean,
    ): String? {
        if (lowMemory) return "the phone reports low memory"
        // Optional work fails closed (Gemini audit 2026-12-17 finding 3): unknown figures mean Nano does it.
        if (availBytes <= 0 || totalBytes <= 0) return MEMORY_UNKNOWN
        val need = (contextTokens?.takeIf { it > 0 } ?: DEFAULT_WINDOW).toLong() * MemoryBudget.KV_BYTES_PER_TOKEN
        val reserve = MemoryBudget.reserveBytes(totalBytes, lowMemoryThresholdBytes)
        if (availBytes - need < reserve) {
            return "a second conversation needs about ${need / 1_000_000} MB and would leave less than ${reserve / 1_000_000} MB free (${availBytes / 1_000_000} MB free now)"
        }
        return null
    }

    /** [secondConversation]'s answer when the phone's memory figures cannot be read. */
    const val MEMORY_UNKNOWN = "the phone's memory figures are unavailable"

    /** Window assumed for [secondConversation] when the engine's is unknown. */
    const val DEFAULT_WINDOW = 4096

    private fun gb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f", bytes / 1_000_000_000.0)
}
