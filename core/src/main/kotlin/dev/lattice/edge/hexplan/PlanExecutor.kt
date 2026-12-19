package dev.lattice.edge.hexplan

import dev.lattice.edge.screen.PilotChoice
import dev.lattice.edge.screen.PilotNode
import dev.lattice.edge.screen.PilotRules
import dev.lattice.edge.witness.WitnessEvent
import kotlinx.coroutines.TimeoutCancellationException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeout

/** What is on screen now, as the host read it. [privateFieldOnScreen] is true when any node was a password or private field. */
data class ScreenLook(val host: String?, val nodes: List<PilotNode>, val width: Int, val height: Int, val privateFieldOnScreen: Boolean = false)

/**
 * Everything the executor needs from the phone, so it can be tested without one. The real host is the accessibility service
 * plus the Hex overlay and the Witness log; a fake is used in tests.
 */
interface PilotHost {
    fun nowMillis(): Long
    suspend fun pause(ms: Long)
    suspend fun look(): ScreenLook?
    /** Starts the app (OPEN). False when Android would not. */
    suspend fun open(app: String): Boolean
    /** Hex flies to ([x], [y]) and the call returns once it has arrived; it must give way to Stop quickly. */
    suspend fun fly(x: Int, y: Int, words: String)
    /** One tap at ([x], [y]). True when Android took it. */
    suspend fun tap(x: Int, y: Int): Boolean
    suspend fun back(): Boolean
    fun stopRequested(): Boolean
    /** Appends to Witness; null means the record could not be written. */
    fun record(event: WitnessEvent): Long?
    fun targetTag(label: String): String
    /** For the strip: step [n] of [total] and a state word. */
    fun progress(n: Int, total: Int, app: String, words: String)
}

enum class RunStatus { DONE, STOPPED }

/** How a run ended: [stepsDone] steps finished, [reason] null on DONE. [dispatched] counts gestures sent, for the A7 check. */
data class PlanRun(val status: RunStatus, val stepsDone: Int, val reason: StopReason?, val dispatched: Int)

/**
 * Runs an approved plan, one step at a time, with no model in the loop (HP-01 section 3). It stops, and does not go on by
 * itself, when: the plan hash is not the approved one, Stop is tapped, the screen is not what the plan expected, Dissent
 * objects or stays silent, the Witness cannot be written, or a step fails twice. Every attempt is recorded before it happens.
 */
