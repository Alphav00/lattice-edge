package dev.lattice.edge.avatar

private const val HEXCORE_BLOOM_CAP = 0.26f

/**
 * 5-state operating modes for the HexCore holographic avatar shader and fallback renderer.
 * Mirrors the 5 active HexCore companion states ([STANDBY], [WAVE], [GENERATING], [APPROVED], [ERROR])
 * with every state's bloom strictly capped at [BLOOM_CAP] (`0.26f`) and single-pass [FRAME_BUDGET_MS]
 * (`< 8.3ms` for 120Hz displays).
 */
enum class HexCoreState(
    val shaderModeId: Int,
    val bloomIntensity: Float,
    val spinRateMultiplier: Float,
    val pulseHz: Float,
) {
    STANDBY(
        shaderModeId = 0,
        bloomIntensity = 0.14f,
        spinRateMultiplier = 0.65f,
        pulseHz = 0.45f,
    ),
    WAVE(
        shaderModeId = 1,
        bloomIntensity = 0.20f,
        spinRateMultiplier = 1.0f,
        pulseHz = 1.15f,
    ),
    GENERATING(
        shaderModeId = 2,
        bloomIntensity = 0.24f,
        spinRateMultiplier = 1.45f,
        pulseHz = 1.85f,
    ),
    APPROVED(
        shaderModeId = 3,
        bloomIntensity = 0.26f,
        spinRateMultiplier = 1.10f,
        pulseHz = 1.25f,
    ),
    ERROR(
        shaderModeId = 4,
        bloomIntensity = 0.22f,
        spinRateMultiplier = 1.35f,
        pulseHz = 2.20f,
    );

    init {
        require(bloomIntensity in 0f..HEXCORE_BLOOM_CAP) {
            "HexCoreState.$name bloomIntensity ($bloomIntensity) exceeds cap $HEXCORE_BLOOM_CAP"
        }
    }

    companion object {
        /** Hard ceiling for AGSL holographic bloom intensity. */
        const val BLOOM_CAP = HEXCORE_BLOOM_CAP

        /** Per-frame render budget in milliseconds for 120Hz displays (1000 / 120 = 8.33ms). */
        const val FRAME_BUDGET_MS = 8.3f

        /** Maps any [AvatarPose] onto the 5-state [HexCoreState] modes. */
        fun fromPose(pose: AvatarPose): HexCoreState = when (pose) {
            AvatarPose.IDLE, AvatarPose.STANDBY -> STANDBY
            AvatarPose.WAVE, AvatarPose.TUNING -> WAVE
            AvatarPose.GENERATING -> GENERATING
            AvatarPose.APPROVED, AvatarPose.TALK -> APPROVED
            AvatarPose.ERROR -> ERROR
        }
    }
}
