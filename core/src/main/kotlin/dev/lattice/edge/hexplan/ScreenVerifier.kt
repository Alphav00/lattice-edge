package dev.lattice.edge.hexplan

import dev.lattice.edge.screen.PilotChoice
import dev.lattice.edge.screen.PilotNode
import dev.lattice.edge.screen.PilotRefusal
import dev.lattice.edge.screen.PilotRules

enum class StopReason(val words: String) {
    PLAN_CHANGED("The plan is not the one that was approved."),
    STOPPED_BY_USER("Stopped."),
    PLAN_TIMEOUT("The plan took longer than a minute."),
    NO_SCREEN("There is no app on screen to act in."),
    WRONG_APP("The app in front is not the one in the plan."),
    NO_TARGET("The thing to tap is not on this screen."),
    AMBIGUOUS("More than one thing has that name."),
    SENSITIVE("A private field is involved."),
    NOT_ALLOWED("That step is outside what the test allows."),
    LOW_CONFIDENCE("The screen is not what the plan expected."),
    SCREEN_MOVED("The screen moved while Hex was flying."),
    DISSENT_OBJECTED("The independent check objected."),
    DISSENT_SILENT("The independent check gave no answer, so the step did not run."),
    WITNESS_UNWRITABLE("The Witness record could not be written."),
    NO_EFFECT("The tap changed nothing, twice."),
    NOT_TAKEN("Android did not take the tap."),
    NOT_BUILT("That action is not built in this test yet."),
}

/** What the verifier made of the screen before one step. */
data class Verification(val score: Double, val ok: Boolean, val reason: StopReason?, val target: PilotChoice.Target?)

/**
 * The screen check before every step (HP-01 section 3, point 3): the app in front must be the planned one, the target must
 * be found exactly once, and the expected names must be on screen. Score = 0.6 for the app and target, plus 0.4 times the share
 * of expected names present. The step runs only at or above [threshold] (proposed 0.85 in the spec). Pure and JVM-tested.
 */
object ScreenVerifier {
    const val THRESHOLD = 0.85
    private const val BASE = 0.6

    fun check(step: PlanStep, host: String?, nodes: List<PilotNode>, width: Int, height: Int, threshold: Double = THRESHOLD): Verification {
        if (host == null) return Verification(0.0, false, StopReason.NO_SCREEN, null)
        if (host != step.app) return Verification(0.0, false, StopReason.WRONG_APP, null)
        var target: PilotChoice.Target? = null
        if (step.action == PlanAction.TAP) {
            when (val c = PilotRules.choose(step.target, host, nodes, width, height)) {
                is PilotChoice.Target -> target = c
                is PilotChoice.Refused -> return Verification(0.0, false, reasonOf(c.reason), null)
            }
        }
        val labels = nodes.map { PilotRules.normalize(it.label) }
        val present = step.expect.count { e ->
            val q = PilotRules.normalize(e)
            q.isNotEmpty() && labels.any { " $it ".contains(" $q ") }
        }
        val share = if (step.expect.isEmpty()) 1.0 else present.toDouble() / step.expect.size
        val score = BASE + (1.0 - BASE) * share
        return if (score >= threshold) Verification(score, true, null, target) else Verification(score, false, StopReason.LOW_CONFIDENCE, null)
    }

    private fun reasonOf(r: PilotRefusal): StopReason = when (r) {
        PilotRefusal.NO_MATCH, PilotRefusal.OFF_SCREEN, PilotRefusal.DISABLED, PilotRefusal.EMPTY_QUERY -> StopReason.NO_TARGET
        PilotRefusal.AMBIGUOUS -> StopReason.AMBIGUOUS
        PilotRefusal.SENSITIVE -> StopReason.SENSITIVE
        PilotRefusal.CONSEQUENTIAL, PilotRefusal.APP_NOT_ALLOWED -> StopReason.NOT_ALLOWED
    }
}
