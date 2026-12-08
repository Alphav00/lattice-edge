package dev.lattice.edge.avatar

/**
 * Poses of the always-on avatar overlay (Candy Cockpit "Val pod", ported). Each pose is one row of
 * an optional user-imported sprite atlas: [AtlasGrid.COLS] cells of [AtlasGrid.CELL_W] x
 * [AtlasGrid.CELL_H] px per row, rows in this enum's order. Without an atlas the overlay draws its
 * own built-in orb and uses only [dot] and [line].
 */
enum class AvatarPose(val frames: Int, val fps: Int, val dot: Long, val label: String, val line: String) {
    IDLE(4, 5, 0xFF22C55E, "Idle", "Here if you need me."),
    TALK(3, 7, 0xFFA855F7, "Talking", "Here is what I found."),
    WAVE(3, 6, 0xFFEC4899, "Greeting", "Hi Chi, I'm on."),
    TUNING(4, 6, 0xFFF36F8C, "Tuning", "Adjusting."),
    APPROVED(4, 8, 0xFF38BDF8, "Done", "Done."),
    ERROR(2, 5, 0xFFEF4444, "Error", "That did not work."),
    STANDBY(3, 3, 0xFFE6CD8A, "Standby", "Resting. Tap anytime."),
    GENERATING(6, 10, 0xFFF68545, "Thinking", "Working on it…");

    val row: Int get() = ordinal

    /**
     * Frame shown [elapsedMs] after the pose started. Reduced motion (animator scale 0, or the
     * system "remove animations" setting) pins the first frame.
     */
    fun frameAt(elapsedMs: Long, reducedMotion: Boolean = false): Int {
        if (reducedMotion || elapsedMs <= 0) return 0
        return ((elapsedMs * fps / 1_000L) % frames).toInt()
    }
}

/** Geometry of the sprite atlas the overlay accepts (same layout as the Candy Cockpit workbench). */
object AtlasGrid {
    const val CELL_W = 192
    const val CELL_H = 288
    const val COLS = 6
    val ROWS: Int = AvatarPose.entries.size
    val WIDTH: Int = CELL_W * COLS
    val HEIGHT: Int = CELL_H * ROWS

    /** Square portrait crop inside a cell, used for the round bubble. */
    const val PORTRAIT_X = 22
    const val PORTRAIT_Y = 14
    const val PORTRAIT_SIZE = 148

    /** Largest atlas file the importer copies (bytes). */
    const val MAX_BYTES = 8L * 1024 * 1024

    /** True when an image of [w] x [h] px has exactly the expected grid. */
    fun accepts(w: Int, h: Int): Boolean = w == WIDTH && h == HEIGHT

    /** Source rectangle (left, top, size) of the portrait for [pose] at [frame]. */
    fun portrait(pose: AvatarPose, frame: Int): IntArray {
        val f = frame.coerceIn(0, pose.frames - 1)
        return intArrayOf(f * CELL_W + PORTRAIT_X, pose.row * CELL_H + PORTRAIT_Y, PORTRAIT_SIZE)
    }
}
