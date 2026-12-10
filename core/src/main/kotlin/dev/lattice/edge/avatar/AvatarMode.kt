package dev.lattice.edge.avatar

/**
 * Visual rendering mode for the floating companion avatar.
 * Persisted in [dev.lattice.edge.data.SettingsRepository].
 */
enum class AvatarMode(val label: String) {
    /** Procedural Canvas Lattice HexCore inside concentric cyan-to-violet waveform rings. */
    HEXCORE("HexCore"),
    /** Built-in candy orb with pose-driven expression. */
    ORB("Orb"),
    /** User-imported 8-row sprite sheet atlas (falls back to Orb when no atlas is loaded). */
    SPRITE("Sprite");

    companion object {
        val DEFAULT: AvatarMode = HEXCORE

        fun fromStored(raw: String?): AvatarMode = when (raw) {
            "ORB" -> ORB
            "SPRITE" -> SPRITE
            else -> HEXCORE
        }
    }
}
