package dev.lattice.edge.ime

/**
 * The words the keyboard shows around Apply and Copy (#83). Kept here, away from Android, so every
 * state of the result panel is unit-tested.
 */
object ApplyFeedback {
    const val LABEL_APPLY = "Apply"
    const val LABEL_BUSY = "…"
    const val LABEL_BLOCKED = "Can't apply"

    /** Longest engine error repeated in a message. */
    const val MAX_CAUSE = 160

    /** Apply's label: busy while streaming, blocked when a result is showing that cannot be applied. */
    fun label(streaming: Boolean, candidate: Candidate?): String = when {
        streaming -> LABEL_BUSY
        candidate == null || candidate.done -> LABEL_APPLY
        else -> LABEL_BLOCKED
    }

    /** What an Apply tap says when there is nothing it can write. [candidate] is the one on screen. */
    fun blocked(candidate: Candidate?): String {
        if (candidate == null) return "Nothing to apply yet"
        // The run finished, but the model saw only part of the text: Copy would keep a rewrite of that
        // part alone, and Cycle would hit the same cut.
        if (candidate.error == Candidate.TOO_LONG) {
            return "Can't apply: the text was too long for this model, so it only saw part of it. Select less and try again."
        }
        val cause = candidate.error?.takeIf { it.isNotBlank() }?.let { " (${it.take(MAX_CAUSE)})" } ?: ""
        return if (candidate.text.isBlank()) {
            "Nothing to apply: the run ended with no text$cause. Tap Cycle to try again."
        } else {
            "Can't apply: this result didn't finish$cause. Tap Copy to keep the text, or Cycle to try again."
        }
    }

    /** What an Apply tap says when the write guard refused, with the guard's own [reason]. */
    fun refused(reason: String): String = "Not applied: $reason. Tap Copy to keep the result."

    /** The text Copy may take, or null when the result on screen is missing or blank. */
    fun copyable(candidate: Candidate?): String? = candidate?.text?.takeIf { it.isNotBlank() }

    fun nothingToCopy(streaming: Boolean): String = if (streaming) "Nothing to copy yet" else "Nothing to copy"
}
