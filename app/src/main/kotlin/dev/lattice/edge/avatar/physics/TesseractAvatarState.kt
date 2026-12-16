package dev.lattice.edge.avatar.physics

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Display-ready frame of the HexCore tesseract, driven by [TesseractAttractor].
 *
 * Pure Kotlin: no Android imports, so the same state runs in a JVM test and in Compose.
 * The physics is the shared model. The lens, depth and 30 Hz trail sampling mirror the HTML
 * testbed (out/hexcore-tesseract-testbed.html), so the app and the testbed show the same
 * motion.
 *
 * The state owns the fixed-step clock. Call [advance] once per display frame with the real
 * elapsed time; it drops time beyond the module's catch-up limit, so a long pause never
 * makes the emblem jump.
 */
class TesseractAvatarState(
    /** Number of trail samples kept per body. 0 turns the trails off. */
    private val trailLength: Int = DEFAULT_TRAIL_LENGTH,
) {
    init {
        require(trailLength in 0..MAX_TRAIL_LENGTH) { "trail length must be in 0..$MAX_TRAIL_LENGTH" }
    }

    /** True when the user turned animations off. The state freezes and drops the trails. */
    var reducedMotion: Boolean = false
        set(value) {
            field = value
            if (value) {
                clearTrails()
                clearRim()
            }
        }

    /** True while the avatar is not visible (screen off, app in the background). */
    var paused: Boolean = false

    private var attractor = TesseractAttractor()
    private val pos = DoubleArray(NODE_COUNT * 3)
    private val vel = DoubleArray(NODE_COUNT * 3)
    private var trailClock = 0.0

    /** Screen-space x in emblem units (-1..1), after the display lens. */
    val nodeX = FloatArray(NODE_COUNT)

    /** Screen-space y in emblem units (-1..1), after the display lens. */
    val nodeY = FloatArray(NODE_COUNT)

    /** Depth 0 (far) .. 1 (near). */
    val nodeDepth = FloatArray(NODE_COUNT)

    /** Screen radius 0..1 after the lens; the rim graze starts above [GRAZE_START]. */
    val nodeScreenRadius = FloatArray(NODE_COUNT)

    /** Raw speed in emblem units per second. */
    val nodeSpeed = FloatArray(NODE_COUNT)

    /** Tension 0..1 of each hypercube edge, in [TesseractAttractor.EDGES] order. */
    val edgeTension = FloatArray(EDGE_COUNT)

    /** Trail samples per body, oldest first. */
    val trailX = Array(NODE_COUNT) { FloatArray(trailLength) }
    val trailY = Array(NODE_COUNT) { FloatArray(trailLength) }
    val trailDepth = Array(NODE_COUNT) { FloatArray(trailLength) }
    val trailCount = IntArray(NODE_COUNT)

    /** Rim graze arcs for this frame. */
    val rimAngle = FloatArray(NODE_COUNT)
    val rimIntensity = FloatArray(NODE_COUNT)
    var rimCount = 0
        private set

    var maxTension = 0.0
        private set
    var peakRimGraze = 0.0
        private set

    /** Advances the shared physics and rebuilds the display frame. */
    fun advance(elapsedSeconds: Double, pace: Double = 1.0) {
        if (paused || reducedMotion) return
        if (!elapsedSeconds.isFinite() || elapsedSeconds <= 0.0 || !pace.isFinite()) return
        val scaled = elapsedSeconds * pace.coerceIn(0.0, 1.0)
        if (scaled <= 0.0) return

        attractor.advance(scaled)
        trailClock += scaled
        while (trailClock >= TRAIL_DT) {
            updateFrame()
            sampleTrails()
            trailClock -= TRAIL_DT
        }
        updateFrame()
    }

    /** Starts again from t = 0 with the default corners. */
    fun restart() {
        attractor = TesseractAttractor()
        clearTrails()
        clearRim()
        updateFrame()
    }

    private fun updateFrame() {
        attractor.copyPositions(pos)
        attractor.copyVelocities(vel)

        var tensionMax = 0.0
        var grazeMax = 0.0
        rimCount = 0

        for (i in 0 until NODE_COUNT) {
            val k = i * 3
            val x = pos[k]
            val y = pos[k + 1]
            val z = pos[k + 2]
            val vx = vel[k]
            val vy = vel[k + 1]
            val vz = vel[k + 2]

            val speed = sqrt(vx * vx + vy * vy + vz * vz)
            val rho = hypot(x, y)
            val sr = if (rho > 1e-9) tanh(LENS_K * rho) / TANH_LENS else 0.0
            val kk = if (rho > 1e-9) sr / rho else 1.0

            nodeX[i] = (x * kk).toFloat()
            nodeY[i] = (y * kk).toFloat()
            nodeDepth[i] = ((z + DEPTH_Z) / (2.0 * DEPTH_Z)).coerceIn(0.0, 1.0).toFloat()
            nodeScreenRadius[i] = sr.toFloat()
            nodeSpeed[i] = speed.toFloat()

            if (!reducedMotion && sr > GRAZE_START) {
                val intensity = ((sr - GRAZE_START) / (0.97 - GRAZE_START)).coerceIn(0.0, 1.0)
                if (intensity > grazeMax) grazeMax = intensity
                if (intensity > 0.05) {
                    rimAngle[rimCount] = atan2(-nodeY[i], nodeX[i])
                    rimIntensity[rimCount] = intensity.toFloat()
                    rimCount++
                }
            }
        }

        peakRimGraze = grazeMax

        val edges = TesseractAttractor.EDGES
        for (e in 0 until EDGE_COUNT) {
            val a = edges[e * 2]
            val b = edges[e * 2 + 1]
            val ia = a * 3
            val ib = b * 3
            val rvx = vel[ia] - vel[ib]
            val rvy = vel[ia + 1] - vel[ib + 1]
            val rvz = vel[ia + 2] - vel[ib + 2]
            val rel = sqrt(rvx * rvx + rvy * rvy + rvz * rvz)
            val mean = 0.5 * (nodeSpeed[a] + nodeSpeed[b])
            val tension = ((maxOf(rel, 0.75 * mean) - 0.55) / 0.85).coerceIn(0.0, 1.0)
            edgeTension[e] = tension.toFloat()
            if (tension > tensionMax) tensionMax = tension
        }
        maxTension = tensionMax
    }

    private fun sampleTrails() {
        if (reducedMotion || trailLength < 2) return
        for (i in 0 until NODE_COUNT) {
            var count = trailCount[i]
            if (count == trailLength) {
                trailX[i].copyInto(trailX[i], 0, 1, trailLength)
                trailY[i].copyInto(trailY[i], 0, 1, trailLength)
                trailDepth[i].copyInto(trailDepth[i], 0, 1, trailLength)
                count = trailLength - 1
            }
            trailX[i][count] = nodeX[i]
            trailY[i][count] = nodeY[i]
            trailDepth[i][count] = nodeDepth[i]
            trailCount[i] = count + 1
        }
    }

    private fun clearTrails() {
        for (i in 0 until NODE_COUNT) trailCount[i] = 0
        trailClock = 0.0
    }

    private fun clearRim() {
        rimCount = 0
        peakRimGraze = 0.0
    }

    companion object {
        const val NODE_COUNT = TesseractAttractor.BODY_COUNT
        const val EDGE_COUNT = TesseractAttractor.EDGE_COUNT

        /** Display lens: same value as the HTML testbed. */
        const val LENS_K = 1.1

        /** Screen radius where a rim arc starts. */
        const val GRAZE_START = 0.86

        /** Half-depth of the emblem in z; depth maps z to 0..1. */
        const val DEPTH_Z = 0.80

        /** Trail sample rate in simulated seconds. */
        const val TRAIL_HZ = 30
        const val TRAIL_DT = 1.0 / TRAIL_HZ

        /** Default trail samples per body, same as the HTML testbed. */
        const val DEFAULT_TRAIL_LENGTH = 42

        /** Upper bound for the trail buffer; keeps a bad caller from allocating without limit. */
        const val MAX_TRAIL_LENGTH = 240

        /** Bloom cap from the Material Satanism spec. */
        const val BLOOM_CAP = 0.26f

        private val TANH_LENS = tanh(LENS_K)
    }
}
