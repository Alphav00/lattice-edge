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
        val need = MemoryBudget.residentBytes(fileBytes, contextTokens)
        if (need > totalBytes - lowMemoryThresholdBytes.coerceAtLeast(0)) {
            return Verdict.Refuse(
                "This model needs about ${gb(need)} GB of memory and this phone has ${gb(totalBytes)} GB. Pick a smaller model.",
            )
        }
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

    private fun gb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f", bytes / 1_000_000_000.0)
}
