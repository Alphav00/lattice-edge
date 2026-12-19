package dev.lattice.edge.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import dev.lattice.edge.avatar.AvatarPose
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.screen.FieldBounds
import dev.lattice.edge.screen.FillStep
import dev.lattice.edge.screen.FormFill
import dev.lattice.edge.screen.FormField
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import dev.lattice.edge.ui.theme.palette
import dev.lattice.edge.ui.theme.rememberReducedMotion
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * The editable fields of the app in front, read once from the accessibility tree for one fill (HexCore acts).
 * [fields] carry no Android types (the rules in [FormFill] are JVM-tested); [nodes] are the live views behind
 * them, by [FormField.index], used only by [FormFillPort.fill] and dropped with this object.
 */
class FormCapture(
    val host: String?,
    val appLabel: String?,
    val fields: List<FormField>,
    internal val nodes: Map<Int, AccessibilityNodeInfo>,
)

/** What one fill did, for the toast and the debug log (counts only, never values). */
data class FillOutcome(val filled: Int, val skipped: Int, val stopped: Boolean, val reason: String?)

/** Form filling through the screen guard service; null from [ScreenGuard.formFill] when the service is off. */
interface FormFillPort {
    /** The fields of the app behind the HexCore panel; null when there is no such app or nothing editable. */
    fun formCapture(): FormCapture?

    /** Types each approved [steps] value into [capture]'s app while Hex flies to it; stops on Stop. */
    suspend fun fill(capture: FormCapture, steps: List<FillStep>, themeMode: ThemeMode): FillOutcome
}

/** Reading the fields: the editable, visible nodes of [root], labelled from the tree (see [FormFill.labelOf]). */
internal fun readFormFields(root: AccessibilityNodeInfo, maxMillis: Long = 250L, maxVisited: Int = 1_500): Pair<List<FormField>, Map<Int, AccessibilityNodeInfo>> {
    val started = SystemClock.uptimeMillis()
    val fields = ArrayList<FormField>()
    val nodes = HashMap<Int, AccessibilityNodeInfo>()
    var textAbove: String? = null
    var visited = 0
    fun walk(n: AccessibilityNodeInfo?) {
        if (n == null || visited >= maxVisited || fields.size >= FormFill.MAX_FIELDS * 2 ||
            SystemClock.uptimeMillis() - started > maxMillis
        ) return
        visited++
        if (n.isVisibleToUser) {
            if (n.isEditable) {
                val sensitive = Build.VERSION.SDK_INT >= 34 && n.isAccessibilityDataSensitive
                val hidden = n.isPassword || sensitive
                // A shown hint is not a value; a password field's text is never read.
                val current = if (hidden || n.isShowingHintText) "" else n.text?.toString().orEmpty()
                val label = FormFill.labelOf(
                    hint = n.hintText?.toString(),
                    labeledBy = runCatching { n.labeledBy?.text?.toString() }.getOrNull(),
                    description = n.contentDescription?.toString(),
                    textAbove = textAbove,
                    viewId = n.viewIdResourceName,
                )
                textAbove = null
                val r = Rect().also { n.getBoundsInScreen(it) }
                val index = fields.size + 1
                fields += FormField(
                    index = index, label = label, inputType = n.inputType, password = n.isPassword, sensitive = sensitive,
                    // A password field that holds text counts as filled, so it is reported as such, never touched.
                    current = if (hidden && !n.text.isNullOrEmpty() && !n.isShowingHintText) "•" else current,
                    bounds = FieldBounds(r.left, r.top, r.right, r.bottom),
                )
                nodes[index] = n
                return
            }
            val t = (n.text ?: n.contentDescription)?.toString()?.replace(Regex("\\s+"), " ")?.trim()
            if (!t.isNullOrEmpty() && t.length <= FormFill.MAX_LABEL_CHARS) textAbove = t
        }
        for (i in 0 until n.childCount) walk(n.getChild(i))
    }
    walk(root)
    return fields to nodes
}

/**
 * Types [steps] into [capture]'s app. Each field is checked again right before it is touched: it must still be
 * in the same app, editable, not a password or sensitive field, and empty. Text goes in by ACTION_SET_TEXT in a
 * few growing parts ([FormFill.typed]) so Hex is seen typing; the last part is the whole value.
 */
internal suspend fun runFill(
    service: AccessibilityService,
    capture: FormCapture,
    steps: List<FillStep>,
    themeMode: ThemeMode,
): FillOutcome = withContext(Dispatchers.Main) {
    val overlay = FormFillOverlay(service, themeMode)
    var filled = 0
    var reason: String? = null
    try {
        // Inside the try (hardening H6): if the second window cannot be added, finally still removes the
        // full-screen stage, which would otherwise stay over every app with nothing left to remove it.
        overlay.show()
        delay(START_MS)
        for ((i, step) in steps.withIndex()) {
            if (overlay.stopped) break
            val node = capture.nodes[step.field.index]
            if (node == null || !node.refresh()) continue
            if (capture.host != null && node.packageName?.toString() != capture.host) { reason = "the app changed"; break }
            val sensitive = Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive
            val nowFilled = !node.isShowingHintText && !node.text.isNullOrEmpty()
            if (!node.isEditable || node.isPassword || sensitive || nowFilled) continue
            val r = Rect().also { node.getBoundsInScreen(it) }
            overlay.flyTo(r.exactCenterX(), r.exactCenterY(), "${i + 1} of ${steps.size}: ${step.field.label.ifEmpty { "field" }}")
            delay(FLY_MS)
            if (overlay.stopped) break
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val parts = minOf(TYPE_PARTS, step.value.length).coerceAtLeast(1)
            var ok = true
            for (p in 1..parts) {
                if (overlay.stopped) break
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, FormFill.typed(step.value, p, parts))
                }
                ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (!ok) break
                delay(TYPE_STEP_MS)
            }
            if (ok && !overlay.stopped) filled++
            delay(STEP_PAUSE_MS)
        }
    } finally {
        val stopped = overlay.stopped
        overlay.hide()
        val words = when {
            reason != null -> "HexCore stopped: $reason. Filled $filled of ${steps.size}."
            stopped -> "Stopped. HexCore filled $filled of ${steps.size} fields."
            else -> "HexCore filled $filled of ${steps.size} fields. Check them before you send."
        }
        Toast.makeText(service, words, Toast.LENGTH_LONG).show()
    }
    FillOutcome(filled, steps.size - filled, overlay.stopped, reason)
}

