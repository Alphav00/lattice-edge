package dev.lattice.edge.pilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.graph
import dev.lattice.edge.overlay.FormFillOverlay
import dev.lattice.edge.witness.WitnessChain
import dev.lattice.edge.witness.WitnessEvent
import dev.lattice.edge.screen.FieldBounds
import dev.lattice.edge.hexplan.HexPlan
import dev.lattice.edge.hexplan.PilotHost
import dev.lattice.edge.hexplan.PlanExecutor
import dev.lattice.edge.hexplan.RunStatus
import dev.lattice.edge.hexplan.ScreenLook
import dev.lattice.edge.screen.PilotNode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How an approved plan ended, for the toast and the debug log: numbers and words only, never a label or screen text.
 * [stopMs] is from Stop being tapped to the executor standing still; [lateGestures] counts taps or backs sent more than
 * [STOP_BUDGET_MS] after Stop (the spec's 500 ms bound), which must stay 0.
 */
data class PilotSummary(
    val finished: Boolean,
    val stepsDone: Int,
    val steps: Int,
    val reason: String?,
    val dispatched: Int,
    val stopMs: Long?,
    val lateGestures: Int,
    val totalMs: Long,
)

/** Hex Pilot spike: run a plan the user approved. Null from [ScreenGuard.pilot] when the service is off. */
interface PilotPort {
    /** Runs [plan] if, and only if, its hash is [approvedHash]. Stops on Stop or on anything unexpected. */
    suspend fun runPlan(plan: HexPlan, approvedHash: String, themeMode: ThemeMode): PilotSummary
}

const val STOP_BUDGET_MS = 500L

/** The nodes of [root] that carry a name (text or description) and are on screen, with the flags the rules need. */
internal fun readPilotNodes(root: AccessibilityNodeInfo, maxMillis: Long = 250L, maxVisited: Int = 1_500): Pair<List<PilotNode>, Boolean> {
    var privateSeen = false
    val started = SystemClock.uptimeMillis()
    val out = ArrayList<PilotNode>()
    var visited = 0
    fun walk(n: AccessibilityNodeInfo?) {
        if (n == null || visited >= maxVisited || out.size >= MAX_PILOT_NODES || SystemClock.uptimeMillis() - started > maxMillis) return
        visited++
        if (n.isVisibleToUser) {
            val sensitive = Build.VERSION.SDK_INT >= 34 && n.isAccessibilityDataSensitive
            if (n.isPassword || sensitive) privateSeen = true
            val label = (n.text ?: n.contentDescription)?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            if (label.isNotEmpty() && label.length <= MAX_LABEL) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                out += PilotNode(
                    label = if (n.isPassword || sensitive) "" else label,
                    bounds = FieldBounds(r.left, r.top, r.right, r.bottom),
                    clickable = n.isClickable,
                    enabled = n.isEnabled,
                    password = n.isPassword,
                    sensitive = sensitive,
                )
            }
        }
        for (i in 0 until n.childCount) walk(n.getChild(i))
    }
    walk(root)
    return out.filter { it.label.isNotEmpty() } to privateSeen
}

private const val MAX_PILOT_NODES = 400
private const val MAX_LABEL = 120

