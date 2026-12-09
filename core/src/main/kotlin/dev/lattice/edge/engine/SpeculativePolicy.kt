package dev.lattice.edge.engine

/**
 * Stored setting for LiteRT-LM speculative decoding (multi-token prediction) on Gemma (#148).
 * Default OFF; the default is only to change after the phone gate has passed.
 */
enum class SpeculativeMode {
    OFF,
    ON;

    companion object {
        val DEFAULT = OFF

        /** Unknown or missing stored values read as [DEFAULT]. */
        fun fromStored(raw: String?): SpeculativeMode = entries.firstOrNull { it.name == raw } ?: DEFAULT
    }
}

/**
 * Whether the process-global speculative decoding flag is set for an engine load.
 * On only when the setting is ON and the engine runs on the GPU backend: NPU is shipped off
 * until its robustness gate passes, and the internal CPU fallback (null backend) is off too.
 */
object SpeculativePolicy {
    data class Decision(val enabled: Boolean, val reason: String)

    fun effective(mode: SpeculativeMode, backend: GemmaBackend?): Decision = when {
        mode == SpeculativeMode.OFF -> Decision(false, "setting off")
        backend == null -> Decision(false, "CPU fallback")
        backend == GemmaBackend.NPU -> Decision(false, "NPU not enabled")
        else -> Decision(true, "enabled on ${backend.name}")
    }

    /** True when the loaded engine was set up for a different mode than [wanted]. */
    fun needsReload(loadedMode: SpeculativeMode?, wanted: SpeculativeMode): Boolean = loadedMode != wanted

    /** Retry the load once with the flag off only when it was on for the failed attempt. */
    fun retryWithoutFlag(flagWasOn: Boolean): Boolean = flagWasOn

    /** Decode speed in tokens per second, or null when there is no usable measurement. */
    fun tokensPerSecond(tokens: Int, millis: Long): Double? =
        if (tokens <= 0 || millis <= 0) null else tokens * 1000.0 / millis
}
