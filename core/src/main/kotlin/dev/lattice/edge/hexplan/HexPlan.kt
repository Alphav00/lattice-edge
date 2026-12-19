package dev.lattice.edge.hexplan

import dev.lattice.edge.hash.Hashing
import dev.lattice.edge.screen.PilotRules

/** How much a step can change in the world (HP-01 section 5). */
enum class ActionClass { MONITOR, REVIEW, CHALLENGE }

/** The things a plan step may do. Typing is in the model so Dissent can be tested on it, but the pilot cannot type yet. */
enum class PlanAction(val word: String) {
    OPEN("open"),
    TAP("tap"),
    BACK("back"),
    TYPE("type"),
}

/**
 * One step of a plan: in app [app] (a package), do [action] to [target] (a name on screen, "-" for none), after
 * checking that every name in [expect] is on screen. [text] is what to type, for TYPE only.
 */
data class PlanStep(
    val app: String,
    val action: PlanAction,
    val target: String = "-",
    val expect: List<String> = emptyList(),
    val text: String? = null,
)

/**
 * A fixed, human-approved script (HP-01 section 3). The approval id is [hash]: change one word and it changes, so an
 * approval for one plan can never run another. Typed text is bound by its own hash, so the canonical form carries no text.
 */
data class HexPlan(val goal: String, val steps: List<PlanStep>) {
    fun canonical(): String = buildString {
        append("hexplan/1\n")
        append(PilotRules.normalize(goal)).append('\n')
        steps.forEachIndexed { i, s ->
            append(i + 1).append('|').append(s.app).append('|').append(s.action.word).append('|')
            append(PilotRules.normalize(s.target)).append('|')
            append(s.expect.map { PilotRules.normalize(it) }.sorted().joinToString(",")).append('|')
            append(s.text?.let { Hashing.sha256x12(it) } ?: "-").append('\n')
        }
    }

    /** SHA-256 of the canonical plan, in hex. */
    fun hash(): String = Hashing.sha256Hex(canonical())

    /** The first 12 characters, for the card. */
    fun shortHash(): String = hash().take(12)
}

object ActionClasses {
    /** Navigation (open, back, tap) reads and moves; typing changes a draft; anything with a consequence is a Challenge. */
    fun of(step: PlanStep): ActionClass = when {
        step.action == PlanAction.TYPE -> if (PilotRules.consequential(step.target)) ActionClass.CHALLENGE else ActionClass.REVIEW
        step.action == PlanAction.TAP && PilotRules.consequential(step.target) -> ActionClass.CHALLENGE
        else -> ActionClass.MONITOR
    }
}
