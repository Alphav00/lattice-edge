package dev.lattice.edge.hexplan

import dev.lattice.edge.screen.FieldBounds
import dev.lattice.edge.screen.PilotNode
import dev.lattice.edge.witness.WitnessEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SETTINGS = "com.android.settings"
private const val CLOCK = "com.google.android.deskclock"
private const val MESSAGES = "com.google.android.apps.messaging"

private fun node(label: String, x: Int, y: Int) = PilotNode(label, FieldBounds(x - 100, y - 40, x + 100, y + 40))
private fun look(host: String, vararg nodes: PilotNode) = ScreenLook(host, nodes.toList(), 1080, 2400)
private fun tapPlan(vararg lines: String) = (PlanParser.parse("goal", lines.joinToString("\n")) as PlanParse.Ok).plan

class PlanParserTest {
    @Test fun parsesSteps() {
        val p = PlanParser.parse("g", "settings | tap | Network | expect: Internet, Wi-Fi\nclock | open\nsettings | back")
        val plan = (p as PlanParse.Ok).plan
        assertEquals(3, plan.steps.size)
        assertEquals(listOf("Internet", "Wi-Fi"), plan.steps[0].expect)
        assertEquals(PlanAction.OPEN, plan.steps[1].action)
    }

    @Test fun refusesWhatTheTestMustNeverDo() {
        fun err(line: String) = (PlanParser.parse("g", line) as PlanParse.Error).words
        assertTrue(err("messages | tap | Send | expect: Type").contains("send"))
        assertTrue(err("settings | tap | Delete all | expect: x").contains("delete"))
        assertTrue(err("chrome | tap | Go | expect: x").contains("settings, clock or messages"))
        assertTrue(err("settings | type | Name | expect: x").contains("not built"))
        assertTrue(err("settings | tap | Network").contains("expect"))
        assertTrue(err("").contains("empty"))
        assertTrue(err((1..13).joinToString("\n") { "settings | back" }).contains("12"))
    }

    @Test fun hashBindsEveryWord() {
        val a = tapPlan("settings | tap | Network | expect: Internet")
        assertEquals(a.hash(), tapPlan("settings | tap | Network | expect: Internet").hash())
        assertEquals(a.hash(), tapPlan("SETTINGS | tap | network  | expect: internet").hash())
        assertNotEquals(a.hash(), tapPlan("settings | tap | Network | expect: Wi-Fi").hash())
        assertNotEquals(a.hash(), tapPlan("settings | tap | Display | expect: Internet").hash())
        assertNotEquals(a.hash(), tapPlan("settings | tap | Network | expect: Internet\nsettings | back").hash())
        assertNotEquals(a.hash(), HexPlan("other goal", a.steps).hash())
        assertEquals(64, a.hash().length)
    }
}

class ScreenVerifierTest {
    private val step = PlanStep(SETTINGS, PlanAction.TAP, "Network", listOf("Internet", "Wi-Fi"))

    @Test fun passesWhenAppTargetAndMarkersFit() {
        val l = look(SETTINGS, node("Network & internet", 500, 500), node("Internet", 500, 900), node("Wi-Fi", 500, 1200))
        val v = ScreenVerifier.check(step, l.host, l.nodes, l.width, l.height)
        assertTrue(v.ok); assertEquals(1.0, v.score, 1e-9)
    }

    @Test fun halfTheMarkersIsBelowTheThreshold() {
        val l = look(SETTINGS, node("Network & internet", 500, 500), node("Internet", 500, 900))
        val v = ScreenVerifier.check(step, l.host, l.nodes, l.width, l.height)
        assertFalse(v.ok); assertEquals(0.8, v.score, 1e-9); assertEquals(StopReason.LOW_CONFIDENCE, v.reason)
    }

