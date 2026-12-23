package dev.lattice.edge.engine

/**
 * Stored setting for LiteRT-LM speculative decoding (multi-token prediction, MTP) on Gemma (#148).
 *
 * [OFF] is the default until the phone gate records the speedup. [ON] enables MTP: GPU uses ON, and
 * the CPU safety fallback uses [ADAPTIVE], where the Gemma 4 E2B docs advise enabling it selectively.
 * [ADAPTIVE] can also be read from storage.
 */
enum class SpeculativeMode {
    OFF,
    ON,
    ADAPTIVE;

    companion object {
        val DEFAULT = OFF

        /** Unknown or missing stored values read as [DEFAULT]. */
        fun fromStored(raw: String?): SpeculativeMode = entries.firstOrNull { it.name == raw } ?: DEFAULT
    }
}

/**
 * Which LiteRT-LM speculative decoding mode to pass for an engine load.
 *
 * GPU uses ON. The internal CPU safety fallback uses ADAPTIVE, which speculates only while it is
 * measured faster; this protects freeform E2B CPU turns. NPU stays OFF until its MTP path passes
 * the phone gate.
 */
object SpeculativePolicy {
    data class Decision(val enabled: Boolean, val mode: SpeculativeMode, val reason: String)

    fun effective(mode: SpeculativeMode, backend: GemmaBackend?): Decision = when {
        mode == SpeculativeMode.OFF -> Decision(false, SpeculativeMode.OFF, "setting off")
        backend == GemmaBackend.NPU -> Decision(false, SpeculativeMode.OFF, "NPU not enabled")
        mode == SpeculativeMode.ADAPTIVE -> Decision(true, SpeculativeMode.ADAPTIVE, "adaptive on ${backend?.name ?: "CPU"}")
        backend == null -> Decision(true, SpeculativeMode.ADAPTIVE, "adaptive on CPU fallback")
        else -> Decision(true, SpeculativeMode.ON, "enabled on ${backend.name}")
    }

    /** True when the loaded engine was set up for a different mode than [wanted]. */
    fun needsReload(loadedMode: SpeculativeMode?, wanted: SpeculativeMode): Boolean = loadedMode != wanted

    /** Retry the load once without speculative decoding only when it was on for the failed attempt. */
    fun retryWithoutSpeculation(speculativeWasOn: Boolean): Boolean = speculativeWasOn

    /** Decode speed in tokens per second, or null when there is no usable measurement. */
    fun tokensPerSecond(tokens: Int, millis: Long): Double? =
        if (tokens <= 0 || millis <= 0) null else tokens * 1000.0 / millis
}
