package dev.lattice.edge.decision

/**
 * The frame tool: the companion opens a decision, lets it go to the cloud, or closes it with the
 * outcome. Pure and testable; the phone code only stores [Result.json] when [Result.save] is true.
 */
object FrameTool {
    const val ACTION = "action"
    const val GOAL = "goal"
    const val MUST = "must"
    const val OPTIONS = "options"
    const val OUTCOME = "outcome"
    const val CLOUD_OK = "cloud_ok"

    /** [json] is the frame to store when [save] is true; [text] is what the calling model reads. */
    data class Result(val json: String?, val text: String, val save: Boolean = false)

    fun run(args: Map<String, String?>, current: String?, now: Long): Result {
        val action = args[ACTION]?.trim()?.lowercase().orEmpty()
        return when (action) {
            "open" -> open(args, now)
            "close" -> close(args, current, now)
            "cloud" -> cloud(args, current)
            "get" -> get(current, now)
            else -> Result(null, "Use action open, close, cloud or get.", false)
        }
    }

    private fun open(args: Map<String, String?>, now: Long): Result {
        val must = lines(args[MUST])
        val options = lines(args[OPTIONS])
        val frame = DecisionFrame.open(
            goal = args[GOAL].orEmpty(),
            must = must,
            options = options,
            now = now,
            cloudOk = args[CLOUD_OK]?.trim() == "true",
        ) ?: return Result(null, "Not saved: give the goal in one line.")
        return Result(frame.encode(), "Frame open.\n" + frame.render(now).orEmpty(), true)
    }

    private fun close(args: Map<String, String?>, current: String?, now: Long): Result {
        val frame = DecisionFrame.decode(current)
        if (frame == null || !frame.isOpen) return Result(null, "No open decision to close.")
        val outcome = args[OUTCOME].orEmpty().trim()
        if (outcome.isEmpty()) return Result(null, "Not closed: say what the user chose.")
        val closed = frame.close(outcome, now)
        return Result(closed.encode(), "Closed. Outcome recorded: ${closed.outcome}.", true)
    }

    private fun cloud(args: Map<String, String?>, current: String?): Result {
        val frame = DecisionFrame.decode(current)
        if (frame == null || !frame.isOpen) return Result(null, "No open decision to change.")
        val ok = args[CLOUD_OK]?.trim() == "true"
        val next = frame.withCloudOk(ok)
        val text = if (ok) {
            "Cloud use is on for this decision."
        } else {
            "Cloud use is off. The decision stays on the phone."
        }
        return Result(next.encode(), text, true)
    }

    private fun get(current: String?, now: Long): Result {
        val frame = DecisionFrame.decode(current) ?: return Result(null, "No open frame.")
        if (!frame.isOpen) {
            return Result(null, "The last decision is closed. Outcome: ${frame.outcome}.")
        }
        return Result(null, frame.render(now) ?: "No open frame.", false)
    }

    private fun lines(raw: String?): List<String> =
        raw.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
}
