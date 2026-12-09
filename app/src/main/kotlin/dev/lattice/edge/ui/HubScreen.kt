package dev.lattice.edge.ui

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.tts.TtsProvider
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.Readout
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.AeroTileShape
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.aeroChrome
import dev.lattice.edge.ui.theme.aeroPressScale
import dev.lattice.edge.ui.theme.color
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.pressFeedback
import dev.lattice.edge.ui.theme.rememberSpin
import kotlinx.coroutines.flow.map
import java.text.DateFormat
import java.util.Date
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Hub: the central screen from the "Y2K Scene Hub" mock-up (Chi, 2026-12-09). Six nodes orbit a core; each
 * node is one part of the app with a live count or state, and a tap opens it. Below: Signals (what the Router
 * and Status know) and Runtime (what Settings says). Every number on this screen comes from the app; nothing
 * is invented. Shape = route, mark = state, as everywhere else.
 */

/** Where a hub node leads. */
enum class HubTarget { CHAT, PROMPTS, MEMORY, STATUS, SETTINGS, KEYBOARD }

/** One orbiting node: title, a short value, and the route shape / state mark for it (null = no shape). */
data class HubNode(
    val target: HubTarget,
    val title: String,
    val value: String,
    val route: SignalRoute? = null,
    val signal: SignalKind? = null,
    val busy: Boolean = false,
) {
    val spoken: String get() = buildString {
        append(title); append(", "); append(value)
        when (route) {
            SignalRoute.LOCAL -> append(", on-device")
            SignalRoute.REMOTE -> append(", cloud")
            SignalRoute.IDLE -> append(", idle")
            null -> Unit
        }
        when (signal) {
            SignalKind.CAUTION -> append(", caution")
            SignalKind.FAULT -> append(", fault")
            else -> Unit
        }
    }
}

/** Everything the Hub shows. Nulls mean "not read yet". */
data class HubUi(
    val sessions: Int? = null,
    val prompts: Int? = null,
    val memories: Int? = null,
    /** Engine availability as probed by Status; empty while probing. */
    val engines: Map<EngineId, Boolean> = emptyMap(),
    val privateMode: Boolean = false,
    val routeMode: RouteMode = RouteMode.AUTO,
    val keyboardEnabled: Boolean? = null,
    val decision: RouteDecision? = null,
    /** True when the last reply fell back from its first engine (a `fallback` debug event after the decision). */
    val fellBack: Boolean = false,
    /** True when the last reply failed (an `error` debug event after the decision). */
    val failed: Boolean = false,
    val online: Boolean = false,
    val litertlmFile: String? = null,
    val ttsProvider: TtsProvider = TtsProvider.SYSTEM,
    val ttsEngine: String? = null,
    val memoryInChat: Boolean = true,
    val companionName: String = "",
)

/** Whole-message cap for refine runs and the on-device context budget (decision #94). */
internal const val HUB_WINDOW_CHARS = 4_000

/** The core's second line: where work goes by default. */
internal fun hubRouteWord(routeMode: RouteMode, privateMode: Boolean): String = when {
    privateMode -> "Private, on-device only"
    routeMode == RouteMode.REMOTE -> "Cloud first"
    routeMode == RouteMode.LOCAL -> "On-device only"
    else -> "On-device first"
}

/** Route shape for the core line: the dot while on-device is the default, the ring when the cloud is. */
internal fun hubRouteShape(routeMode: RouteMode, privateMode: Boolean): SignalRoute =
    if (!privateMode && routeMode == RouteMode.REMOTE) SignalRoute.REMOTE else SignalRoute.LOCAL

/** Did a `fallback` or `error` event land after the last decision? */
internal fun hubOutcome(decision: RouteDecision?, events: List<DebugEvent>): Pair<Boolean, Boolean> {
    if (decision == null) return false to false
    val after = events.filter { it.atMillis >= decision.atMillis }
    val fellBack = after.any { it.kind == "fallback" }
    val failed = after.any { it.kind == "error" }
    return fellBack to failed
}

/** The engine that answered last: the one after a fallback, else the first in the decision's order. */
internal fun hubAnsweringEngine(decision: RouteDecision?, fellBack: Boolean): EngineId? {
    val order = decision?.order ?: return null
    return if (fellBack) order.getOrNull(1) ?: order.firstOrNull() else order.firstOrNull()
}

private fun count(n: Int?, one: String, many: String): String = when (n) {
    null -> "Reading"
    1 -> "1 $one"
    else -> "${"%,d".format(n)} $many"
}

