package dev.lattice.edge.avatar

import kotlin.math.floor

/** How a pose's frames repeat. ONCE plays through and holds the last frame. */
enum class LoopMode { LOOP, PING_PONG, ONCE }

/**
 * Easing of the whole-cycle phase [MotionSample.u] and of crossfades. The control points are the
 * cubic beziers in docs/design-tokens.json (motion.cubicBezier.standard and .decelerate); a test pins
 * them to that file. Frame choice never uses easing, so a sprite sheet keeps its own timing.
 */
enum class Easing(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    LINEAR(0f, 0f, 1f, 1f),
    STANDARD(0.2f, 0f, 0f, 1f),
    DECELERATE(0f, 0f, 0f, 1f);

    /** Eased value for [t] in [0, 1]; 0 maps to 0 and 1 maps to 1. */
    fun apply(t: Float): Float {
        if (t.isNaN()) return 0f
        val c = t.coerceIn(0f, 1f)
        if (this == LINEAR || c == 0f || c == 1f) return c
        var lo = 0.0
        var hi = 1.0
        repeat(32) {
            val mid = (lo + hi) / 2
            if (bezier(mid, x1.toDouble(), x2.toDouble()) < c) lo = mid else hi = mid
        }
        return bezier((lo + hi) / 2, y1.toDouble(), y2.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    private fun bezier(s: Double, a: Double, b: Double): Double {
        val r = 1 - s
        return 3 * r * r * s * a + 3 * r * s * s * b + s * s * s
    }
}

/**
 * What to draw at one instant: cell [frame], the cell after it ([nextFrame]) and how far toward it
 * ([blend], 0 unless the motion uses substeps), plus the eased cycle phase [u] in [0, 1) that the
 * built-in orb uses for its ring, bob, mouth and blink.
 */
data class MotionSample(val frame: Int, val nextFrame: Int, val blend: Float, val u: Float) {
    companion object {
        /** Reduced motion: first frame, no blend, phase 0. */
        val STILL = MotionSample(0, 0, 0f, 0f)
    }
}

/**
 * Timing of one pose: pure data, no drawing. Either [fps] (every frame lasts the same, with the
 * integer arithmetic of [AvatarPose.frameAt]) or [durationsMs] (one value per frame) sets the pace;
 * exactly one is given.
 *
 * [substeps] is how many blend steps sit between two frames (0 = none, sprite frames stay crisp).
 * [crossfadeMs] is how long the previous pose fades out when this pose starts (0 = hard cut).
 * [continuous] marks motion drawn from [MotionSample.u], which needs the 30 Hz tick.
 */
data class PoseMotion(
    val frames: Int,
    val fps: Int? = null,
    val durationsMs: List<Int>? = null,
    val loop: LoopMode = LoopMode.LOOP,
    val easing: Easing = Easing.LINEAR,
    val substeps: Int = 0,
    val crossfadeMs: Int = 0,
    val continuous: Boolean = false,
) {
    init {
        require(frames >= 1) { "frames must be at least 1" }
        require((fps != null) != (durationsMs != null)) { "give fps or durationsMs, not both and not neither" }
        require(fps == null || fps >= 1) { "fps must be at least 1" }
        require(durationsMs == null || (durationsMs.size == frames && durationsMs.all { it >= 1 })) { "durationsMs needs one positive value per frame" }
        require(substeps >= 0 && crossfadeMs >= 0) { "substeps and crossfadeMs must not be negative" }
    }

    private val slotCount: Int = if (loop == LoopMode.PING_PONG && frames > 1) 2 * frames - 2 else frames

    private fun frameOfSlot(slot: Int): Int = if (slot < frames) slot else 2 * frames - 2 - slot

    private fun slotMs(slot: Int): Int = durationsMs!![frameOfSlot(slot)]

    private val cycleMs: Long = durationsMs?.let { d -> (0 until slotCount).sumOf { d[frameOfSlot(it)].toLong() } } ?: 0L

    private class Where(val slot: Int, val frac: Double, val phase: Double, val remainingMs: Long)

    private fun locate(elapsedMs: Long): Where {
        val e = elapsedMs.coerceAtLeast(0L)
        val f = fps
        if (f != null) {
            val pos = e * f
            val raw = pos / 1_000L
            if (loop == LoopMode.ONCE && raw >= slotCount) return Where(slotCount - 1, 0.0, 1.0, HOLD_MS)
            val slot = (raw % slotCount).toInt()
            val frac = (pos % 1_000L) / 1_000.0
            val nextStart = ((raw + 1) * 1_000L + f - 1) / f
            return Where(slot, frac, (slot + frac) / slotCount, nextStart - e)
        }
        if (loop == LoopMode.ONCE && e >= cycleMs) return Where(slotCount - 1, 0.0, 1.0, HOLD_MS)
        val t = e % cycleMs
        var start = 0L
        for (s in 0 until slotCount) {
            val end = start + slotMs(s)
            if (t < end) return Where(s, (t - start).toDouble() / slotMs(s), t.toDouble() / cycleMs, end - t)
            start = end
        }
        return Where(slotCount - 1, 0.0, 1.0, HOLD_MS)
    }

    /** Frame, next frame, blend and phase [elapsedMs] after the pose started. Reduced motion is [MotionSample.STILL]. */
    fun sample(elapsedMs: Long, reduced: Boolean = false): MotionSample {
        if (reduced) return MotionSample.STILL
        val w = locate(elapsedMs)
        val next = when {
            w.slot + 1 < slotCount -> frameOfSlot(w.slot + 1)
            loop == LoopMode.ONCE -> frameOfSlot(w.slot)
            else -> frameOfSlot(0)
        }
        val blend = if (substeps > 0) (floor(w.frac * (substeps + 1)) / (substeps + 1)).toFloat() else 0f
        val u = easing.apply(w.phase.toFloat()).coerceAtMost(BELOW_ONE)
        return MotionSample(frameOfSlot(w.slot), next, blend, u)
    }

    /** Time until the frame changes. A finished ONCE motion reports a long hold. */
    fun msToNextFrame(elapsedMs: Long): Long = locate(elapsedMs).remainingMs

    private companion object {
        const val HOLD_MS = 1_000L
        val BELOW_ONE: Float = Math.nextDown(1f)
    }
}

/** Per-pose motion and crossfade rules. Pure, so the whole spec is tested on the JVM. */
object AvatarMotion {
    /** Alpha of the outgoing pose [sinceChangeMs] after a change: 1 down to 0 on the standard curve. 0 means a hard cut. */
    fun crossfade(sinceChangeMs: Long, crossfadeMs: Int, reduced: Boolean = false): Float {
        if (reduced || crossfadeMs <= 0 || sinceChangeMs >= crossfadeMs) return 0f
        if (sinceChangeMs <= 0) return 1f
        return 1f - Easing.STANDARD.apply(sinceChangeMs.toFloat() / crossfadeMs)
    }

    /**
     * Motion of the built-in orb. Cycle lengths match today's frames and fps, so nothing looks
     * different until the UI reads [MotionSample.u]. Only the poses that move smoothly are
     * [PoseMotion.continuous]; the others keep their own frame rate.
     */
    fun orb(pose: AvatarPose): PoseMotion = when (pose) {
        AvatarPose.IDLE -> orbOf(pose, LoopMode.LOOP, Easing.LINEAR, 180, continuous = false)
        AvatarPose.TALK -> orbOf(pose, LoopMode.PING_PONG, Easing.STANDARD, 100, continuous = true)
        AvatarPose.WAVE -> orbOf(pose, LoopMode.PING_PONG, Easing.STANDARD, 100, continuous = true)
        AvatarPose.TUNING -> orbOf(pose, LoopMode.LOOP, Easing.LINEAR, 180, continuous = false)
        AvatarPose.APPROVED -> orbOf(pose, LoopMode.ONCE, Easing.DECELERATE, 100, continuous = false)
        AvatarPose.ERROR -> orbOf(pose, LoopMode.LOOP, Easing.LINEAR, 0, continuous = false)
        AvatarPose.STANDBY -> orbOf(pose, LoopMode.LOOP, Easing.LINEAR, 250, continuous = false)
        AvatarPose.GENERATING -> orbOf(pose, LoopMode.LOOP, Easing.LINEAR, 100, continuous = true)
    }

    private fun orbOf(pose: AvatarPose, loop: LoopMode, easing: Easing, crossfadeMs: Int, continuous: Boolean) =
        PoseMotion(pose.frames, fps = pose.fps, loop = loop, easing = easing, crossfadeMs = crossfadeMs, continuous = continuous)

    /** Motion for a version 1 sprite pose: today's behaviour exactly (loop, linear, no blend, hard cut). */
    fun legacy(frames: Int, fps: Int): PoseMotion = PoseMotion(frames, fps = fps)
}
