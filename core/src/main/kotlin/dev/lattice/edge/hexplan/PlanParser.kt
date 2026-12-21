package dev.lattice.edge.hexplan

import dev.lattice.edge.screen.PilotRules

sealed interface PlanParse {
    data class Ok(val plan: HexPlan) : PlanParse

    /** [line] is 1-based, or 0 for the plan as a whole; [words] is what the person reads. */
    data class Error(val line: Int, val words: String) : PlanParse
}

/**
 * Turns the typed plan into a [HexPlan], or says which line is wrong. One step per line:
 *
 *     settings | tap | Network | expect: Internet, Wi-Fi
 *     clock | open
 *     settings | back
 *
 * Refused here, before any card is shown: more than 12 steps, an app outside the three, an action that sends,
 * buys, deletes or posts, typing (not built in this test), and a tap with nothing to check the screen against.
 */
object PlanParser {
    const val MAX_STEPS = 12

    val APPS: Map<String, String> = mapOf(
        "settings" to "com.android.settings",
        "clock" to "com.google.android.deskclock",
        "messages" to "com.google.android.apps.messaging",
    )

    fun parse(goal: String, text: String): PlanParse {
        val lines = text.lines().mapIndexed { i, l -> (i + 1) to l.trim() }.filter { it.second.isNotEmpty() }
        if (lines.isEmpty()) return PlanParse.Error(0, "The plan is empty. Write one step per line.")
        if (lines.size > MAX_STEPS) return PlanParse.Error(0, "A plan has at most $MAX_STEPS steps.")
        val steps = ArrayList<PlanStep>()
        for ((n, line) in lines) {
            val parts = line.split('|').map { it.trim() }
            if (parts.size < 2) return PlanParse.Error(n, "Line $n: write it as  app | action | target | expect: a, b")
            val pkg = APPS[PilotRules.normalize(parts[0])]
                ?: return PlanParse.Error(n, "Line $n: the app must be settings, clock or messages.")
            val action = PlanAction.entries.firstOrNull { it.word == PilotRules.normalize(parts[1]) }
                ?: return PlanParse.Error(n, "Line $n: the action must be open, tap or back.")
            if (action == PlanAction.TYPE) return PlanParse.Error(n, "Line $n: typing is not built in this test yet.")
            val target = parts.getOrNull(2)?.takeIf { it.isNotEmpty() } ?: "-"
            val expect = parts.drop(3).firstOrNull { it.startsWith("expect", ignoreCase = true) }
                ?.substringAfter(':', "")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val step = PlanStep(pkg, action, target, expect)
            if (action == PlanAction.TAP) {
                if (target == "-") return PlanParse.Error(n, "Line $n: say what to tap.")
                if (ActionClasses.of(step) == ActionClass.CHALLENGE) {
                    return PlanParse.Error(n, "Line $n: that could send, buy, delete or post something. HexCore does not do that in this test.")
                }
                if (expect.isEmpty()) return PlanParse.Error(n, "Line $n: add  expect: a name that is on screen before this tap.")
            }
            steps += step
        }
        return PlanParse.Ok(HexPlan(goal.trim(), steps))
    }
}
