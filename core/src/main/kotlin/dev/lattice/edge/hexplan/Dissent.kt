package dev.lattice.edge.hexplan

import dev.lattice.edge.screen.PilotRules

enum class DissentVerdict { MONITOR, REVIEW, OBJECT, BLOCK }

/** All Dissent sees: the proposed step, the screen summary and the action class. Never the planner's reasoning. */
data class DissentRequest(val step: PlanStep, val actionClass: ActionClass, val screen: ScreenSummary)

/** A summary with no screen text: where we are and whether anything private is on screen. */
data class ScreenSummary(val host: String?, val nodeCount: Int, val privateFieldOnScreen: Boolean)

data class DissentAnswer(
    val verdict: DissentVerdict,
    /** One sentence citing evidence, in our own words. */
    val reason: String,
    /** Null for the rule engine; a model's number is labelled "model confidence" and is never proof of safety. */
    val modelConfidence: Double? = null,
) {
    /** Only these two let a step run. */
    val allowsRun: Boolean get() = verdict == DissentVerdict.MONITOR || verdict == DissentVerdict.REVIEW
}

/** The independent second look (HP-01 section 6). Implementations: [RuleDissent] now, a Decide-model one later. */
fun interface Dissent {
    suspend fun judge(request: DissentRequest): DissentAnswer
}

/**
 * The rule engine. It is its own code with no shared state with the planner, so it cannot rubber-stamp a plan it wrote.
 * Monitor steps pass; Review steps pass unless a private field is on screen or the typed text looks like a number or code;
 * Challenge steps and apps outside the allow-list are blocked.
 */
object RuleDissent : Dissent {
    private val LONG_DIGITS = Regex("\\d[\\d\\s-]{4,}\\d")

    override suspend fun judge(request: DissentRequest): DissentAnswer {
        val step = request.step
        if (step.app !in PilotRules.SPIKE_APPS) return DissentAnswer(DissentVerdict.BLOCK, "The app is outside the three the test allows.")
        return when (request.actionClass) {
            ActionClass.CHALLENGE -> DissentAnswer(DissentVerdict.BLOCK, "The step could send, buy, delete or post something.")
            ActionClass.MONITOR -> DissentAnswer(DissentVerdict.MONITOR, "The step only reads or moves around.")
            ActionClass.REVIEW -> when {
                request.screen.privateFieldOnScreen -> DissentAnswer(DissentVerdict.OBJECT, "A private field is on screen.")
                step.text != null && LONG_DIGITS.containsMatchIn(step.text) -> DissentAnswer(DissentVerdict.OBJECT, "The text holds a long number that could be a code or an account.")
                else -> DissentAnswer(DissentVerdict.REVIEW, "A draft inside the approved plan.")
            }
        }
    }
}
