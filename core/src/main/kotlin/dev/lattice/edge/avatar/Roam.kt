package dev.lattice.edge.avatar

import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Pure rules for the companion's autonomous roam: where it may go, how long a move takes, and
 * whether it may move at all. No Android types, so every rule is tested on the JVM.
 */
object Roam {
    /** Rest between moves, ms. Long enough to read as a pause, short enough to look alive. */
    const val REST_MIN_MS = 2_000L
    const val REST_MAX_MS = 6_000L

    /** A move lasts at least this long, so even a short hop glides; and at most this long. */
    const val MOVE_MIN_MS = 900L
    const val MOVE_MAX_MS = 6_000L

    /** Speed range for a move, dp per second. */
    const val SPEED_MIN_DP_S = 40f
    const val SPEED_MAX_DP_S = 80f

    /** No roam before this time after a touch, ms. A tap always lands. */
    const val TOUCH_HOLD_MS = 30_000L

    /** Position tick: 30 Hz, never the display refresh rate. */
    const val TICK_MS = 33L

    /** A new target is at least this share of the safe width away, so a move is visible. */
    const val MIN_MOVE_FRACTION = 0.25f

    /** Also at least this many dp, on a small screen. */
    const val MIN_MOVE_DP = 96

    /** Do not choose a target this close to either of the last two trail points. */
    const val AVOID_LAST_DP = 96

    /** The allowed top-left corner for the bubble, in px. */
    data class Bounds(val minX: Int, val maxX: Int, val minY: Int, val maxY: Int) {
        fun clampX(x: Int): Int = x.coerceIn(minX, maxX)
        fun clampY(y: Int): Int = y.coerceIn(minY, maxY)
    }

    /**
     * Safe box: inside the system bars and the display cutout on all four sides, plus [margin].
     * In a cutout or a multi-window inset the box shrinks instead of letting the bubble overlap.
     */
    fun bounds(
        screenW: Int,
        screenH: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        bubble: Int,
        margin: Int,
    ): Bounds {
        val minX = (left + margin).coerceAtLeast(0)
        val maxX = (screenW - right - bubble - margin).coerceAtLeast(minX)
        val minY = (top + margin).coerceAtLeast(0)
        val maxY = (screenH - bottom - bubble - margin).coerceAtLeast(minY)
        return Bounds(minX, maxX, minY, maxY)
    }

    /**
     * A point at least [MIN_MOVE_FRACTION] of the safe width (and [MIN_MOVE_DP]) away from
     * ([fromX], [fromY]). On a box too small for that, the farthest corner wins, so a move is
     * always the longest one the space allows and never a jump.
     */
    fun nextTarget(
        bounds: Bounds,
        fromX: Int,
        fromY: Int,
        density: Float,
        random: Random,
        avoid: List<Pair<Int, Int>> = emptyList(),
    ): Pair<Int, Int> {
        val minPx = maxOf(
            (MIN_MOVE_FRACTION * (bounds.maxX - bounds.minX)).roundToInt(),
            (MIN_MOVE_DP * density).roundToInt(),
        )
        val avoidPx = (AVOID_LAST_DP * density).roundToInt()
        fun farEnough(x: Int, y: Int): Boolean = avoid.none { (ax, ay) -> distancePx(x, y, ax, ay) < avoidPx }
        repeat(32) {
            val x = if (bounds.maxX > bounds.minX) random.nextInt(bounds.minX, bounds.maxX + 1) else bounds.minX
            val y = if (bounds.maxY > bounds.minY) random.nextInt(bounds.minY, bounds.maxY + 1) else bounds.minY
            val dx = (x - fromX).toLong()
            val dy = (y - fromY).toLong()
            if (dx * dx + dy * dy >= minPx.toLong() * minPx && farEnough(x, y)) return x to y
        }
        val corners = listOf(
            bounds.minX to bounds.minY,
            bounds.minX to bounds.maxY,
            bounds.maxX to bounds.minY,
            bounds.maxX to bounds.maxY,
        )
        fun farthestFromStart(p: Pair<Int, Int>): Long {
            val (x, y) = p
            val dx = (x - fromX).toLong()
            val dy = (y - fromY).toLong()
            return dx * dx + dy * dy
        }
        if (avoid.isEmpty()) return corners.maxBy { p -> farthestFromStart(p) }
        val legal = corners.filter { (x, y) -> farEnough(x, y) }
        if (legal.isNotEmpty()) return legal.maxBy { p -> farthestFromStart(p) }
        return corners.maxBy { (x, y) -> avoid.minOf { (ax, ay) -> distancePx(x, y, ax, ay) } }
    }

