package dev.lattice.edge.avatar.physics

import kotlin.math.sin

/**
 * Where the HellScape foreground tesseract is on screen, in normalized coordinates.
 *
 * The path is a slow two-axis Lissajous drift with a small third harmonic, so the emblem
 * crosses every quadrant and never settles into a plain orbit. It is pure Kotlin so a JVM
 * test can bound it and prove it covers the screen; the Compose layer only maps 0..1 to pixels.
 *
 * The flight is separate from [TesseractAttractor]: that model turns the 4D frame, this one
 * moves the frame over the screen. It does not touch the shared attractor constants synced to
 * the HTML testbed.
 */
class TesseractFlight {
    /** Seconds since the overlay started, advanced by [advance]. */
    var timeSeconds: Double = 0.0
        private set

    /** Advances the flight clock. A negative, zero, or non-finite step changes nothing. */
    fun advance(elapsedSeconds: Double) {
        if (!elapsedSeconds.isFinite() || elapsedSeconds <= 0.0) return
        timeSeconds += elapsedSeconds
    }

    /** Resets the flight clock to the start of the path. */
    fun restart() {
        timeSeconds = 0.0
    }

    /** Normalized horizontal position 0 (left) .. 1 (right) at [t] seconds. */
    fun xAt(t: Double = timeSeconds): Double {
        val s = if (t.isFinite()) t else 0.0
        return (0.5 + 0.34 * sin(X_RATE * s + X_PHASE) + 0.05 * sin(X_HARMONIC * s + X_HARMONIC_PHASE))
            .coerceIn(MIN, MAX)
    }

    /** Normalized vertical position 0 (top) .. 1 (bottom) at [t] seconds. */
    fun yAt(t: Double = timeSeconds): Double {
        val s = if (t.isFinite()) t else 0.0
        return (0.5 + 0.34 * sin(Y_RATE * s + Y_PHASE) + 0.05 * sin(Y_HARMONIC * s + Y_HARMONIC_PHASE))
            .coerceIn(MIN, MAX)
    }

    /** Size multiplier for a little near/far breathing; stays within 0.88..1.12. */
    fun scaleAt(t: Double = timeSeconds): Float {
        val s = if (t.isFinite()) t else 0.0
        return (1.0 + 0.12 * sin(SCALE_RATE * s + SCALE_PHASE)).toFloat()
    }

    companion object {
        const val X_RATE = 0.43
        const val X_PHASE = 0.10
        const val X_HARMONIC = 0.91
        const val X_HARMONIC_PHASE = 0.80

        const val Y_RATE = 0.31
        const val Y_PHASE = 1.30
        const val Y_HARMONIC = 0.73
        const val Y_HARMONIC_PHASE = 2.10

        const val SCALE_RATE = 0.29
        const val SCALE_PHASE = 0.40

        /** The sum of amplitudes is 0.39; clamp slightly wider as a guard. */
        const val MIN = 0.08
        const val MAX = 0.92
    }
}

/**
 * How far Hex has left its home (the Hub's core) since the Hub opened: 0 while it rests in the
 * core for [HOLD_SECONDS], then an ease-in-out to 1 over [LEAVE_SECONDS], after which it is on the
 * normal [TesseractFlight] path. Pure so a JVM test can pin the shape.
 */
object HexLaunch {
    const val HOLD_SECONDS = 1.6
    const val LEAVE_SECONDS = 2.4

    /** 0 (home) .. 1 (on the flight path) at [secondsSinceOpen]; non-finite or negative counts as 0. */
    fun away(secondsSinceOpen: Double): Float {
        val s = if (secondsSinceOpen.isFinite()) secondsSinceOpen else 0.0
        val x = ((s - HOLD_SECONDS) / LEAVE_SECONDS).coerceIn(0.0, 1.0)
        // Smoothstep: leaves gently and joins the path without a kink.
        return (x * x * (3.0 - 2.0 * x)).toFloat()
    }
}