/** The six nodes, in clockwise order from the top. Counts have no shape; only routed things do. */
internal fun hubNodes(ui: HubUi): List<HubNode> {
    val engine = hubAnsweringEngine(ui.decision, ui.fellBack)
    val chatRoute = if (ui.decision == null) null else if (ui.failed && engine == null) null else routeOf(engine)
    val chatSignal = when {
        ui.failed -> SignalKind.FAULT
        ui.fellBack -> SignalKind.CAUTION
        else -> null
    }
    val known = ui.engines.size
    val ready = ui.engines.count { it.value }
    val localReady = ui.engines.any { it.key.local && it.value }
    val remoteReady = ui.engines.any { !it.key.local && it.value }
    return listOf(
        HubNode(HubTarget.CHAT, "Chat", count(ui.sessions, "session", "sessions"), chatRoute, chatSignal),
        HubNode(HubTarget.PROMPTS, "Prompts", count(ui.prompts, "saved", "saved")),
        HubNode(HubTarget.MEMORY, "Memory", count(ui.memories, "entry", "entries")),
        HubNode(
            HubTarget.STATUS, "Status",
            when {
                known == 0 -> "Probing"
                else -> "$ready of $known ready"
            },
            route = when {
                known == 0 -> SignalRoute.IDLE
                localReady -> SignalRoute.LOCAL
                remoteReady -> SignalRoute.REMOTE
                else -> SignalRoute.IDLE
            },
            signal = if (known > 0 && ready == 0) SignalKind.FAULT else null,
            busy = known == 0,
        ),
        HubNode(HubTarget.SETTINGS, "Settings", if (ui.privateMode) "Private on" else "Private off"),
        HubNode(
            HubTarget.KEYBOARD, "Keyboard",
            when (ui.keyboardEnabled) {
                null -> "Checking"
                true -> "Enabled"
                false -> "Not enabled"
            },
            route = if (ui.keyboardEnabled == true) SignalRoute.LOCAL else SignalRoute.IDLE,
        ),
    )
}

/** Is the Lattice Edge keyboard in the system's enabled input methods? */
internal fun keyboardEnabled(ctx: Context): Boolean {
    val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
    return runCatching { imm.enabledInputMethodList.any { it.packageName == ctx.packageName } }.getOrDefault(false)
}

@Composable
fun HubScreen(graph: AppGraph, onOpen: (HubTarget) -> Unit) {
    val ctx = LocalContext.current
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    val decision by graph.router.lastDecision.collectAsStateWithLifecycle()
    val debugEvents by graph.debugLog.events.collectAsStateWithLifecycle()
    val gemmaState by graph.gemma.state.collectAsStateWithLifecycle()
    val ttsEngine by graph.speech.system.active.collectAsStateWithLifecycle()
    val sessions by remember { graph.db.sessionDao().observeSummaries().map { it.size } }.collectAsStateWithLifecycle(initialValue = null)
    val prompts by remember { graph.imeDb.dao().searchPrompts("").map { it.size } }.collectAsStateWithLifecycle(initialValue = null)
    val memories by remember { graph.memoryStore.observeActive().map { it.size } }.collectAsStateWithLifecycle(initialValue = null)
    var engines by remember { mutableStateOf<Map<EngineId, Boolean>>(emptyMap()) }
    var litertlmFile by remember { mutableStateOf<String?>(null) }
    var keyboard by remember { mutableStateOf<Boolean?>(null) }
    var online by remember { mutableStateOf(graph.network.isOnline()) }

    // One probe per visit, and again when the model file or the Gemma state changes (#113).
    LaunchedEffect(gemmaState, settings?.litertlmModelPath) {
        val f = graph.activeLitertlmFile()
        litertlmFile = if (f.isFile) f.name else null
        online = graph.network.isOnline()
        keyboard = keyboardEnabled(ctx)
        engines = mapOf(
            EngineId.NANO to graph.nano.available(),
            EngineId.GEMMA to graph.gemma.available(),
            EngineId.GGUF to graph.gguf.available(),
            EngineId.OWUI to (online && graph.owui.available()),
        )
    }

    val (fellBack, failed) = hubOutcome(decision, debugEvents)
    val s = settings
    HubContent(
        HubUi(
            sessions = sessions,
            prompts = prompts,
            memories = memories,
            engines = engines,
            privateMode = s?.privateMode ?: false,
            routeMode = s?.routeMode ?: RouteMode.AUTO,
            keyboardEnabled = keyboard,
            decision = decision,
            fellBack = fellBack,
            failed = failed,
            online = online,
            litertlmFile = litertlmFile,
            ttsProvider = s?.ttsProvider ?: TtsProvider.SYSTEM,
            ttsEngine = ttsEngine?.label,
            memoryInChat = s?.memoryInChat ?: true,
            companionName = s?.companionName ?: "",
        ),
        onOpen = onOpen,
    )
}

