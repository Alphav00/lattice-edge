package dev.lattice.edge.avatar

/** Which screen edge the bubble rests on (Candy Cockpit v3.4.0 pill edge snap, ported). */
enum class DockEdge { LEFT, RIGHT;
    companion object {
        /** Stored value back to an edge; anything unknown is [RIGHT]. */
        fun fromStored(v: String?): DockEdge = entries.firstOrNull { it.name == v } ?: RIGHT
    }
}

/** Placement arithmetic for the floating bubble, in px. Pure, so it is tested on the JVM. */
object EdgeDock {
    /** Default bubble diameter in dp (mockup 3: 60 px bubble). The user can change it in Status. */
    const val BUBBLE_DP = 60
    /** Smallest bubble the size setting allows: still a 48 dp touch target with the border. */
    const val MIN_BUBBLE_DP = 48
    /** Largest bubble the size setting allows. */
    const val MAX_BUBBLE_DP = 120
    /** Slider step, dp. */
    const val BUBBLE_STEP_DP = 4

    /** A stored size back to an allowed diameter: clamped and snapped to [BUBBLE_STEP_DP]; null is the default. */
    fun bubbleDp(stored: Int?): Int {
        val v = (stored ?: BUBBLE_DP).coerceIn(MIN_BUBBLE_DP, MAX_BUBBLE_DP)
        return MIN_BUBBLE_DP + (v - MIN_BUBBLE_DP + BUBBLE_STEP_DP / 2) / BUBBLE_STEP_DP * BUBBLE_STEP_DP
    }
    /** Gap kept between the bubble and the screen edge, dp. */
    const val MARGIN_DP = 6
    /** Movement below this many dp is a tap, not a drag. */
    const val TOUCH_SLOP_DP = 8

    /** Edge nearest to the bubble's horizontal centre. A centre exactly in the middle goes right. */
    fun snap(centerX: Int, screenW: Int): DockEdge = if (centerX * 2 < screenW) DockEdge.LEFT else DockEdge.RIGHT

    /** Window x for a bubble of [bubble] px docked on [edge]. */
    fun dockedX(edge: DockEdge, screenW: Int, bubble: Int, margin: Int): Int =
        if (edge == DockEdge.LEFT) margin else (screenW - bubble - margin).coerceAtLeast(margin)

    /** Keeps the bubble fully between the top and bottom insets. */
    fun clampY(y: Int, screenH: Int, bubble: Int, topInset: Int, bottomInset: Int): Int {
        val min = topInset
        val max = (screenH - bottomInset - bubble).coerceAtLeast(min)
        return y.coerceIn(min, max)
    }

    /** Stored y as a fraction of the usable height (survives rotation and resolution changes). */
    fun toFraction(y: Int, screenH: Int, bubble: Int): Float {
        val span = (screenH - bubble).coerceAtLeast(1)
        return (y.toFloat() / span).coerceIn(0f, 1f)
    }

    fun fromFraction(f: Float, screenH: Int, bubble: Int): Int {
        val span = (screenH - bubble).coerceAtLeast(0)
        val safe = if (f.isNaN()) DEFAULT_Y_FRACTION else f.coerceIn(0f, 1f)
        return (safe * span).toInt()
    }

    const val DEFAULT_Y_FRACTION = 0.38f

    /** The ask panel never takes more than this share of the screen height. */
    const val PANEL_MAX_PERCENT = 60

    fun panelMaxHeight(screenH: Int): Int = (screenH.coerceAtLeast(0).toLong() * PANEL_MAX_PERCENT / 100).toInt()
}

/**
 * Tells a tap from a drag by touch slop: movement stays a tap until the finger has gone further than
 * [slopPx] from where it went down; from then on the gesture is a drag. Uses raw screen coordinates,
 * so the window moving under the finger does not feed back into the distance.
 */
class DragGate(private val slopPx: Float) {
    private var downX = 0f
    private var downY = 0f
    var dragging: Boolean = false
        private set

    fun down(x: Float, y: Float) { downX = x; downY = y; dragging = false }

    /** Returns true once the gesture is a drag. */
    fun move(x: Float, y: Float): Boolean {
        if (!dragging) {
            val dx = x - downX
            val dy = y - downY
            if (dx * dx + dy * dy > slopPx * slopPx) dragging = true
        }
        return dragging
    }

    /** Offset from the down point (meaningful once [dragging]). */
    fun offsetX(x: Float): Int = (x - downX).toInt()
    fun offsetY(y: Float): Int = (y - downY).toInt()
}

/** When the sprite clock ticks. Pure, so the battery rules are tested on the JVM. */
object FrameClock {
    /** Ticks with reduced motion or Battery Saver: one per second, first frame only. */
    const val SLOW_MS = 1_000L

    /**
     * Milliseconds until the next tick, or null to stop the clock (screen off). Battery Saver and
     * reduced motion fall back to [SLOW_MS]; standby never runs faster than its own rate.
     */
    fun intervalMs(pose: AvatarPose, screenOn: Boolean, powerSave: Boolean, reducedMotion: Boolean, fps: Int = pose.fps): Long? = when {
        !screenOn -> null
        powerSave || reducedMotion -> SLOW_MS
        else -> 1_000L / fps.coerceAtLeast(1)
    }

    /** Fastest tick for tweened or crossfading frames: a 30 Hz cap, never the display's refresh rate. */
    const val CONTINUOUS_MS = 33L

    /**
     * Milliseconds until the next tick for a [motion] that started [elapsedMs] ago, or null to stop
     * (screen off). Battery Saver and reduced motion use [SLOW_MS]. While [crossfading], or for a
     * continuous or tweened motion, the tick is [CONTINUOUS_MS]. Otherwise it is the time left until
     * the next frame boundary, so uneven frame durations are honoured.
     */
    fun intervalMs(motion: PoseMotion, elapsedMs: Long, screenOn: Boolean, powerSave: Boolean, reducedMotion: Boolean, crossfading: Boolean = false): Long? = when {
        !screenOn -> null
        powerSave || reducedMotion -> SLOW_MS
        crossfading || motion.continuous || motion.substeps > 0 -> CONTINUOUS_MS
        else -> motion.msToNextFrame(elapsedMs).coerceAtLeast(1L)
    }

    /** Whether frames should advance (otherwise the first frame is pinned). */
    fun animates(powerSave: Boolean, reducedMotion: Boolean): Boolean = !powerSave && !reducedMotion
}

/** Why Val is hidden for a moment, most important first. Pure, so the rules are tested on the JVM. */
enum class HideReason { CALL, PASSWORD_FIELD, FULL_SCREEN, IN_APP }

object OverlayGuard {
    /**
     * Reason to hide the overlay right now, or null to show it. A call or a password field hides
     * Val outright; full-screen video (system bars hidden by the app below) hides her too. Inside Lattice
     * Edge itself ([inApp]) the bubble steps aside: Val is docked in the Hub's core there (Chi 2026-12-13).
     */
    fun hideReason(inCall: Boolean, passwordField: Boolean, fullScreen: Boolean, inApp: Boolean = false): HideReason? = when {
        inCall -> HideReason.CALL
        passwordField -> HideReason.PASSWORD_FIELD
        fullScreen -> HideReason.FULL_SCREEN
        inApp -> HideReason.IN_APP
        else -> null
    }
}