private const val START_MS = 350L
private const val FLY_MS = 520L
private const val TYPE_PARTS = 6
private const val TYPE_STEP_MS = 45L
private const val STEP_PAUSE_MS = 180L

/**
 * What the user sees while HexCore fills: Hex flying from field to field with a short trail, a caption of the
 * field it is on, and a Stop button. Two accessibility overlay windows (no extra permission): a full-screen one
 * that ignores touches, and a small touchable one for Stop.
 */
internal class FormFillOverlay(
    private val service: AccessibilityService,
    private val themeMode: ThemeMode,
    private val stopLabel: String = "Stop filling",
    private val windowTitle: String = "HexCore filling",
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val owner = OverlayLifecycleOwner()
    private var stage: View? = null
    private var stop: View? = null
    private val stopFlag = AtomicBoolean(false)
    private var target by mutableStateOf<Offset?>(null)
    private var caption by mutableStateOf("Getting ready")

    val stopped: Boolean get() = stopFlag.get()

    /** When Stop was tapped (uptime milliseconds), for the pilot's stop-latency log; 0 until then. */
    @Volatile var stoppedAtMillis: Long = 0L
        private set

    fun show() {
        owner.resume()
        stage = ComposeView(service).also { v ->
            owner.attachTo(v)
            v.setContent { LatticeEdgeTheme(themeMode) { Stage(target, caption) } }
            wm.addView(v, params(full = true))
        }
        stop = ComposeView(service).also { v ->
            owner.attachTo(v)
            v.setContent {
                LatticeEdgeTheme(themeMode) {
                    PillButton(stopLabel, onClick = { stoppedAtMillis = SystemClock.elapsedRealtime(); stopFlag.set(true); caption = "Stopping" }, filled = true)
                }
            }
            wm.addView(v, params(full = false))
        }
    }

    /** Changes the caption without moving Hex (the pilot's "step 3 of 7" strip). */
    fun say(label: String) { caption = label }

    fun flyTo(x: Float, y: Float, label: String) {
        target = Offset(x, y)
        caption = label
    }

    fun hide() {
        listOfNotNull(stage, stop).forEach { runCatching { wm.removeView(it) } }
        stage = null
        stop = null
        owner.destroy()
    }

    private fun params(full: Boolean) = WindowManager.LayoutParams(
        if (full) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
        if (full) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            (if (full) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS else 0),
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = if (full) Gravity.TOP or Gravity.START else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        if (!full) y = (STOP_LIFT_DP * service.resources.displayMetrics.density).roundToInt()
        title = if (full) windowTitle else "$windowTitle stop"
    }

    private companion object {
        /** How far above the bottom edge Stop sits, clear of the gesture bar. */
        const val STOP_LIFT_DP = 96
    }
}

/** Hex, its trail and the caption, drawn over the other app. [target] is in screen pixels. */
@Composable
private fun Stage(target: Offset?, caption: String) {
    val reduced = rememberReducedMotion()
    val density = LocalDensity.current
    val half = with(density) { HEX_FLY.toPx() } / 2f
    var origin by remember { mutableStateOf(Offset.Zero) }
    val pos = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val trail = remember { mutableStateListOf<Offset>() }
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(target) {
        val t = target ?: return@LaunchedEffect
        if (!started || reduced) { pos.snapTo(t); started = true; return@LaunchedEffect }
        pos.animateTo(t, tween(FLY_MS.toInt() - 40, easing = FastOutSlowInEasing)) {
            trail.add(value)
            while (trail.size > TRAIL_POINTS) trail.removeAt(0)
        }
    }
    val lead = InstrumentMood.LOCAL_FLOW.palette().lead
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionOnScreen() }) {
        if (!started) return@Box
        Canvas(Modifier.fillMaxSize()) {
            trail.forEachIndexed { i, p ->
                val a = (i + 1f) / trail.size
                drawCircle(lead.copy(alpha = 0.35f * a), radius = half * 0.35f * a, center = p - origin)
            }
        }
        val at = pos.value - origin
        Column(Modifier.offset { IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt()) }) {
            TesseractHexCoreAvatar(name = "HexCore", pose = AvatarPose.GENERATING, mood = InstrumentMood.LOCAL_FLOW, size = HEX_FLY, showStatusDot = false)
            Text(
                caption, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)).padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xxs),
            )
        }
    }
}

private const val TRAIL_POINTS = 24

/** Hex's size while it flies over another app: 56dp, on the spacing grid. */
private val HEX_FLY = InstrumentSpacing.xxxl + InstrumentSpacing.lg