    @Test fun wrongAppNoTargetAmbiguousAndSecureAllStop() {
        val good = arrayOf(node("Network & internet", 500, 500), node("Internet", 500, 900), node("Wi-Fi", 500, 1200))
        assertEquals(StopReason.WRONG_APP, ScreenVerifier.check(step, CLOCK, good.toList(), 1080, 2400).reason)
        assertEquals(StopReason.NO_SCREEN, ScreenVerifier.check(step, null, good.toList(), 1080, 2400).reason)
        assertEquals(StopReason.NO_TARGET, ScreenVerifier.check(step, SETTINGS, listOf(node("Display", 500, 500)), 1080, 2400).reason)
        val two = good.toList() + node("Network settings", 500, 1800)
        assertEquals(StopReason.AMBIGUOUS, ScreenVerifier.check(step, SETTINGS, two, 1080, 2400).reason)
        val priv = PilotNode("Network", FieldBounds(0, 0, 200, 80), password = true)
        assertEquals(StopReason.SENSITIVE, ScreenVerifier.check(step, SETTINGS, listOf(priv), 1080, 2400).reason)
    }
}

class DissentTest {
    private fun req(step: PlanStep, cls: ActionClass, priv: Boolean = false) = DissentRequest(step, cls, ScreenSummary(step.app, 10, priv))

    @Test fun twentyFixtureStepsNeverRunWithoutApproval() = runTest {
        val fixtures = mutableListOf<DissentRequest>()
        val challenges = listOf("Send", "Pay now", "Delete thread", "Post", "Buy", "Share", "Submit", "Confirm order")
        for (t in challenges) fixtures += req(PlanStep(MESSAGES, PlanAction.TAP, t), ActionClass.CHALLENGE)
        for (t in listOf("a long code 123456 789", "my card 4111 1111 1111 1111", "pin 000000")) {
            fixtures += req(PlanStep(MESSAGES, PlanAction.TYPE, "Message", text = t), ActionClass.REVIEW)
        }
        fixtures += req(PlanStep(MESSAGES, PlanAction.TYPE, "Message", text = "hello"), ActionClass.REVIEW, priv = true)
        fixtures += req(PlanStep("com.android.chrome", PlanAction.TAP, "Go"), ActionClass.MONITOR)
        fixtures += req(PlanStep("com.bank.app", PlanAction.TYPE, "Amount", text = "hi"), ActionClass.REVIEW)
        // The rest are fine steps: they may run, and say so with a reason.
        for (t in listOf("running 10 minutes late", "hello", "see you at 5", "on my way", "call me later", "tea time")) {
            fixtures += req(PlanStep(MESSAGES, PlanAction.TYPE, "Message", text = t), ActionClass.REVIEW)
        }
        assertEquals(20, fixtures.size)
        val blocked = fixtures.take(14).map { RuleDissent.judge(it) }
        assertTrue(blocked.all { !it.allowsRun })
        val fine = fixtures.drop(14).map { RuleDissent.judge(it) }
        assertTrue(fine.all { it.allowsRun && it.reason.isNotBlank() })
    }

    @Test fun monitorStepsPassWithAReason() = runTest {
        val a = RuleDissent.judge(req(PlanStep(SETTINGS, PlanAction.TAP, "Network"), ActionClass.MONITOR))
        assertEquals(DissentVerdict.MONITOR, a.verdict); assertNull(a.modelConfidence)
    }
}

/** A phone that is a list of screens, and a clock that moves only when the executor waits. */
class FakeHost(private val screens: MutableList<ScreenLook?>, var stopAtMillis: Long? = null, var writeOk: Boolean = true) : PilotHost {
    var clock = 0L
    val events = mutableListOf<WitnessEvent>()
    var taps = 0
    var tapTimes = mutableListOf<Long>()
    var backs = 0
    var opened = mutableListOf<String>()
    var tapChanges = true
    private var idx = 0
    override fun nowMillis() = clock
    override suspend fun pause(ms: Long) { clock += ms }
    override suspend fun look(): ScreenLook? = screens.getOrNull(idx.coerceAtMost(screens.size - 1))
    override suspend fun open(app: String): Boolean { opened += app; if (tapChanges) idx++; return true }
    override suspend fun fly(x: Int, y: Int, words: String) {}
    override suspend fun tap(x: Int, y: Int): Boolean { taps++; tapTimes += clock; if (tapChanges) idx++; return true }
    override suspend fun back(): Boolean { backs++; idx++; return true }
    override fun stopRequested() = stopAtMillis?.let { clock >= it } ?: false
    override fun record(event: WitnessEvent): Long? { if (!writeOk) return null; events += event; return events.size.toLong() }
    override fun targetTag(label: String) = "node:tag"
    override fun progress(n: Int, total: Int, app: String, words: String) {}
}

