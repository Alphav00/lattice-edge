package dev.lattice.edge.avatar

/** What the assistant is doing, as the overlay sees it. */
sealed interface AvatarSignal {
    /** Overlay just appeared (service start, or the user turned it on). */
    data object Appeared : AvatarSignal
    /** A request is running (overlay ask, notification reply or in-app chat). */
    data object Busy : AvatarSignal
    /** A reply finished; [failed] for an error row. */
    data class Replied(val failed: Boolean) : AvatarSignal
    /** The user touched the avatar. */
    data object Touched : AvatarSignal
    /** The user is typing a question in the panel. */
    data object Typing : AvatarSignal
    /** The user kept an answer (copied it from the panel). */
    data object Kept : AvatarSignal
    /** The panel closed on an answer that was not kept (#116). Quiet: back to idle, never an error. */
    data object Dismissed : AvatarSignal
    /** The user asked for the same question again (#116); a Busy signal follows at once. */
    data object Retried : AvatarSignal
    /** The user pinned the selected quick-macro chip (#116). Nothing but the chip is stored. */
    data object PinSkill : AvatarSignal
    /** Text-to-speech started ([on] true) or ended ([on] false) reading a reply aloud (#112). */
    data class Speaking(val on: Boolean) : AvatarSignal
}

/**
 * Pure pose reducer for the overlay. Every [AvatarPose] has a producer: Appeared/Touched -> WAVE,
 * Busy -> GENERATING, Replied -> TALK or ERROR, Typing -> TUNING, Kept and PinSkill -> APPROVED,
 * Retried -> TUNING, Dismissed -> IDLE, timeouts -> IDLE
 * and STANDBY. Speaking(true) -> TALK, held (no timeout) until Speaking(false) or another pose; a
 * transient pose that ends while speech still plays returns to TALK. Transient poses (greeting, talk,
 * error, done) otherwise fall back to [AvatarPose.IDLE] after [TRANSIENT_MS]; idle drops to [AvatarPose.STANDBY] after [STANDBY_MS] of
 * no signals. [AvatarPose.GENERATING] never times out on its own: only a reply ends it.
 */
class AvatarMood(startMs: Long) {
    var pose: AvatarPose = AvatarPose.IDLE
        private set
    /** When [pose] began; the sprite frame counts from here. */
    var poseStartMs: Long = startMs
        private set
    /** The pose before the latest change, or null before the first change; a crossfade fades out of it. */
    var previousPose: AvatarPose? = null
        private set
    /** When [previousPose] began, so the outgoing pose can still be sampled during a crossfade. */
    var previousPoseStartMs: Long = startMs
        private set
    private var lastSignalMs: Long = startMs
    /** True between Speaking(true) and Speaking(false): TALK does not time out while speech plays. */
    var speaking: Boolean = false
        private set

    fun on(signal: AvatarSignal, nowMs: Long): AvatarPose {
        lastSignalMs = nowMs
        val next = when (signal) {
            AvatarSignal.Busy -> AvatarPose.GENERATING
            is AvatarSignal.Replied -> if (signal.failed) AvatarPose.ERROR else AvatarPose.TALK
            // While a reply streams, nothing but the reply itself changes the pose.
            AvatarSignal.Appeared, AvatarSignal.Touched -> if (pose == AvatarPose.GENERATING) pose else AvatarPose.WAVE
            AvatarSignal.Typing -> if (pose == AvatarPose.GENERATING) pose else AvatarPose.TUNING
            AvatarSignal.Kept -> if (pose == AvatarPose.GENERATING) pose else AvatarPose.APPROVED
            AvatarSignal.PinSkill -> if (pose == AvatarPose.GENERATING) pose else AvatarPose.APPROVED
            AvatarSignal.Retried -> if (pose == AvatarPose.GENERATING) pose else AvatarPose.TUNING
            AvatarSignal.Dismissed -> if (pose == AvatarPose.GENERATING) pose else if (speaking) AvatarPose.TALK else AvatarPose.IDLE
            is AvatarSignal.Speaking -> {
                speaking = signal.on
                // Speech starting shows TALK; speech ending leaves the pose to its own timeout.
                if (signal.on && pose != AvatarPose.GENERATING) AvatarPose.TALK else pose
            }
        }
        set(next, nowMs)
        return pose
    }

    /** Advances timeouts; call from the frame clock. */
    fun tick(nowMs: Long): AvatarPose {
        val inPose = nowMs - poseStartMs
        when (pose) {
            AvatarPose.GENERATING, AvatarPose.STANDBY -> Unit
            AvatarPose.TALK -> if (!speaking && inPose >= TRANSIENT_MS) set(AvatarPose.IDLE, nowMs)
            AvatarPose.IDLE -> if (nowMs - lastSignalMs >= STANDBY_MS) set(AvatarPose.STANDBY, nowMs)
            // A short pose (wave, tuning, approved) during speech goes back to TALK, not IDLE.
            else -> if (inPose >= TRANSIENT_MS) set(if (speaking) AvatarPose.TALK else AvatarPose.IDLE, nowMs)
        }
        return pose
    }

    private fun set(next: AvatarPose, nowMs: Long) {
        if (next != pose) {
            previousPose = pose
            previousPoseStartMs = poseStartMs
            pose = next
            poseStartMs = nowMs
        }
    }

    companion object {
        const val TRANSIENT_MS = 4_000L
        const val STANDBY_MS = 90_000L
    }
}
