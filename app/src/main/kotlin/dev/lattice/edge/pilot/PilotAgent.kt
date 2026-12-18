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
import dev.lattice.edge.screen.PilotChoice
import dev.lattice.edge.screen.PilotNode
import dev.lattice.edge.screen.PilotRules
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What one pilot tap did, for the toast and the debug log (counts, words and milliseconds only; never the
 * label that was tapped or any screen text).
 */
data class PilotOutcome(
    /** The gesture was handed to Android and finished. */
    val dispatched: Boolean,
    /** The screen's labels were different shortly after the tap, so something responded. */
    val changed: Boolean,
    val stopped: Boolean,
    /** Why nothing was tapped, in words, or null. */
    val reason: String?,
    /** From Stop being tapped to the pilot standing still, or null when Stop was not used. */
    val stopLatencyMs: Long?,
    val totalMs: Long,
)

/** Hex Pilot spike: tap the one thing on screen that has a given name, with Hex flying there first. Null from [ScreenGuard.pilot] when the service is off. */
interface PilotPort {
    /** Taps the node called [query] in the app behind the panel, which must still be [expectedHost]. Stops on Stop. */
    suspend fun tapNode(query: String, expectedHost: String?, themeMode: ThemeMode): PilotOutcome
}

/** The nodes of [root] that carry a name (text or description) and are on screen, with the flags the rules need. */
internal fun readPilotNodes(root: AccessibilityNodeInfo, maxMillis: Long = 250L, maxVisited: Int = 1_500): List<PilotNode> {
    val started = SystemClock.uptimeMillis()
    val out = ArrayList<PilotNode>()
    var visited = 0
    fun walk(n: AccessibilityNodeInfo?) {
        if (n == null || visited >= maxVisited || out.size >= MAX_PILOT_NODES || SystemClock.uptimeMillis() - started > maxMillis) return
        visited++
        if (n.isVisibleToUser) {
            val sensitive = Build.VERSION.SDK_INT >= 34 && n.isAccessibilityDataSensitive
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
    return out.filter { it.label.isNotEmpty() }
}

private const val MAX_PILOT_NODES = 400
private const val MAX_LABEL = 120

/** A cheap fingerprint of the labels on screen, to tell whether the tap changed anything. */
internal fun pilotFingerprint(nodes: List<PilotNode>): Int = nodes.map { it.label }.sorted().hashCode()

/**
 * One tap, step by step; each step is checked before the next:
 * 1. read the app in front (not ours) and choose the node by [PilotRules] (refuses unsafe or unclear targets);
 * 2. Hex flies to it with Stop in reach (the same overlay as form fill);
 * 3. read again: the target must still be in the same place (the screen did not move under Hex);
 * 4. tap with `dispatchGesture` (needs `canPerformGestures` on the service);
 * 5. read again after a moment and note whether the screen changed.
 * Stop is polled every [POLL_MS], so it ends the pilot well inside a second.
 */
internal suspend fun runPilotTap(
    service: AccessibilityService,
    query: String,
    expectedHost: String?,
    themeMode: ThemeMode,
    foreignRoot: () -> AccessibilityNodeInfo?,
): PilotOutcome = withContext(Dispatchers.Main) {
    val t0 = SystemClock.elapsedRealtime()
    val display = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    val overlay = FormFillOverlay(service, themeMode, stopLabel = "Stop HexCore", windowTitle = "HexCore pilot")
    var dispatched = false
    var changed = false
    var reason: String? = null
    var stoppedAt: Long? = null
    fun stopSeen() = overlay.stopped.also { if (it && stoppedAt == null) stoppedAt = SystemClock.elapsedRealtime() }
    fun finish(): PilotOutcome {
        val stopped = overlay.stopped
        val latency = if (stopped) stoppedAt?.let { it - overlay.stoppedAtMillis } else null
        return PilotOutcome(dispatched, changed, stopped, reason, latency?.coerceAtLeast(0), SystemClock.elapsedRealtime() - t0)
    }
    val witness = service.applicationContext.graph.pilotWitness
    var app = "-"
    var targetTag = "-"
    fun record(outcome: String, why: String): Long? =
        witness.append(WitnessEvent(System.currentTimeMillis(), app, "tap", 1, APPROVAL, outcome, why, targetTag))
    overlay.show()
    try {
        suspend fun look(): Pair<String?, List<PilotNode>>? {
            val root = withContext(Dispatchers.Default) { foreignRoot() } ?: return null
            val host = root.packageName?.toString()
            return host to withContext(Dispatchers.Default) { readPilotNodes(root) }
        }
        val first = look()
        if (first == null) { reason = "no app to tap in"; return@withContext finish() }
        val (host, nodes) = first
        app = host ?: "-"
        if (expectedHost != null && host != expectedHost) { reason = "the app changed"; return@withContext finish() }
        when (val c = PilotRules.choose(query, host, nodes, display.width(), display.height())) {
            is PilotChoice.Refused -> { reason = c.reason.words; record("refused", c.reason.name); return@withContext finish() }
            is PilotChoice.Target -> {
                targetTag = WitnessChain.target(witness.salt(), "node", c.node.label)
                overlay.flyTo(c.x.toFloat(), c.y.toFloat(), "Tapping")
                // Fly, polling Stop; the flight is about half a second.
                var waited = 0L
                while (waited < FLY_WAIT_MS) { if (stopSeen()) { record("stopped", "while flying"); return@withContext finish() }; delay(POLL_MS); waited += POLL_MS }
                // The screen must not have moved under Hex.
                val again = look()
                val check = again?.let { (h, n) -> if (h == host) PilotRules.choose(query, h, n, display.width(), display.height()) else null }
                if (check !is PilotChoice.Target || !PilotRules.stillThere(c, check)) { reason = "the screen moved"; record("refused", "screen moved"); return@withContext finish() }
                if (stopSeen()) { record("stopped", "before the tap"); return@withContext finish() }
                // Fail closed: the attempt is on the record before the tap is sent; if it cannot be written, nothing is tapped.
                if (record("attempted", "tap") == null) { reason = "the Witness log is full or unwritable"; return@withContext finish() }
                val before = pilotFingerprint(again.second)
                val path = Path().apply { moveTo(c.x.toFloat(), c.y.toFloat()) }
                val done = CompletableDeferred<Boolean>()
                val sent = service.dispatchGesture(
                    GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, TAP_MS)).build(),
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(g: GestureDescription?) { done.complete(true) }
                        override fun onCancelled(g: GestureDescription?) { done.complete(false) }
                    },
                    null,
                )
                dispatched = sent && (withTimeoutOrNull(GESTURE_TIMEOUT_MS) { done.await() } == true)
                if (!dispatched) reason = "Android did not take the tap"
                record(if (dispatched) "done" else "failed", if (dispatched) "dispatched" else "gesture not taken")
                // Did anything respond? Look again after the app has had a moment.
                var looked = 0L
                while (looked < SETTLE_MS) { if (stopSeen()) break; delay(POLL_MS); looked += POLL_MS }
                val after = look()
                changed = after != null && (after.first != host || pilotFingerprint(after.second) != before)
            }
        }
    } finally {
        val out = finish()
        overlay.hide()
        service.applicationContext.graph.debugLog.add(
            "pilot",
            detail = "tap dispatched=${out.dispatched} changed=${out.changed} stopped=${out.stopped} ms=${out.totalMs}" +
                (out.stopLatencyMs?.let { " stopMs=$it" } ?: "") + (out.reason?.let { " refused=${it.take(40)}" } ?: ""),
        )
        val words = when {
            out.reason != null -> "HexCore did not tap: ${out.reason}"
            out.stopped -> "Stopped."
            out.dispatched && out.changed -> "HexCore tapped it."
            out.dispatched -> "HexCore tapped it, but the screen did not change."
            else -> "HexCore could not tap."
        }
        Toast.makeText(service, words, Toast.LENGTH_LONG).show()
    }
    finish()
}

/** The approval a single-tap test runs under, until plans carry their own hash. */
private const val APPROVAL = "user-typed-name"
private const val FLY_WAIT_MS = 560L
private const val POLL_MS = 25L
private const val TAP_MS = 60L
private const val GESTURE_TIMEOUT_MS = 1_000L
private const val SETTLE_MS = 700L