@Composable
fun HubContent(ui: HubUi, onOpen: (HubTarget) -> Unit, timeOf: (Long) -> String = rememberTimeFormat()) {
    val cs = MaterialTheme.colorScheme
    val nodes = hubNodes(ui)
    val engine = hubAnsweringEngine(ui.decision, ui.fellBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        ScreenHeader("Hub", "Everything in one place. Tap a node to open it.") {
            val word = hubRouteWord(ui.routeMode, ui.privateMode)
            Row(
                Modifier
                    .clip(MaterialTheme.shapes.small)
                    .then(if (isAero()) Modifier.aeroChrome(dev.lattice.edge.ui.theme.AeroChipShape) else Modifier)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .clearAndSetSemantics { contentDescription = "Default route: $word" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Led(signal = null, route = hubRouteShape(ui.routeMode, ui.privateMode), size = 8.dp)
                Spacer(Modifier.width(6.dp))
                Text(word, style = CodeStyle, color = cs.onSurface, maxLines = 1)
            }
        }

        HubStage(
            nodes = nodes,
            core = {
                HubCore(
                    name = "Lattice Edge",
                    routeWord = hubRouteWord(ui.routeMode, ui.privateMode),
                    route = hubRouteShape(ui.routeMode, ui.privateMode),
                    model = ui.litertlmFile?.removeSuffix(".litertlm") ?: "No model file",
                )
            },
            onOpen = onOpen,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )

        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                PanelTitle("Signals", "from Router and Status")
                Spacer(Modifier.height(InstrumentSpacing.sm))
                val d = ui.decision
                SignalReadout(
                    "Last route",
                    when {
                        d == null -> "No reply yet"
                        ui.failed && engine == null -> "No engine answered · ${timeOf(d.atMillis)}"
                        ui.fellBack -> "${engine?.short ?: "?"} after ${d.order.firstOrNull()?.short ?: "?"} failed · ${timeOf(d.atMillis)}"
                        else -> "${engine?.short ?: "?"} · ${timeOf(d.atMillis)}"
                    },
                    route = if (d == null) SignalRoute.IDLE else if (ui.failed && engine == null) null else routeOf(engine),
                    signal = when {
                        d == null -> null
                        ui.failed -> SignalKind.FAULT
                        ui.fellBack -> SignalKind.CAUTION
                        else -> null
                    },
                )
                val ready = ui.engines.filter { it.value }.keys.map { it.short }
                val off = ui.engines.filter { !it.value }.keys.map { it.short }
                Readout(
                    "Engines",
                    when {
                        ui.engines.isEmpty() -> "Probing"
                        ready.isEmpty() -> "None ready"
                        off.isEmpty() -> "${ready.joinToString(", ")} ready"
                        else -> "${ready.joinToString(", ")} ready · ${off.joinToString(", ")} off"
                    },
                )
                SignalReadout(
                    "Network",
                    when {
                        ui.privateMode -> "Private mode, no cloud"
                        !ui.online -> "Offline"
                        else -> "Online · cloud by app rule"
                    },
                    route = if (ui.online && !ui.privateMode) SignalRoute.REMOTE else SignalRoute.IDLE,
                    signal = null,
                )
                SignalReadout(
                    "Voice",
                    when (ui.ttsProvider) {
                        TtsProvider.CHATTERBOX -> "Chatterbox"
                        TtsProvider.SYSTEM -> ui.ttsEngine?.let { "On-device · $it" } ?: "On-device"
                    },
                    route = if (ui.ttsProvider.remote) SignalRoute.REMOTE else SignalRoute.LOCAL,
                    signal = null,
                )
            }

            Panel {
                PanelTitle("Runtime", "from Settings")
                Spacer(Modifier.height(InstrumentSpacing.sm))
                Readout(
                    "Engine",
                    when (ui.routeMode) {
                        RouteMode.AUTO -> "Auto · on-device first"
                        RouteMode.LOCAL -> "On-device only"
                        RouteMode.REMOTE -> "Open WebUI first"
                    },
                )
                Readout("Model", ui.litertlmFile ?: "No .litertlm file")
                Readout("Window", "%,d chars".format(HUB_WINDOW_CHARS))
                Readout("Memories in chat", if (ui.memoryInChat) "On" else "Off")
                if (ui.companionName.isNotBlank()) Readout("Companion", ui.companionName)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Open chat", { onOpen(HubTarget.CHAT) }, Modifier.weight(1f), filled = true)
                PillButton("Settings", { onOpen(HubTarget.SETTINGS) }, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun rememberTimeFormat(): (Long) -> String {
    val f = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    return { at -> f.format(Date(at)) }
}

@Composable
private fun PanelTitle(title: String, meta: String) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = if (isAero()) AeroPalette.aqua else cs.onSurface, modifier = Modifier.weight(1f))
        Text(meta, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A Readout with the route shape and state mark before the value. */
@Composable
private fun SignalReadout(label: String, value: String, route: SignalRoute?, signal: SignalKind?) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clearAndSetSemantics { contentDescription = "$label $value" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, softWrap = false)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Led(signal = signal, route = route, size = 9.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                value, style = CodeStyle, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
            )
        }
    }
}

/**
 * The orbital stage. A custom Layout: the six [nodes] are measured first, then placed on a circle whose
 * radius leaves every node inside the square, starting at the top and going clockwise; [core] sits in the
 * middle. Rings and spokes are drawn behind: a dashed outer ring that turns once in 56 s, a solid inner ring
 * the other way in 36 s, both still under reduced motion. Spokes are hairlines from the centre to each node.
 */
@Composable
fun HubStage(nodes: List<HubNode>, core: @Composable () -> Unit, onOpen: (HubTarget) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val reduced = rememberReducedMotion()
    val outerSpin = rememberSpin(enabled = !reduced, periodMs = 56_000, label = "ringOuter")
    val innerSpin = rememberSpin(enabled = !reduced, periodMs = 36_000, reverse = true, label = "ringInner")
    val count = nodes.size
    val outerColor = if (aero) AeroPalette.aqua.copy(alpha = 0.32f) else cs.outline.copy(alpha = 0.6f)
    val innerColor = if (aero) AeroPalette.violet.copy(alpha = 0.28f) else cs.outlineVariant
    val spokeColor = cs.outlineVariant
    val glow = if (aero) AeroPalette.aqua.copy(alpha = 0.12f) else Color.Transparent

    Layout(
        content = {
            Box(Modifier.layoutIdOf("core")) { core() }
            nodes.forEach { n -> HubNodeTile(n, onOpen, Modifier.layoutIdOf(n.target.name)) }
        },
        modifier = modifier
            .aspectRatio(1f)
            .drawWithCache {
                val cx = size.width / 2f
                val cy = size.height / 2f
                // The ring radius is recomputed in the Layout below and passed in through the lambda, so here
                // we draw at fixed fractions of the stage and let the Layout keep the nodes on the outer ring.
                val rOuter = size.minDimension * RING_OUTER
                val rInner = size.minDimension * RING_INNER
                val rCore = size.minDimension * RING_CORE
                val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                val stroke = Stroke(1.5.dp.toPx(), pathEffect = dash)
                val thin = Stroke(1.5.dp.toPx())
                val hair = Stroke(1.dp.toPx())
                val one = 1.dp.toPx()
                val wash = Brush.radialGradient(listOf(glow, Color.Transparent), center = Offset(cx, cy), radius = rOuter * 1.2f)
                onDrawBehind {
                    drawRect(wash)
                    for (i in 0 until count) {
                        val a = Math.toRadians(-90.0 + 360.0 * i / count)
                        drawLine(spokeColor, Offset(cx, cy), Offset(cx + rOuter * cos(a).toFloat(), cy + rOuter * sin(a).toFloat()), one)
                    }
                    rotate(outerSpin?.value ?: 0f, Offset(cx, cy)) { drawCircle(outerColor, rOuter, Offset(cx, cy), style = stroke) }
                    rotate(innerSpin?.value ?: 0f, Offset(cx, cy)) { drawCircle(innerColor, rInner, Offset(cx, cy), style = thin) }
                    drawCircle(cs.outlineVariant, rCore, Offset(cx, cy), style = hair)
                }
            },
    ) { measurables, constraints ->
        val side = minOf(constraints.maxWidth, if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.maxWidth)
        val loose = Constraints(maxWidth = side, maxHeight = side)
        val nodePlaceables = nodes.map { n -> measurables.first { it.layoutId == n.target.name }.measure(loose) }
        val corePlaceable = measurables.first { it.layoutId == "core" }.measure(loose)
        val cx = side / 2
        val cy = side / 2
        val r = (side * RING_OUTER).roundToInt()
        layout(side, side) {
            corePlaceable.place(cx - corePlaceable.width / 2, cy - corePlaceable.height / 2)
            nodePlaceables.forEachIndexed { i, p ->
                val a = Math.toRadians(-90.0 + 360.0 * i / count)
                val nx = cx + (r * cos(a)).roundToInt()
                val ny = cy + (r * sin(a)).roundToInt()
                // Keep the whole tile inside the stage even when a count is wide.
                val x = (nx - p.width / 2).coerceIn(0, side - p.width)
                val y = (ny - p.height / 2).coerceIn(0, side - p.height)
                p.place(x, y)
            }
        }
    }
}

private const val RING_OUTER = 0.395f
private const val RING_INNER = 0.29f
private const val RING_CORE = 0.21f

private fun Modifier.layoutIdOf(id: String): Modifier = this.layoutId(id)

/** One orbit tile: title over value, with the route shape and state mark. 48dp minimum, press-scaled in Aero. */
@Composable
private fun HubNodeTile(node: HubNode, onOpen: (HubTarget) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val interaction = remember { MutableInteractionSource() }
    val shape = if (aero) AeroTileShape else MaterialTheme.shapes.small
    val valueInk = when (node.signal) {
        SignalKind.FAULT -> SignalKind.FAULT.color()
        SignalKind.CAUTION -> SignalKind.CAUTION.color()
        else -> when (node.route) {
            SignalRoute.LOCAL -> SignalKind.LOCAL.color()
            SignalRoute.REMOTE -> SignalKind.REMOTE.color()
            else -> cs.onSurfaceVariant
        }
    }
    Column(
        modifier
            .sizeIn(minWidth = 88.dp, minHeight = InstrumentSpacing.minTouchTarget, maxWidth = 132.dp)
            .aeroPressScale(interaction)
            .pressFeedback(interaction)
            .then(
                if (aero) Modifier.aeroChrome(shape) else Modifier.clip(shape).then(
                    Modifier.drawWithCache { onDrawBehind { drawRect(cs.surfaceContainerHigh) } },
                ).border(1.dp, cs.outlineVariant, shape),
            )
            .clickable(interaction, null, role = Role.Button, onClickLabel = "Open ${node.title}") { onOpen(node.target) }
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clearAndSetSemantics { contentDescription = node.spoken },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(node.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = cs.onSurface, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (node.route != null || node.signal != null) {
                Led(signal = node.signal, route = node.route, busy = node.busy, size = 8.dp)
                Spacer(Modifier.width(5.dp))
            }
            Text(node.value, style = CodeStyle, color = valueInk, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

/** The dark-glass sphere at the centre: name, default route with its shape, and the model file. */
@Composable
private fun HubCore(name: String, routeWord: String, route: SignalRoute, model: String) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    Column(
        Modifier
            .size(124.dp)
            .clip(CircleShape)
            .drawWithCache {
                val fill = if (aero) {
                    Brush.radialGradient(
                        0f to Color(0xFF243957), 0.6f to Color(0xFF131D2E), 1f to Color(0xFF0B111A),
                        center = Offset(size.width * 0.38f, size.height * 0.28f), radius = size.width * 0.9f,
                    )
                } else {
                    Brush.linearGradient(listOf(cs.surfaceContainerHigh, cs.surfaceContainer))
                }
                val ring = if (aero) AeroPalette.aqua.copy(alpha = 0.5f) else cs.outline
                val stroke = Stroke(1.5.dp.toPx())
                onDrawBehind {
                    drawCircle(fill)
                    if (aero) drawCircle(Color.White.copy(alpha = 0.15f), radius = size.minDimension / 2f - 3.dp.toPx(), style = Stroke(2.dp.toPx()))
                    drawCircle(ring, radius = size.minDimension / 2f - stroke.width / 2f, style = stroke)
                }
            }
            .padding(10.dp)
            .clearAndSetSemantics { contentDescription = "$name. $routeWord. Model $model" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(name, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1, textAlign = TextAlign.Center)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Led(signal = null, route = route, size = 8.dp)
            Spacer(Modifier.width(5.dp))
            Text(
                routeWord, style = MaterialTheme.typography.labelSmall,
                color = if (route == SignalRoute.REMOTE) SignalKind.REMOTE.color() else SignalKind.LOCAL.color(),
                maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(model, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}