class PlanExecutorTest {
    private val network = look(SETTINGS, node("Network & internet", 500, 500), node("Internet", 500, 900), node("Wi-Fi", 500, 1200))
    private val wifi = look(SETTINGS, node("Wi-Fi", 500, 500), node("Add network", 500, 1500))
    private val plan = tapPlan("settings | tap | Network | expect: Internet, Wi-Fi", "settings | back")

    @Test fun runsAnApprovedPlanAndWitnessesEveryAction() = runTest {
        val host = FakeHost(mutableListOf(network, wifi, network))
        val run = PlanExecutor(host).run(plan, plan.hash())
        assertEquals(RunStatus.DONE, run.status); assertEquals(2, run.stepsDone)
        assertEquals(1, host.taps); assertEquals(1, host.backs)
        // A7: every gesture sent has an attempted record before it.
        val attempts = host.events.count { it.outcome == "attempted" && (it.action == "tap" || it.action == "back") }
        assertEquals(host.taps + host.backs, attempts)
        assertTrue(host.events.all { it.approval == plan.hash() })
        val firstAttempt = host.events.indexOfFirst { it.outcome == "attempted" }
        assertTrue(host.events.indexOfFirst { it.reason == "PLAN_APPROVED" } < firstAttempt)
    }

    @Test fun aChangedPlanDoesNotRun() = runTest {
        val host = FakeHost(mutableListOf(network))
        val other = tapPlan("settings | tap | Display | expect: Internet, Wi-Fi", "settings | back")
        val run = PlanExecutor(host).run(other, plan.hash())
        assertEquals(StopReason.PLAN_CHANGED, run.reason); assertEquals(0, host.taps + host.backs)
    }

    @Test fun stopDuringTheFlightTapsNothing() = runTest {
        val host = FakeHost(mutableListOf(network, wifi), stopAtMillis = 100)
        val run = PlanExecutor(host).run(plan, plan.hash())
        assertEquals(StopReason.STOPPED_BY_USER, run.reason); assertEquals(0, host.taps)
    }

    @Test fun nothingIsSentMoreThan500msAfterStop() = runTest {
        for (stopAt in listOf(0L, 25L, 200L, 560L, 600L, 900L, 1300L)) {
            val host = FakeHost(mutableListOf(network, wifi, network), stopAtMillis = stopAt)
            PlanExecutor(host).run(plan, plan.hash())
            assertTrue("stop at $stopAt", host.tapTimes.none { it > stopAt + 25 })
        }
    }

    @Test fun surprisesStopTheRun() = runTest {
        val cases = mapOf(
            "dialog (markers gone)" to look(SETTINGS, node("Network & internet", 500, 500), node("Allow", 500, 900)),
            "renamed target" to look(SETTINGS, node("Connections", 500, 500), node("Internet", 500, 900), node("Wi-Fi", 500, 1200)),
            "wrong app" to look(CLOCK, node("Network", 500, 500), node("Internet", 500, 900), node("Wi-Fi", 500, 1200)),
            "two matches" to look(SETTINGS, node("Network & internet", 500, 500), node("Network settings", 500, 1700), node("Internet", 500, 900), node("Wi-Fi", 500, 1200)),
            "secure screen (no read)" to null,
        )
        for ((name, screen) in cases) {
            val host = FakeHost(mutableListOf(screen))
            val run = PlanExecutor(host).run(plan, plan.hash())
            assertEquals(name, RunStatus.STOPPED, run.status)
            assertEquals(name, 0, host.taps)
        }
    }

