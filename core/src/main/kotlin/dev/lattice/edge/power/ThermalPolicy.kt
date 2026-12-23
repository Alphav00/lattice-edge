package dev.lattice.edge.power

/**
 * Device thermal tiers matching Android's `PowerManager.THERMAL_STATUS_*` constants (`0..6`).
 *
 * Pure Kotlin with zero Android imports so policy rules are unit-tested on the JVM and shared
 * across `:app` UI loops and model-admission checks.
 */
enum class ThermalTier(val osStatus: Int) {
    NONE(0),
    LIGHT(1),
    MODERATE(2),
    SEVERE(3),
    CRITICAL(4),
    EMERGENCY(5),
    SHUTDOWN(6),
    ;

    companion object {
        /**
         * Maps an Android `PowerManager.THERMAL_STATUS_*` integer to a [ThermalTier].
         * Negative or unrecognized lower values fall back to [NONE]; values above [SHUTDOWN]
         * clamp to [SHUTDOWN] so the app never misses an overheating signal.
         */
        fun fromOsStatus(status: Int): ThermalTier = when {
            status <= NONE.osStatus -> NONE
            status == LIGHT.osStatus -> LIGHT
            status == MODERATE.osStatus -> MODERATE
            status == SEVERE.osStatus -> SEVERE
            status == CRITICAL.osStatus -> CRITICAL
            status == EMERGENCY.osStatus -> EMERGENCY
            else -> SHUTDOWN
        }
    }
}

/**
 * Read-only thermal policy derived from a [ThermalTier].
 *
 * - [NONE] / [LIGHT]: normal operation (ambient idle loops still gate to [ambientTargetHz],
 *   active bursts may run up to [activeTargetHz]).
 * - [MODERATE]: cap ambient/active animation cadence to a low-power rate and halve the idle
 *   model unload window.
 * - [SEVERE]: pause non-essential ambient animations, signal heavy-model throttle via
 *   [throttleHeavyModels], and aggressively shorten the idle unload window.
 * - [CRITICAL] / [EMERGENCY] / [SHUTDOWN]: pause ambient animations, throttle heavy models,
 *   and set [haltLocalInference] so new local inference requests fail fast with [statusMessage].
 */
data class ThermalPolicy(
    val tier: ThermalTier,
    /** Target frame rate (Hz) for idle/ambient shader loops; `0` means paused. */
    val ambientTargetHz: Int,
    /** Target frame rate (Hz) for active speaking/thinking bursts; `0` means paused. */
    val activeTargetHz: Int,
    /** When true, non-essential ambient shader loops should hold their current frame. */
    val pauseAmbientAnimations: Boolean,
    /** Read-only signal advising callers to throttle heavy local models (no speculative mode coupling). */
    val throttleHeavyModels: Boolean,
    /** When true, new local inference requests must be rejected cleanly with [statusMessage]. */
    val haltLocalInference: Boolean,
    /** Multiplier applied to the default idle model unload window (`1.0` normal, `0.0` immediate). */
    val idleUnloadWindowScale: Double,
    /** User-facing status line when the device is throttled or halted; null during normal operation. */
    val statusMessage: String?,
) {
    /** Returns [statusMessage] when local inference must be halted, or null when allowed to proceed. */
    fun inferenceBlockReason(): String? = if (haltLocalInference) statusMessage else null

    companion object {
        const val NORMAL_AMBIENT_HZ = 24
        const val NORMAL_ACTIVE_HZ = 120
        const val MODERATE_AMBIENT_HZ = 20
        const val MODERATE_ACTIVE_HZ = 30

        val NORMAL: ThermalPolicy = ThermalPolicy(
            tier = ThermalTier.NONE,
            ambientTargetHz = NORMAL_AMBIENT_HZ,
            activeTargetHz = NORMAL_ACTIVE_HZ,
            pauseAmbientAnimations = false,
            throttleHeavyModels = false,
            haltLocalInference = false,
            idleUnloadWindowScale = 1.0,
            statusMessage = null,
        )

        fun forTier(tier: ThermalTier): ThermalPolicy = when (tier) {
            ThermalTier.NONE, ThermalTier.LIGHT -> ThermalPolicy(
                tier = tier,
                ambientTargetHz = NORMAL_AMBIENT_HZ,
                activeTargetHz = NORMAL_ACTIVE_HZ,
                pauseAmbientAnimations = false,
                throttleHeavyModels = false,
                haltLocalInference = false,
                idleUnloadWindowScale = 1.0,
                statusMessage = null,
            )

            ThermalTier.MODERATE -> ThermalPolicy(
                tier = tier,
                ambientTargetHz = MODERATE_AMBIENT_HZ,
                activeTargetHz = MODERATE_ACTIVE_HZ,
                pauseAmbientAnimations = false,
                throttleHeavyModels = false,
                haltLocalInference = false,
                idleUnloadWindowScale = 0.5,
                statusMessage = "Device warm: animation cadence lowered to save power.",
            )

            ThermalTier.SEVERE -> ThermalPolicy(
                tier = tier,
                ambientTargetHz = 0,
                activeTargetHz = MODERATE_AMBIENT_HZ,
                pauseAmbientAnimations = true,
                throttleHeavyModels = true,
                haltLocalInference = false,
                idleUnloadWindowScale = 0.1,
                statusMessage = "Device hot: heavy local models throttled.",
            )

            ThermalTier.CRITICAL, ThermalTier.EMERGENCY, ThermalTier.SHUTDOWN -> ThermalPolicy(
                tier = tier,
                ambientTargetHz = 0,
                activeTargetHz = 0,
                pauseAmbientAnimations = true,
                throttleHeavyModels = true,
                haltLocalInference = true,
                idleUnloadWindowScale = 0.0,
                statusMessage = "Device overheating: local inference paused until it cools down.",
            )
        }

        fun forOsStatus(status: Int): ThermalPolicy = forTier(ThermalTier.fromOsStatus(status))
    }
}
