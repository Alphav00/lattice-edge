package dev.lattice.edge.avatar.physics

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sixteen tethered bodies around a turning 4D hypercube, for the HexCore emblem.
 *
 * The tesseract has two coupled layers:
 *
 *  - The macro frame is a true 4D cube: 16 corners at (±½, ±½, ±½, ±½). Four rotation
 *    planes (XY, XW, YW, ZW) turn the frame, driven by a Thomas attractor, so the inner
 *    and outer cubes fold through each other and never repeat. A perspective divide along
 *    w projects the corners into emblem space (radius 1.0).
 *  - Each vertex is also a small body: a soft spring pulls it toward its projected corner,
 *    linear drag dissipates energy, and a small Thomas drive with its own phase offset
 *    pushes it off the lattice. The bodies slingshot past their corners, stretch and shear
 *    the hypercube, then snap back toward crystalline alignment.
 *
 * A steep wall near radius [WALL_START] keeps every body inside the emblem radius, so the
 * frame acts as a containment field instead of a crop border. With the drive off
 * ([driveAmplitude] = 0) the frame stops turning and the bodies settle on the static
 * tesseract corners.
 *
 * Vertices 0..15 are indexed by their 4D corner bits: bit 0 = x, bit 1 = y, bit 2 = z,
 * bit 3 = w. [EDGES] lists the 32 hypercube edges as vertex pairs; two vertices share an
 * edge when their indices differ in one bit. Body index 0..15 is arbitrary: the emblem
 * decides what each vertex draws, and this class knows nothing about cages, cores, or
 * Android.
 *
 * Units: the emblem radius is 1.0, time is in seconds. Pure Kotlin, no Android imports.
 * [step] and [advance] allocate nothing.
 *
 * The lab page docs/lab/hexcore-tesseract-testbed.html is a separate JavaScript toy. It
 * keeps its own constants (fixtures/tesseract/TesseractConstants.kt, generated into the
 * page's TESSERACT block by tools/tesseract_sync.py) and its own push term, and it is not
 * meant to produce this class's trace. The two sides are kept apart on purpose, so
 * TesseractAttractorTest checks this class on its own and the page is checked against
 * its own source by tools/tesseract_lab_check.py.
 */
class TesseractAttractor(
    /**
     * Size of the chaotic push on each body and of the frame tumble. Zero turns both off:
     * the frame stays still and the bodies settle on the static corners.
     */
    private val driveAmplitude: Double = DRIVE_AMPLITUDE,
    initialPositions: DoubleArray = staticCorners(),
) {
    private val driveOn = driveAmplitude > 0.0
    private val pos = initialPositions.copyOf()
    private val vel = DoubleArray(BODY_COUNT * 3)
    private val acc = DoubleArray(BODY_COUNT * 3)
    private val ideal = DoubleArray(BODY_COUNT * 3)

    /** Shared Thomas state. Its three values set the speed of the four rotation planes. */
    private val frameDrive = doubleArrayOf(0.9, 1.1, 0.7)

    /** One small Thomas state per body: the individual strange-attractor phase offset. */
    private val bodyDrive = DoubleArray(BODY_COUNT * 3).also { d ->
        for (i in 0 until BODY_COUNT) {
            val a = 2.0 * PI * (i + 0.5) / BODY_COUNT
            d[i * 3] = 0.9 + 0.55 * cos(a)
            d[i * 3 + 1] = 1.1 + 0.55 * sin(a)
            d[i * 3 + 2] = 0.7 + 0.35 * sin(2.0 * a + 0.6)
        }
    }

    private var angleXY = 0.0
    private var angleXW = 0.0
    private var angleYW = 0.0
    private var angleZW = 0.0
    private var accumulator = 0.0

    init {
        require(initialPositions.size == BODY_COUNT * 3) { "positions need 48 values (x, y, z per body)" }
        require(initialPositions.all { it.isFinite() }) { "initial positions must be finite" }
        require(driveAmplitude >= 0.0 && driveAmplitude.isFinite()) { "drive amplitude must be finite and >= 0" }

        // The bodies start on the static corners. The corners co-move with the turning frame,
        // so each body starts with the velocity of its corner at t = 0. That removes the cold
        // start: motion is already at full pace on the first frame.
        if (driveOn) {
            val s0 = unit(frameDrive[0])
            val s1 = unit(frameDrive[1])
            val s2 = unit(frameDrive[2])
            angleXY = (RATE_XY + MOD_XY * s0) * STEP_SECONDS
            angleXW = (RATE_XW + MOD_XW * s1) * STEP_SECONDS
            angleYW = (RATE_YW + MOD_YW * s2) * STEP_SECONDS
            angleZW = (RATE_ZW + MOD_ZW * s0 * s2) * STEP_SECONDS
            updateIdeal()
            for (i in 0 until BODY_COUNT * 3) vel[i] = (ideal[i] - pos[i]) / STEP_SECONDS
            angleXY = 0.0
            angleXW = 0.0
            angleYW = 0.0
            angleZW = 0.0
        }
        updateIdeal()
    }

    /** Writes the 48 position values (x, y, z per body, bodies in order) into [dst]. */
    fun copyPositions(dst: DoubleArray) {
        require(dst.size >= pos.size) { "destination needs at least 48 values" }
        pos.copyInto(dst)
    }

    /** Writes the 48 velocity values (x, y, z per body, bodies in order) into [dst]. */
    fun copyVelocities(dst: DoubleArray) {
        require(dst.size >= vel.size) { "destination needs at least 48 values" }
        vel.copyInto(dst)
    }

    /**
     * Writes the 48 projected corner values (x, y, z per body) into [dst]. These are the
     * lattice points the bodies tether to; a renderer can draw them as the skeleton, and
     * the gap between body and corner is the shear of the hypercube.
     */
    fun copyIdealPositions(dst: DoubleArray) {
        require(dst.size >= ideal.size) { "destination needs at least 48 values" }
        ideal.copyInto(dst)
    }

    /**
     * Advances by [elapsedSeconds] of real time, scaled by [pace] in 0..1 (use [IDLE_PACE]
     * on IDLE for a slower drift). The step is always [STEP_SECONDS]. A slow frame catches
     * up to at most [MAX_STEPS_PER_ADVANCE] steps; time beyond that is dropped, so a long
     * pause never makes the system jump. Do not call this while the window is hidden, the
     * screen is off, or Reduced motion / Battery Saver is active.
     */
    fun advance(elapsedSeconds: Double, pace: Double = 1.0) {
        if (!elapsedSeconds.isFinite() || elapsedSeconds <= 0.0 || !pace.isFinite()) return
        val scaled = elapsedSeconds * pace.coerceIn(0.0, 1.0)
        if (scaled <= 0.0) return
        accumulator = minOf(accumulator + scaled, MAX_STEPS_PER_ADVANCE * STEP_SECONDS)
        var steps = 0
        while (steps < MAX_STEPS_PER_ADVANCE && accumulator + STEP_EPSILON >= STEP_SECONDS) {
            step()
            accumulator -= STEP_SECONDS
            steps++
        }
        if (accumulator <= STEP_EPSILON || steps == MAX_STEPS_PER_ADVANCE) accumulator = 0.0
    }

    /** One fixed step of [STEP_SECONDS] with semi-implicit Euler. */
    fun step() {
        val dt = STEP_SECONDS
        if (driveOn) {
            stepFrameDrive()
            stepBodyDrive()
            val s0 = unit(frameDrive[0])
            val s1 = unit(frameDrive[1])
            val s2 = unit(frameDrive[2])
            angleXY += (RATE_XY + MOD_XY * s0) * dt
            angleXW += (RATE_XW + MOD_XW * s1) * dt
            angleYW += (RATE_YW + MOD_YW * s2) * dt
            angleZW += (RATE_ZW + MOD_ZW * s0 * s2) * dt
        }
        updateIdeal()

        // Tether and individual chaotic push for every body.
        for (i in 0 until BODY_COUNT) {
            val k = i * 3
            var ax = TETHER_STIFFNESS * (ideal[k] - pos[k])
            var ay = TETHER_STIFFNESS * (ideal[k + 1] - pos[k + 1])
            var az = TETHER_STIFFNESS * (ideal[k + 2] - pos[k + 2])
            if (driveOn) {
                val tx = bodyDrive[k]
                val ty = bodyDrive[k + 1]
                val tz = bodyDrive[k + 2]
                val len = sqrt(tx * tx + ty * ty + tz * tz)
                if (len > 1e-12) {
                    val s = driveAmplitude / len
                    ax += tx * s
                    ay += ty * s
                    az += tz * s
                }
            }
            acc[k] = ax
            acc[k + 1] = ay
            acc[k + 2] = az
        }

        // Short-range soft push: bodies never merge into one point.
        for (a in 0 until BODY_COUNT) {
            val ia = a * 3
            for (b in a + 1 until BODY_COUNT) {
                val ib = b * 3
                val dx = pos[ib] - pos[ia]
                val dy = pos[ib + 1] - pos[ia + 1]
                val dz = pos[ib + 2] - pos[ia + 2]
                val r2 = dx * dx + dy * dy + dz * dz
                if (r2 < PUSH_RANGE * PUSH_RANGE) {
                    val fade = 1.0 - sqrt(r2) / PUSH_RANGE
                    val soft = r2 + PUSH_SOFTENING * PUSH_SOFTENING
                    val push = PUSH_STRENGTH * fade * fade / (soft * sqrt(soft))
                    acc[ia] -= push * dx
                    acc[ia + 1] -= push * dy
                    acc[ia + 2] -= push * dz
                    acc[ib] += push * dx
                    acc[ib + 1] += push * dy
                    acc[ib + 2] += push * dz
                }
            }
        }

        // Containment wall, then semi-implicit Euler with linear drag.
        for (i in 0 until BODY_COUNT) {
            val k = i * 3
            val px = pos[k]
            val py = pos[k + 1]
            val pz = pos[k + 2]
            var ax = acc[k]
            var ay = acc[k + 1]
            var az = acc[k + 2]
            val r = sqrt(px * px + py * py + pz * pz)
            if (r > WALL_START) {
                val e = r - WALL_START
                val f = -WALL_STRENGTH * e * e * e / r
                ax += f * px
                ay += f * py
                az += f * pz
            }
            val vx = vel[k] + (ax - DRAG * vel[k]) * dt
            val vy = vel[k + 1] + (ay - DRAG * vel[k + 1]) * dt
            val vz = vel[k + 2] + (az - DRAG * vel[k + 2]) * dt
            vel[k] = vx
            vel[k + 1] = vy
            vel[k + 2] = vz
            pos[k] = px + vx * dt
            pos[k + 1] = py + vy * dt
            pos[k + 2] = pz + vz * dt
        }
    }

    /** Thomas state mapped to -1..1; the attractor lives inside about ±2. */
    private fun unit(v: Double): Double = (v * 0.5).coerceIn(-1.0, 1.0)

    private fun stepFrameDrive() {
        val b = THOMAS_B
        val x = frameDrive[0]
        val y = frameDrive[1]
        val z = frameDrive[2]
        frameDrive[0] = x + (sin(y) - b * x) * STEP_SECONDS
        frameDrive[1] = y + (sin(z) - b * y) * STEP_SECONDS
        frameDrive[2] = z + (sin(x) - b * z) * STEP_SECONDS
    }

    private fun stepBodyDrive() {
        val b = THOMAS_B
        val dt = STEP_SECONDS
        for (i in 0 until BODY_COUNT * 3 step 3) {
            val x = bodyDrive[i]
            val y = bodyDrive[i + 1]
            val z = bodyDrive[i + 2]
            bodyDrive[i] = x + (sin(y) - b * x) * dt
            bodyDrive[i + 1] = y + (sin(z) - b * y) * dt
            bodyDrive[i + 2] = z + (sin(x) - b * z) * dt
        }
    }

    /** Rotates the 16 corners and projects them into the 48-value [ideal] array. */
    private fun updateIdeal() {
        val cxy = cos(angleXY)
        val sxy = sin(angleXY)
        val cxw = cos(angleXW)
        val sxw = sin(angleXW)
        val cyw = cos(angleYW)
        val syw = sin(angleYW)
        val czw = cos(angleZW)
        val szw = sin(angleZW)
        for (v in 0 until BODY_COUNT) {
            val c = v * 4
            val x0 = CORNERS[c]
            val y0 = CORNERS[c + 1]
            val z0 = CORNERS[c + 2]
            val w0 = CORNERS[c + 3]

            // XY plane.
            val x1 = x0 * cxy - y0 * sxy
            val y1 = x0 * sxy + y0 * cxy

            // XW plane.
            val x2 = x1 * cxw - w0 * sxw
            val w1 = x1 * sxw + w0 * cxw

            // YW plane.
            val y2 = y1 * cyw - w1 * syw
            val w2 = y1 * syw + w1 * cyw

            // ZW plane.
            val z2 = z0 * czw - w2 * szw
            val w3 = z0 * szw + w2 * czw

            val s = VIEW_DISTANCE / (VIEW_DISTANCE - w3) * BASE_RADIUS
            val k = v * 3
            ideal[k] = x2 * s
            ideal[k + 1] = y2 * s
            ideal[k + 2] = z2 * s
        }
    }

    companion object {
        const val BODY_COUNT = 16
        const val EDGE_COUNT = 32
        const val STEP_SECONDS = 1.0 / 120.0
        const val STEP_EPSILON = 1e-9
        const val MAX_STEPS_PER_ADVANCE = 4

        /** Time scale for IDLE: the emblem keeps drifting, at a gentler pace. */
        const val IDLE_PACE = 0.35

        /** Ambient idle render target (Hz) to avoid spinning the shader at 120Hz on Pixel 10. */
        const val IDLE_TARGET_HZ = 24

        /** Maximum accumulated dt returned per paced step so long pauses never jump. */
        const val MAX_PACED_DT_SECONDS = 0.10

        /**
         * Resolves the effective frame rate target (Hz) for a frame loop given whether the avatar is
         * in an active speaking/thinking burst and the current thermal policy caps.
         * Returns `0` when the loop should hold its current frame.
         */
        fun targetHzFor(isActiveBurst: Boolean, ambientThermalHz: Int, activeThermalHz: Int): Int {
            if (isActiveBurst) return activeThermalHz.coerceAtLeast(0)
            if (ambientThermalHz <= 0) return 0
            return minOf(IDLE_TARGET_HZ, ambientThermalHz)
        }

        /** Size of the projected hypercube. The outer corners sit at about 1.12 × this. */
        const val BASE_RADIUS = 0.70

        /** Distance of the 4D eye from the frame. Smaller values fold the shells more. */
        const val VIEW_DISTANCE = 2.2

        /** Spring to the projected corner. Lower values let the bodies shear farther off it. */
        const val TETHER_STIFFNESS = 26.0

        /** Linear drag on each body. */
        const val DRAG = 3.2

        /** Default size of the individual chaotic push. */
        const val DRIVE_AMPLITUDE = 0.75
        const val THOMAS_B = 0.208

        /** Tumble rates of the four 4D rotation planes, in radians per second. */
        const val RATE_XY = 0.42
        const val RATE_XW = 0.55
        const val RATE_YW = 0.33
        const val RATE_ZW = 0.26

        /** How much the Thomas frame drive can change each rate. Must stay below the rate. */
        const val MOD_XY = 0.30
        const val MOD_XW = 0.35
        const val MOD_YW = 0.25
        const val MOD_ZW = 0.22

        /**
         * Containment wall. The push starts at [WALL_START] and grows with the cube of the
         * overshoot, so bodies glide near the frame and turn back before radius 1.0.
         */
        const val WALL_START = 0.86
        const val WALL_STRENGTH = 3600.0

        /**
         * Short-range soft push between bodies. It only acts inside [PUSH_RANGE] and
         * fades to zero at that distance, so it never distorts the whole lattice.
         */
        const val PUSH_RANGE = 0.28
        const val PUSH_SOFTENING = 0.08
        const val PUSH_STRENGTH = 0.08

        /** The 16 corners of the 4D cube, each (±½, ±½, ±½, ±½), in index-bit order. */
        val CORNERS: DoubleArray = DoubleArray(BODY_COUNT * 4).also { c ->
            for (v in 0 until BODY_COUNT) {
                for (b in 0 until 4) {
                    c[v * 4 + b] = if ((v shr b) and 1 == 1) 0.5 else -0.5
                }
            }
        }

        /**
         * The 32 hypercube edges as 64 vertex indices: edge e joins EDGES[2e] and
         * EDGES[2e + 1]. Two vertices share an edge when their indices differ in one bit.
         */
        val EDGES: IntArray = run {
            val out = IntArray(EDGE_COUNT * 2)
            var e = 0
            for (a in 0 until BODY_COUNT) {
                for (b in a + 1 until BODY_COUNT) {
                    val x = a xor b
                    if (x != 0 && (x and (x - 1)) == 0) {
                        out[e * 2] = a
                        out[e * 2 + 1] = b
                        e++
                    }
                }
            }
            out
        }

        /** The projected corners with the frame at rest (all angles zero). */
        fun staticCorners(): DoubleArray {
            val out = DoubleArray(BODY_COUNT * 3)
            for (v in 0 until BODY_COUNT) {
                val c = v * 4
                val x = CORNERS[c]
                val y = CORNERS[c + 1]
                val z = CORNERS[c + 2]
                val w = CORNERS[c + 3]
                val s = VIEW_DISTANCE / (VIEW_DISTANCE - w) * BASE_RADIUS
                out[v * 3] = x * s
                out[v * 3 + 1] = y * s
                out[v * 3 + 2] = z * s
            }
            return out
        }
    }
}

/**
 * Zero-allocation delta accumulator for gating Compose `withFrameNanos` loops down from 120Hz
 * to 20-30Hz when idle or thermally throttled, while keeping active bursts responsive.
 */
class FramePacer {
    private var accumulatorSeconds = 0.0

    /**
     * Records [elapsedSeconds] and returns the accumulated dt (seconds) to advance when the
     * [targetHz] interval has elapsed, or `0.0` to skip this display frame.
     */
    fun shouldStep(elapsedSeconds: Double, targetHz: Int): Double {
        if (targetHz <= 0 || !elapsedSeconds.isFinite() || elapsedSeconds <= 0.0) return 0.0
        val interval = 1.0 / targetHz
        accumulatorSeconds += elapsedSeconds
        if (accumulatorSeconds + TesseractAttractor.STEP_EPSILON < interval) return 0.0
        val consumed = accumulatorSeconds
        accumulatorSeconds = 0.0
        return consumed.coerceAtMost(TesseractAttractor.MAX_PACED_DT_SECONDS)
    }

    /** Clears any partial accumulated time (call when resuming from pause or changing cadence). */
    fun reset() {
        accumulatorSeconds = 0.0
    }
}
