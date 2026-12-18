package dev.lattice.edge.avatar

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Earcons for the HexCore companion overlay. Every sound is synthesised in code as 16-bit mono
 * PCM at [CompanionSounds.SAMPLE_RATE_HZ], capped at [CompanionSounds.MAX_DURATION_MS] ms.
 */
enum class CompanionSound {
    /** Greeting (WAVE). */
    WAVE,
    /** Thinking starts (GENERATING). */
    GENERATING,
    /** Done (APPROVED). */
    APPROVED,
    /** Error (ERROR). */
    ERROR,
    /** Standby (STANDBY). */
    STANDBY,
    /** Soft tap on the bubble. */
    BUBBLE_TAP,
    /** Ask panel opening. */
    PANEL_OPEN,
}

/**
 * Pure rules and PCM synthesis for companion earcons: which pose plays which sound, every silence
 * rule, and deterministic 16-bit mono PCM generation. No Android types, so every rule is tested on
 * the JVM.
 */
object CompanionSounds {
    /** "Companion sounds" switch default: off. */
    const val DEFAULT_ENABLED = true

    const val SAMPLE_RATE_HZ = 24_000
    const val MAX_DURATION_MS = 400
    const val PEAK_AMPLITUDE = 0.22f

    /**
     * Maps a pose to its earcon. Only poses that matter make a sound: WAVE, GENERATING, APPROVED,
     * ERROR, and STANDBY. IDLE, TALK (already has voice), and TUNING stay silent.
     */
    fun forPose(pose: AvatarPose): CompanionSound? = when (pose) {
        AvatarPose.WAVE -> CompanionSound.WAVE
        AvatarPose.GENERATING -> CompanionSound.GENERATING
        AvatarPose.APPROVED -> CompanionSound.APPROVED
        AvatarPose.ERROR -> CompanionSound.ERROR
        AvatarPose.STANDBY -> CompanionSound.STANDBY
        AvatarPose.IDLE, AvatarPose.TALK, AvatarPose.TUNING -> null
    }

    /** Returns the earcon for a transition from [from] to [to], or null if unchanged or silent. */
    fun onPoseChange(from: AvatarPose, to: AvatarPose): CompanionSound? =
        if (from == to) null else forPose(to)

    /**
     * Whether an earcon may play right now. Every silence rule lives here so JVM tests can prove
     * each one:
     * - [enabled]: "Companion sounds" switch is on (on by default since 2026-12-18)
     * - [ringerNormal]: ringer is not silent or vibrate
     * - ![dndOn]: Do Not Disturb is off
     * - ![inCall]: no call is active
     * - [overlayShowing] && ![overlayHidden]: overlay is visible
     * - ![powerSave]: Battery Saver is off
     * - ![speechPlaying]: TTS is not speaking
     * - ![micListening]: Hub mic is not listening (no sound may reach the Hub listener)
     */
    fun canPlay(
        enabled: Boolean,
        ringerNormal: Boolean,
        dndOn: Boolean,
        inCall: Boolean,
        overlayShowing: Boolean,
        overlayHidden: Boolean,
        powerSave: Boolean,
        speechPlaying: Boolean,
        micListening: Boolean,
    ): Boolean = enabled &&
        ringerNormal &&
        !dndOn &&
        !inCall &&
        overlayShowing &&
        !overlayHidden &&
        !powerSave &&
        !speechPlaying &&
        !micListening

    /** Duration in ms of [sound], guaranteed <= [MAX_DURATION_MS]. */
    fun durationMs(sound: CompanionSound): Int = when (sound) {
        CompanionSound.WAVE -> 240
        CompanionSound.GENERATING -> 220
        CompanionSound.APPROVED -> 280
        CompanionSound.ERROR -> 280
        CompanionSound.STANDBY -> 340
        CompanionSound.BUBBLE_TAP -> 48
        CompanionSound.PANEL_OPEN -> 130
    }

    /** Preloads all earcons into a map of 16-bit little-endian mono PCM buffers. */
    fun preloadAll(): Map<CompanionSound, ByteArray> =
        CompanionSound.entries.associateWith { synthesize(it) }