class PlanExecutor(
    private val host: PilotHost,
    private val dissent: Dissent = RuleDissent,
    private val classify: (PlanStep) -> ActionClass = ActionClasses::of,
    private val dissentTimeoutMs: Long = DISSENT_TIMEOUT_MS,
    private val planTimeoutMs: Long = PLAN_TIMEOUT_MS,
) {
    suspend fun run(plan: HexPlan, approvedHash: String): PlanRun {
        val started = host.nowMillis()
        val total = plan.steps.size
        var done = 0
        var dispatched = 0
        fun ended(reason: StopReason, step: Int): PlanRun {
            val st = if (reason == StopReason.STOPPED_BY_USER) "stopped" else "refused"
            host.record(event(plan.steps.getOrNull(step - 1)?.app ?: "-", "plan", step, approvedHash, st, reason.name, "-"))
            host.progress(step.coerceAtLeast(1), total, plan.steps.getOrNull(step - 1)?.app ?: "-", "stopped: ${reason.words}")
            return PlanRun(RunStatus.STOPPED, done, reason, dispatched)
        }
        if (plan.hash() != approvedHash) return ended(StopReason.PLAN_CHANGED, 0)
        if (host.record(event("-", "plan", 0, approvedHash, "approved", "PLAN_APPROVED", "-")) == null) return PlanRun(RunStatus.STOPPED, 0, StopReason.WITNESS_UNWRITABLE, 0)
        for ((i, step) in plan.steps.withIndex()) {
            val n = i + 1
            if (plan.hash() != approvedHash) return ended(StopReason.PLAN_CHANGED, n)
            if (host.stopRequested()) return ended(StopReason.STOPPED_BY_USER, n)
            if (host.nowMillis() - started > planTimeoutMs) return ended(StopReason.PLAN_TIMEOUT, n)
            host.progress(n, total, step.app, "running")
            val result = when (step.action) {
                PlanAction.OPEN -> openStep(step, n, approvedHash)
                PlanAction.BACK -> backStep(step, n, approvedHash)
                PlanAction.TAP -> tapStep(step, n, approvedHash)
                PlanAction.TYPE -> StepEnd(StopReason.NOT_BUILT, 0)
            }
            dispatched += result.dispatched
            if (result.reason != null) return ended(result.reason, n)
            done = n
            host.progress(n, total, step.app, "done")
        }
        host.record(event("-", "plan", total, approvedHash, "done", "PLAN_DONE", "-"))
        return PlanRun(RunStatus.DONE, done, null, dispatched)
    }

    private class StepEnd(val reason: StopReason?, val dispatched: Int)

    private fun event(app: String, action: String, step: Int, approval: String, outcome: String, reason: String, target: String) =
        WitnessEvent(host.nowMillis(), app, action, step, approval, outcome, reason, target)

    /** Waits [ms] in short slices so Stop is seen within [POLL_MS]; true when Stop was tapped. */
    private suspend fun waitStoppable(ms: Long): Boolean {
        var waited = 0L
        while (waited < ms) {
            if (host.stopRequested()) return true
            host.pause(POLL_MS)
            waited += POLL_MS
        }
        return host.stopRequested()
    }

    private suspend fun openStep(step: PlanStep, n: Int, approval: String): StepEnd {
        if (step.app !in PilotRules.SPIKE_APPS) return StepEnd(StopReason.NOT_ALLOWED, 0)
        if (host.record(event(step.app, "open", n, approval, "attempted", "OPEN", "-")) == null) return StepEnd(StopReason.WITNESS_UNWRITABLE, 0)
        val took = host.open(step.app)
        if (!took) { host.record(event(step.app, "open", n, approval, "failed", "NOT_TAKEN", "-")); return StepEnd(StopReason.NOT_TAKEN, 0) }
        if (waitStoppable(OPEN_SETTLE_MS)) return StepEnd(StopReason.STOPPED_BY_USER, 0)
        val look = host.look()
        if (look?.host != step.app) { host.record(event(step.app, "open", n, approval, "failed", "WRONG_APP", "-")); return StepEnd(StopReason.WRONG_APP, 0) }
        host.record(event(step.app, "open", n, approval, "done", "OPENED", "-"))
        return StepEnd(null, 0)
    }

    private suspend fun backStep(step: PlanStep, n: Int, approval: String): StepEnd {
        val look = host.look()
        val v = ScreenVerifier.check(step, look?.host, look?.nodes.orEmpty(), look?.width ?: 0, look?.height ?: 0)
        if (!v.ok) return StepEnd(v.reason, 0)
        if (host.record(event(step.app, "back", n, approval, "attempted", "BACK", "-")) == null) return StepEnd(StopReason.WITNESS_UNWRITABLE, 0)
        if (host.stopRequested()) return StepEnd(StopReason.STOPPED_BY_USER, 0)
        val took = host.back()
        host.record(event(step.app, "back", n, approval, if (took) "done" else "failed", if (took) "BACK_SENT" else "NOT_TAKEN", "-"))
        if (!took) return StepEnd(StopReason.NOT_TAKEN, 0)
        if (waitStoppable(SETTLE_MS)) return StepEnd(StopReason.STOPPED_BY_USER, 1)
        return StepEnd(null, 1)
    }

    private suspend fun tapStep(step: PlanStep, n: Int, approval: String): StepEnd {
        var dispatched = 0
        repeat(MAX_TRIES) { attempt ->
            val look = host.look()
            val v = ScreenVerifier.check(step, look?.host, look?.nodes.orEmpty(), look?.width ?: 0, look?.height ?: 0)
            val target = v.target
            if (!v.ok || target == null || look == null) return StepEnd(v.reason ?: StopReason.LOW_CONFIDENCE, dispatched)
            val cls = classify(step)
            if (cls != ActionClass.MONITOR) {
                val answer = try {
                    withTimeout(dissentTimeoutMs) {
                        dissent.judge(DissentRequest(step, cls, ScreenSummary(look.host, look.nodes.size, look.privateFieldOnScreen)))
                    }
                } catch (_: TimeoutCancellationException) { null } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (answer == null) { host.record(event(step.app, "tap", n, approval, "refused", "DISSENT_SILENT", "-")); return StepEnd(StopReason.DISSENT_SILENT, dispatched) }
                host.record(event(step.app, "dissent", n, approval, answer.verdict.name.lowercase(), "DISSENT_" + answer.verdict.name, "-"))
                if (!answer.allowsRun) return StepEnd(StopReason.DISSENT_OBJECTED, dispatched)
            }
            val tag = host.targetTag(target.node.label)
            host.fly(target.x, target.y, "Tapping")
            if (waitStoppable(FLY_WAIT_MS)) return StepEnd(StopReason.STOPPED_BY_USER, dispatched)
            val again = host.look()
            val check = again?.let { PilotRules.choose(step.target, it.host, it.nodes, it.width, it.height) }
            if (again?.host != step.app || check !is PilotChoice.Target || !PilotRules.stillThere(target, check)) {
                host.record(event(step.app, "tap", n, approval, "refused", "SCREEN_MOVED", tag))
                return StepEnd(StopReason.SCREEN_MOVED, dispatched)
            }
            if (host.stopRequested()) return StepEnd(StopReason.STOPPED_BY_USER, dispatched)
            // Fail closed: the attempt is on the record before the tap goes out.
            if (host.record(event(step.app, "tap", n, approval, "attempted", "TAP", tag)) == null) return StepEnd(StopReason.WITNESS_UNWRITABLE, dispatched)
            val took = host.tap(target.x, target.y)
            if (took) dispatched++
            host.record(event(step.app, "tap", n, approval, if (took) "done" else "failed", if (took) "TAP_SENT" else "NOT_TAKEN", tag))
            if (!took) return StepEnd(StopReason.NOT_TAKEN, dispatched)
            if (waitStoppable(SETTLE_MS)) return StepEnd(StopReason.STOPPED_BY_USER, dispatched)
            val after = host.look()
            val changed = after != null && (after.host != look.host || fingerprint(after.nodes) != fingerprint(look.nodes))
            if (changed) return StepEnd(null, dispatched)
            host.record(event(step.app, "tap", n, approval, "failed", "NO_EFFECT", tag))
            if (attempt == MAX_TRIES - 1) return StepEnd(StopReason.NO_EFFECT, dispatched)
        }
        return StepEnd(StopReason.NO_EFFECT, dispatched)
    }

    private fun fingerprint(nodes: List<PilotNode>): Int = nodes.map { it.label }.sorted().hashCode()

    companion object {
        const val POLL_MS = 25L
        const val FLY_WAIT_MS = 560L
        const val SETTLE_MS = 700L
        const val OPEN_SETTLE_MS = 1_200L
        const val MAX_TRIES = 2
        const val DISSENT_TIMEOUT_MS = 2_000L
        const val PLAN_TIMEOUT_MS = 60_000L
    }
}