    /** The trail point for a pixel target inside [bounds]. */
    fun trailPoint(bounds: Bounds, x: Int, y: Int): RoamPoint {
        val spanX = (bounds.maxX - bounds.minX).coerceAtLeast(1)
        val spanY = (bounds.maxY - bounds.minY).coerceAtLeast(1)
        return RoamPoint(
            ((x - bounds.minX).toFloat() / spanX).coerceIn(0f, 1f),
            ((y - bounds.minY).toFloat() / spanY).coerceIn(0f, 1f),
        )
    }

    /** The saved dock position, inside the live safe box. */
    fun home(bounds: Bounds, edge: DockEdge, yFraction: Float): Pair<Int, Int> {
        val x = if (edge == DockEdge.LEFT) bounds.minX else bounds.maxX
        val spanY = (bounds.maxY - bounds.minY).coerceAtLeast(0)
        val y = (bounds.minY + yFraction.coerceIn(0f, 1f) * spanY).roundToInt()
        return x to y.coerceIn(bounds.minY, bounds.maxY)
    }

    /**
     * How long a move of [distancePx] lasts at 40-80 dp/s, clamped to 0.9-6 s. A fast flick
     * across the screen still takes seconds, so nothing teleports.
     */
    fun durationMs(distancePx: Int, density: Float, random: Random): Long {
        val speedDpS = SPEED_MIN_DP_S + random.nextFloat() * (SPEED_MAX_DP_S - SPEED_MIN_DP_S)
        val speedPxMs = speedDpS * density / 1000f
        if (speedPxMs <= 0f) return MOVE_MIN_MS
        return (distancePx / speedPxMs).roundToInt().toLong().coerceIn(MOVE_MIN_MS, MOVE_MAX_MS)
    }

    /** Ease-in-out: 0 at 0, 1 at 1, and no jump at either end. */
    fun ease(t: Float): Float {
        val v = t.coerceIn(0f, 1f)
        return v * v * (3f - 2f * v)
    }

    /** The point at [t] on the eased path from ([fromX], [fromY]) to ([toX], [toY]). */
    fun point(fromX: Int, fromY: Int, toX: Int, toY: Int, t: Float): Pair<Int, Int> {
        val e = ease(t)
        return (fromX + (toX - fromX) * e).roundToInt() to (fromY + (toY - fromY) * e).roundToInt()
    }

    fun distancePx(fromX: Int, fromY: Int, toX: Int, toY: Int): Int =
        hypot((toX - fromX).toDouble(), (toY - fromY).toDouble()).roundToInt()

    /** Rest after a move, 2-6 s. */
    fun restMs(random: Random): Long = REST_MIN_MS + (random.nextFloat() * (REST_MAX_MS - REST_MIN_MS)).toLong()

    /**
     * Whether the roam clock may move the bubble right now. Every guard is here, so a test can
     * prove each one: the switch, a shown bubble, no guard hide, no open panel, screen on, no
     * Battery Saver, no Remove animations, and the touch cooldown ended.
     */
    fun canMove(
        enabled: Boolean,
        showing: Boolean,
        hidden: Boolean,
        panelOpen: Boolean,
        screenOn: Boolean,
        powerSave: Boolean,
        reducedMotion: Boolean,
        nowMs: Long,
        holdUntilMs: Long,
    ): Boolean = enabled && showing && !hidden && !panelOpen && screenOn && !powerSave &&
        !reducedMotion && nowMs >= holdUntilMs

    /** The return-home move has the same guards, except that Roam is already off. */
    fun canReturn(
        showing: Boolean,
        hidden: Boolean,
        panelOpen: Boolean,
        screenOn: Boolean,
        powerSave: Boolean,
        reducedMotion: Boolean,
        nowMs: Long,
        holdUntilMs: Long,
    ): Boolean = showing && !hidden && !panelOpen && screenOn && !powerSave &&
        !reducedMotion && nowMs >= holdUntilMs
}
