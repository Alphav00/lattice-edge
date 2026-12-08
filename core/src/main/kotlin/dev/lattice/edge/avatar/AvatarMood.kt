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
}

/**
 * Pure pose reducer for the overlay. Every [AvatarPose] has a producer: Appeared/Touched -> WAVE,
 * Busy -> GENERATING, Replied -> TALK or ERROR, Typing -> TUNING, Kept -> APPROVED, timeouts -> IDLE
 * and STANDBY. Transient poses (greeting, talk, error, done) fall back to
 * [AvatarPose.IDLE] after [TRANSIENT_MS]; idle drops to [AvatarPose.STANDBY] after [STANDBY_MS] of
 * no signals. [AvatarPose.GENERATING] never times out on its own: only a reply ends it.
 */
class AvatarMood(startMs: Long) {
    var pose: AvatarPose = AvatarPose.IDLE
        private set
    /** When [pose] began; the sprite frame counts from here. */
    var poseStartMs: Long = startMs
        private set
    private var lastSignalMs: Long = startMs

    fun on(signal: AvatarSignal, nowMs: Long): AvatarPose {
        lastSignalMs = nowMs
        val next = when (signal) {
            AvatarSignal.Busy -> AvatarPose.GENERATING
            is AvatarSignal.Replied -> if (signal.failed) AvatarPose.ERROR else AvatarPose.TALK
            // While a reply streams, nothing but the reply itself changes the pose.
            AvatarSignal.Appeared, AvatarSignal.Touched -> if (pose == AvatarPose.GENERATING) pose else AvatarPose.WAVE
            AvatarSignal.Typing -> if (pose == AvatarPose.GENERATING) pose else AvatarPose.TUNING
            AvatarSignal.Kept -> if (pose == AvatarPose.GENERATING) pose else AvatarPose.APPROVED
        }
        set(next, nowMs)
        return pose
    }

    /** Advances timeouts; call from the frame clock. */
    fun tick(nowMs: Long): AvatarPose {
        val inPose = nowMs - poseStartMs
        when (pose) {
            AvatarPose.GENERATING, AvatarPose.STANDBY -> Unit
            AvatarPose.IDLE -> if (nowMs - lastSignalMs >= STANDBY_MS) set(AvatarPose.STANDBY, nowMs)
            else -> if (inPose >= TRANSIENT_MS) set(AvatarPose.IDLE, nowMs)
        }
        return pose
    }

    private fun set(next: AvatarPose, nowMs: Long) {
        if (next != pose) { pose = next; poseStartMs = nowMs }
    }

    companion object {
        const val TRANSIENT_MS = 4_000L
        const val STANDBY_MS = 90_000L
    }
}