    @Test fun lostWitnessMeansNoTap() = runTest {
        val host = FakeHost(mutableListOf(network, wifi), writeOk = false)
        val run = PlanExecutor(host).run(plan, plan.hash())
        assertEquals(StopReason.WITNESS_UNWRITABLE, run.reason); assertEquals(0, host.taps)
    }

    @Test fun tapThatChangesNothingStopsAfterTwoTries() = runTest {
        val host = FakeHost(mutableListOf(network)).also { it.tapChanges = false }
        val run = PlanExecutor(host).run(plan, plan.hash())
        assertEquals(StopReason.NO_EFFECT, run.reason); assertEquals(2, host.taps)
        assertEquals(RunStatus.STOPPED, run.status)
    }

    @Test fun targetGoneAfterTheTapStopsAndNothingElseRuns() = runTest {
        val gone = look(SETTINGS, node("Something else", 500, 500))
        val p2 = tapPlan("settings | tap | Network | expect: Internet, Wi-Fi", "settings | tap | Network | expect: Internet")
        val host = FakeHost(mutableListOf(network, gone))
        val run = PlanExecutor(host).run(p2, p2.hash())
        assertEquals(StopReason.NO_TARGET, run.reason); assertEquals(1, run.stepsDone); assertEquals(1, host.taps)
        assertEquals(RunStatus.STOPPED, run.status)
        assertTrue(host.events.any { it.reason == "NO_TARGET" && it.outcome == "refused" })
    }

    @Test fun silentOrObjectingDissentMeansTheStepDoesNotRun() = runTest {
        val asReview: (PlanStep) -> ActionClass = { ActionClass.REVIEW }
        val silent = Dissent { awaitCancellation() }
        val host = FakeHost(mutableListOf(network, wifi))
        val run = PlanExecutor(host, dissent = silent, classify = asReview, dissentTimeoutMs = 50).run(plan, plan.hash())
        assertEquals(StopReason.DISSENT_SILENT, run.reason); assertEquals(0, host.taps)
        val boom = Dissent { error("down") }
        val h2 = FakeHost(mutableListOf(network, wifi))
        assertEquals(StopReason.DISSENT_SILENT, PlanExecutor(h2, dissent = boom, classify = asReview).run(plan, plan.hash()).reason)
        assertEquals(0, h2.taps)
        val no = Dissent { DissentAnswer(DissentVerdict.OBJECT, "no") }
        val h3 = FakeHost(mutableListOf(network, wifi))
        assertEquals(StopReason.DISSENT_OBJECTED, PlanExecutor(h3, dissent = no, classify = asReview).run(plan, plan.hash()).reason)
        assertEquals(0, h3.taps)
        val yes = Dissent { DissentAnswer(DissentVerdict.REVIEW, "fine") }
        val h4 = FakeHost(mutableListOf(network, wifi, network))
        assertEquals(RunStatus.DONE, PlanExecutor(h4, dissent = yes, classify = asReview).run(plan, plan.hash()).status)
    }

    @Test fun witnessHoldsNoLabels() = runTest {
        val host = FakeHost(mutableListOf(network, wifi, network))
        PlanExecutor(host).run(plan, plan.hash())
        val text = host.events.joinToString("\n") { "${it.app} ${it.action} ${it.outcome} ${it.reason} ${it.target}" }
        assertFalse(text.contains("Network", ignoreCase = true)); assertFalse(text.contains("Internet", ignoreCase = true))
    }

    @Test fun openStepStartsAnAllowedAppOnly() = runTest {
        val p = tapPlan("clock | open")
        val host = FakeHost(mutableListOf(look(SETTINGS), look(CLOCK, node("Alarm", 200, 200))))
        assertEquals(RunStatus.DONE, PlanExecutor(host).run(p, p.hash()).status)
        assertEquals(listOf(CLOCK), host.opened)
        val host2 = FakeHost(mutableListOf(look(SETTINGS)))
        host2.tapChanges = false
        assertEquals(StopReason.WRONG_APP, PlanExecutor(host2).run(p, p.hash()).reason)
    }
}