/** The phone side of [PlanExecutor]: the accessibility service for reading and gestures, Hex's overlay for the flight and Stop. */
internal class AndroidPilotHost(
    private val service: AccessibilityService,
    private val overlay: FormFillOverlay,
    private val foreignRoot: () -> AccessibilityNodeInfo?,
    private val witness: WitnessLog,
    private val appLabel: (String) -> String,
) : PilotHost {
    private val display = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    private var stopSeenAt = 0L
    private val gestureTimes = ArrayList<Long>()

    override fun nowMillis(): Long = SystemClock.elapsedRealtime()
    override suspend fun pause(ms: Long) { delay(ms) }

    override suspend fun look(): ScreenLook? {
        val root = withContext(Dispatchers.Default) { foreignRoot() } ?: return null
        val (nodes, priv) = withContext(Dispatchers.Default) { readPilotNodes(root) }
        return ScreenLook(root.packageName?.toString(), nodes, display.width(), display.height(), priv)
    }

    override suspend fun open(app: String): Boolean = runCatching {
        val intent = service.packageManager.getLaunchIntentForPackage(app) ?: return@runCatching false
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        service.startActivity(intent)
        true
    }.getOrDefault(false)

    override suspend fun fly(x: Int, y: Int, words: String) { overlay.flyTo(x.toFloat(), y.toFloat(), words) }

    override suspend fun tap(x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return gesture(GestureDescription.StrokeDescription(path, 0, TAP_MS))
    }

    override suspend fun back(): Boolean {
        gestureTimes += SystemClock.elapsedRealtime()
        return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    private suspend fun gesture(stroke: GestureDescription.StrokeDescription): Boolean {
        gestureTimes += SystemClock.elapsedRealtime()
        val done = CompletableDeferred<Boolean>()
        val sent = service.dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { done.complete(true) }
                override fun onCancelled(g: GestureDescription?) { done.complete(false) }
            },
            null,
        )
        return sent && (withTimeoutOrNull(GESTURE_TIMEOUT_MS) { done.await() } == true)
    }

    override fun stopRequested(): Boolean = overlay.stopped.also { if (it && stopSeenAt == 0L) stopSeenAt = SystemClock.elapsedRealtime() }
    override fun record(event: WitnessEvent): Long? = witness.append(event)
    override fun targetTag(label: String): String = WitnessChain.target(witness.salt(), "node", label)

    override fun progress(n: Int, total: Int, app: String, words: String) {
        overlay.say("step $n of $total \u00b7 ${appLabel(app)} \u00b7 $words")
    }

    /** Milliseconds from Stop to the executor noticing it, or null when Stop was not used. */
    fun stopMs(): Long? = if (overlay.stopped && stopSeenAt > 0) (stopSeenAt - overlay.stoppedAtMillis).coerceAtLeast(0) else null

    /** Gestures that went out later than [STOP_BUDGET_MS] after Stop was tapped. */
    fun lateGestures(): Int = if (!overlay.stopped) 0 else gestureTimes.count { it - overlay.stoppedAtMillis > STOP_BUDGET_MS }
}

/**
 * Runs an approved plan with Hex flying to each target and Stop always on screen. All safety rules live in core
 * ([PlanExecutor], [dev.lattice.edge.hexplan.ScreenVerifier], [dev.lattice.edge.screen.PilotRules]); this only wires them to the phone.
 */
internal suspend fun runPilotPlan(
    service: AccessibilityService,
    plan: HexPlan,
    approvedHash: String,
    themeMode: ThemeMode,
    appLabel: (String) -> String,
    foreignRoot: () -> AccessibilityNodeInfo?,
): PilotSummary = withContext(Dispatchers.Main) {
    val t0 = SystemClock.elapsedRealtime()
    val overlay = FormFillOverlay(service, themeMode, stopLabel = "Stop HexCore", windowTitle = "HexCore pilot")
    val host = AndroidPilotHost(service, overlay, foreignRoot, service.applicationContext.graph.pilotWitness, appLabel)
    overlay.show()
    var summary = PilotSummary(false, 0, plan.steps.size, "did not start", 0, null, 0, 0)
    try {
        val run = PlanExecutor(host).run(plan, approvedHash)
        summary = PilotSummary(
            run.status == RunStatus.DONE, run.stepsDone, plan.steps.size, run.reason?.words, run.dispatched,
            host.stopMs(), host.lateGestures(), SystemClock.elapsedRealtime() - t0,
        )
    } finally {
        overlay.hide()
        service.applicationContext.graph.debugLog.add(
            "pilot",
            detail = "plan steps=${summary.steps} done=${summary.stepsDone} finished=${summary.finished} dispatched=${summary.dispatched} " +
                "ms=${summary.totalMs}" + (summary.stopMs?.let { " stopMs=$it lateGestures=${summary.lateGestures}" } ?: "") +
                (summary.reason?.let { " reason=${it.take(60)}" } ?: ""),
        )
        val words = when {
            summary.finished -> "HexCore finished the plan (${summary.stepsDone} steps)."
            summary.reason == "Stopped." -> "Stopped after ${summary.stepsDone} of ${summary.steps} steps."
            else -> "HexCore stopped after ${summary.stepsDone} of ${summary.steps}: ${summary.reason}"
        }
        Toast.makeText(service, words, Toast.LENGTH_LONG).show()
    }
    summary
}

private const val TAP_MS = 60L
private const val GESTURE_TIMEOUT_MS = 1_000L
