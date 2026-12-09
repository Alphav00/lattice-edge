package dev.lattice.edge.avatar

/**
 * Privacy-preserving structured feedback/reward event derived from [AvatarSignal] (#116).
 *
 * Intentionally excludes raw user prompt or assistant response text so online adaptation
 * signals never log or persist sensitive screen/input/reply content.
 */
data class AvatarFeedbackEvent(
    val kind: Kind,
    val reward: Double,
    val macroName: String? = null,
    val answerChars: Int = 0,
    val answerIsError: Boolean = false,
    val atMs: Long,
) {
    enum class Kind(val wireName: String) {
        KEPT("kept"),
        DISMISSED("dismissed"),
        RETRIED("retried"),
        PIN_SKILL("pin_skill"),
    }

    /** Single-line non-sensitive telemetry summary safe for debug logs. */
    fun logSummary(): String = buildString {
        append("feedback=").append(kind.wireName)
        append("; reward=").append(reward)
        macroName?.let { append("; macro=").append(it) }
        if (answerChars > 0) append("; answerChars=").append(answerChars)
        if (answerIsError) append("; error=true")
    }
}

/**
 * Bounded in-memory stream of structured [AvatarFeedbackEvent] records (#116).
 * Never retains raw prompt or answer strings.
 */
class AvatarFeedbackLedger(private val maxEvents: Int = DEFAULT_MAX_EVENTS) {
    private val buffer = ArrayDeque<AvatarFeedbackEvent>(maxEvents.coerceAtLeast(1))

    val events: List<AvatarFeedbackEvent>
        get() = buffer.toList()

    fun record(
        signal: AvatarSignal,
        atMs: Long,
        macroName: String? = null,
        answerChars: Int = 0,
        answerIsError: Boolean = false,
    ): AvatarFeedbackEvent? {
        val (kind, reward) = when (signal) {
            AvatarSignal.Kept -> AvatarFeedbackEvent.Kind.KEPT to REWARD_KEPT
            AvatarSignal.Dismissed -> AvatarFeedbackEvent.Kind.DISMISSED to REWARD_DISMISSED
            AvatarSignal.Retried -> AvatarFeedbackEvent.Kind.RETRIED to REWARD_RETRIED
            AvatarSignal.PinSkill -> AvatarFeedbackEvent.Kind.PIN_SKILL to REWARD_PIN_SKILL
            else -> return null
        }
        val event = AvatarFeedbackEvent(
            kind = kind,
            reward = reward,
            macroName = macroName,
            answerChars = answerChars.coerceAtLeast(0),
            answerIsError = answerIsError,
            atMs = atMs,
        )
        if (buffer.size >= maxEvents) {
            buffer.removeFirst()
        }
        buffer.addLast(event)
        return event
    }

    fun clear() {
        buffer.clear()
    }

    companion object {
        const val DEFAULT_MAX_EVENTS = 128
        const val REWARD_KEPT = 1.0
        const val REWARD_PIN_SKILL = 0.75
        const val REWARD_RETRIED = -0.25
        const val REWARD_DISMISSED = -0.5
    }
}
