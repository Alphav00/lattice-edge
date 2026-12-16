package dev.lattice.edge.avatar.lab

/**
 * Lab-only constants for the HexCore tesseract testbed.
 *
 * This file is not production code. It is the canonical source for the marked
 * TESSERACT block in docs/lab/hexcore-tesseract-testbed.html.
 *
 * Use decimal literals for every division. Integer division in Kotlin is not
 * the same as JavaScript division, and the sync tool rejects it.
 *
 * These constants are deliberately not the ones in
 * app/src/main/kotlin/dev/lattice/edge/avatar/physics/TesseractAttractor.kt. The page is a
 * lab toy with its own tuning, the app class is production code with its own, and the two
 * are kept apart on purpose: no trace comparison between them is expected.
 */
object TesseractConstants {
    const val STEP_SECONDS = 1.0 / 120.0
    const val STEP_EPSILON = 0.0001
    const val MAX_STEPS_PER_ADVANCE = 8
    const val IDLE_PACE = 0.35

    const val BODY_COUNT = 16
    const val EDGE_COUNT = 32
    const val WALL_STRENGTH = 0.8
    const val PUSH_STRENGTH = 1.0
    const val PUSH_DECAY = 0.92

    const val BASE_RADIUS = 1.0
    const val VIEW_DISTANCE = 4.0
    const val TETHER_STIFFNESS = 0.6
    const val DRAG = 0.08
    const val DRIVE_AMPLITUDE = 0.25
    const val THOMAS_B = 0.18
    const val WALL_START = 0.5

    const val RATE_XY = 0.3
    const val RATE_XW = 0.17
    const val RATE_YW = 0.23
    const val RATE_ZW = 0.11
    const val MOD_XY = 0.9
    const val MOD_XW = 0.7
    const val MOD_YW = 0.8
    const val MOD_ZW = 0.6

    const val FRAME_CLOCK = 1.0
    const val BODY_CLOCK = 1.0
    const val LUNGE_EXPONENT = 2.0
    const val CORE_COUPLING = 0.4
    const val HEXCORE_BLOOM_ALPHA_CAP = 0.35
}