    /**
     * Synthesises [sound] as 16-bit little-endian mono PCM at [SAMPLE_RATE_HZ]. Each sound has a
     * distinct pitch contour and envelope so it can be told apart with the screen off, with smooth
     * fade-in/out to avoid clicks.
     */
    fun synthesize(sound: CompanionSound): ByteArray {
        val ms = durationMs(sound).coerceAtMost(MAX_DURATION_MS)
        val n = ms * SAMPLE_RATE_HZ / 1_000
        val pcm = ByteArray(n * 2)
        val amp = PEAK_AMPLITUDE * 32_767.0
        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE_HZ
            val u = i.toDouble() / (n - 1).coerceAtLeast(1)
            val s = when (sound) {
                CompanionSound.WAVE -> waveSample(t, u)
                CompanionSound.GENERATING -> generatingSample(t, u)
                CompanionSound.APPROVED -> approvedSample(t, u)
                CompanionSound.ERROR -> errorSample(t, u)
                CompanionSound.STANDBY -> standbySample(t, u)
                CompanionSound.BUBBLE_TAP -> tapSample(t, u)
                CompanionSound.PANEL_OPEN -> panelOpenSample(t, u)
            }.coerceIn(-1.0, 1.0)
            val v = (s * amp).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            pcm[i * 2] = (v and 0xFF).toByte()
            pcm[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return pcm
    }

    /** Warm rising fifth chime: C5 (523.25 Hz) -> G5 (783.99 Hz). */
    private fun waveSample(t: Double, u: Double): Double {
        val env = raisedEdge(u, 0.06, 0.25)
        val n1 = toneEnv(u, 0.0, 0.55) * (0.8 * sin(2 * PI * 523.25 * t) + 0.2 * sin(2 * PI * 1046.5 * t))
        val n2 = toneEnv(u, 0.42, 1.0) * (0.8 * sin(2 * PI * 783.99 * t) + 0.2 * sin(2 * PI * 1567.98 * t))
        return env * (n1 + n2) * 0.85
    }

    /** Subtle FM pulse: A4 (440 Hz) -> C#5 (554.37 Hz) with gentle modulation. */
    private fun generatingSample(t: Double, u: Double): Double {
        val env = raisedEdge(u, 0.08, 0.25)
        val fm1 = 0.35 * sin(2 * PI * 220.0 * t)
        val fm2 = 0.35 * sin(2 * PI * 277.18 * t)
        val p1 = toneEnv(u, 0.0, 0.46) * sin(2 * PI * 440.0 * t + fm1)
        val p2 = toneEnv(u, 0.50, 1.0) * sin(2 * PI * 554.37 * t + fm2)
        return env * (p1 + p2) * 0.85
    }

    /** Crisp three-note major triad arpeggio: C5 -> E5 -> G5. */
    private fun approvedSample(t: Double, u: Double): Double {
        val env = raisedEdge(u, 0.05, 0.22)
        val n1 = toneEnv(u, 0.0, 0.38) * sin(2 * PI * 523.25 * t)
        val n2 = toneEnv(u, 0.30, 0.68) * sin(2 * PI * 659.25 * t)
        val n3 = toneEnv(u, 0.60, 1.0) * (0.85 * sin(2 * PI * 783.99 * t) + 0.15 * sin(2 * PI * 1567.98 * t))
        return env * (n1 + n2 + n3) * 0.85
    }

    /** Calm descending tritone: E4 (329.63 Hz) -> Bb3 (233.08 Hz) with mild odd-harmonic FM. */
    private fun errorSample(t: Double, u: Double): Double {
        val env = raisedEdge(u, 0.06, 0.30)
        val fm1 = 0.45 * sin(2 * PI * 164.81 * t)
        val fm2 = 0.45 * sin(2 * PI * 116.54 * t)
        val n1 = toneEnv(u, 0.0, 0.50) * sin(2 * PI * 329.63 * t + fm1)
        val n2 = toneEnv(u, 0.45, 1.0) * sin(2 * PI * 233.08 * t + fm2)
        return env * (n1 + n2) * 0.85
    }

    /** Soft descending fifth with long tail: C5 (523.25 Hz) -> F4 (349.23 Hz). */
    private fun standbySample(t: Double, u: Double): Double {
        val env = raisedEdge(u, 0.06, 0.45)
        val n1 = toneEnv(u, 0.0, 0.50) * sin(2 * PI * 523.25 * t)
        val n2 = toneEnv(u, 0.40, 1.0) * sin(2 * PI * 349.23 * t)
        return env * (n1 + n2) * 0.75
    }

    /** Ultra-soft percussive blip at A5 (880 Hz), 48 ms. */
    private fun tapSample(t: Double, u: Double): Double {
        val env = raisedEdge(u, 0.10, 0.35) * exp(-4.0 * u)
        return env * sin(2 * PI * 880.0 * t) * 0.8
    }

    /** Soft upward frequency glide from 480 Hz to 720 Hz over 130 ms. */
    private fun panelOpenSample(t: Double, u: Double): Double {
        val env = raisedEdge(u, 0.12, 0.35)
        val dur = 0.130
        val phase = 2 * PI * (480.0 * t + 0.5 * (720.0 - 480.0) * t * t / dur)
        return env * sin(phase) * 0.8
    }

    private fun toneEnv(u: Double, start: Double, end: Double): Double {
        if (u < start || u > end) return 0.0
        val local = (u - start) / (end - start).coerceAtLeast(1e-6)
        return raisedEdge(local, 0.12, 0.30)
    }

    private fun raisedEdge(u: Double, attack: Double, release: Double): Double {
        val a = if (u < attack && attack > 0.0) 0.5 * (1.0 - cos(PI * u / attack)) else 1.0
        val r = if (u > 1.0 - release && release > 0.0) 0.5 * (1.0 - cos(PI * (1.0 - u) / release)) else 1.0
        return a * r
    }
}
