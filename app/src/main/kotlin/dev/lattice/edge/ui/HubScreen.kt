package dev.lattice.edge.ui
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.DisposableEffect
import dev.lattice.edge.ui.theme.LocalHexAnchor
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import dev.lattice.edge.ui.components.FolderPanel
import dev.lattice.edge.ui.theme.ColdOccultChipShape
import dev.lattice.edge.ui.theme.ColdOccultLabelStyle
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.ColdOccultTileShape
import dev.lattice.edge.ui.theme.coldOccultChrome
import dev.lattice.edge.ui.theme.isColdOccult

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.ime.ScopeReader
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.tts.TtsProvider
import dev.lattice.edge.tts.TtsRouting
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.Readout
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.AeroChipShape
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.AeroTileShape
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.HellscapeChipShape
import dev.lattice.edge.ui.theme.HellscapePalette
import dev.lattice.edge.ui.theme.HellscapeTileShape
import dev.lattice.edge.ui.theme.InstrumentMood
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.aeroChrome
import dev.lattice.edge.ui.theme.aeroPressScale
import dev.lattice.edge.ui.theme.color
import dev.lattice.edge.ui.theme.hellscapeChrome
import dev.lattice.edge.ui.theme.hellscapePressScale
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.isHellscape
import dev.lattice.edge.ui.theme.moodFor
import dev.lattice.edge.ui.theme.moodRing
import dev.lattice.edge.ui.theme.pressFeedback
import dev.lattice.edge.ui.theme.rememberSpin
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.map
import dev.lattice.edge.ui.theme.InstrumentSize

/*
 * Hub: the central screen from the "Y2K Scene Hub" mock-up (Chi, 2026-12-09). Six nodes orbit a core; each
 * node is one part of the app with a live count or state, and a tap opens it. Below: Signals (what the Router
 * and Status know) and Runtime (what Settings says). Every number on this screen comes from the app; nothing
 * is invented. Shape = route, mark = state, as everywhere else.
 */

/** Where a hub node leads. */
enum class HubTarget { CHAT, PROMPTS, MEMORY, STATUS, SETTINGS, KEYBOARD, KIT }

/** One orbiting node: title, a short value, and the route shape / state mark for it (null = no shape). */
data class HubNode(
    val target: HubTarget,
    val title: String,
    val value: String,
    val route: SignalRoute? = null,
    val signal: SignalKind? = null,
    val busy: Boolean = false,
    /** What a screen reader says for [value], when the tile shows a shorter form ("2/4" is read "2 of 4"). */
    val spokenValue: String = value,
) {
    val spoken: String get() = buildString {
        append(title); append(", "); append(spokenValue.replace('\n', ' '))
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
    /** Timings and live state for the Telemetry panel, read from the debug log. */
    val telemetry: HubTelemetry = HubTelemetry(),
    /** Val docked in the core and the Hub's ear (H1); null keeps the plain globe core (screenshots). */
    val voice: HubVoiceUi? = null,
    /** True while the activity log is shared to an MCP tool (Connections > Share activity log). */
    val sharingLog: Boolean = false,
)

/** Whole-message cap for refine runs and the on-device context budget (decision #94): the scope reader's whole-message cap. */
internal const val HUB_WINDOW_CHARS = ScopeReader.WHOLE_MAX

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

/**
 * Did the last chat turn fall back or fail? The debug log is shared with the keyboard's refine path, so
 * only this turn's events count: from the decision until the next `route` event after the turn's own
 * one, and only events for an engine in the decision's order (or a bare chat-turn error with no engine).
 */
internal fun hubOutcome(decision: RouteDecision?, events: List<DebugEvent>): Pair<Boolean, Boolean> {
    if (decision == null) return false to false
    val after = events.filter { it.atMillis >= decision.atMillis }.sortedBy { it.atMillis }
    val routes = after.filter { it.kind == "route" }
    val end = routes.getOrNull(1)?.atMillis ?: Long.MAX_VALUE
    val names = decision.order.map { it.name }.toSet()
    val turn = after.filter { it.atMillis < end && (it.engine == null || it.engine in names) }
    val fellBack = turn.any { it.kind == "fallback" }
    val failed = turn.any { it.kind == "error" }
    return fellBack to failed
}

/** The engine that answered last: the one after a fallback, else the first in the decision's order. */
internal fun hubAnsweringEngine(decision: RouteDecision?, fellBack: Boolean): EngineId? {
    val order = decision?.order ?: return null
    return if (fellBack) order.getOrNull(1) ?: order.firstOrNull() else order.firstOrNull()
}

internal fun hubNumber(n: Int): String = NumberFormat.getIntegerInstance().format(n)

private fun count(n: Int?, one: String, many: String): String = when (n) {
    null -> "Reading"
    1 -> "1 $one"
    else -> "${hubNumber(n)} $many"
}

/** The six nodes, in clockwise order from the top. Counts have no shape; only routed things do. */
internal fun hubNodes(ui: HubUi): List<HubNode> {
    val engine = hubAnsweringEngine(ui.decision, ui.fellBack)
    // The shape is the last reply's route, so the word beside it names that reply's engine, not the count alone.
    val chatRoute = if (engine == null) null else routeOf(engine)
    // Count and engine on their own lines, so a narrow tile never breaks after a dangling separator.
    val chatValue = count(ui.sessions, "session", "sessions") + (engine?.let { "\n${it.short}" } ?: "")
    val chatSignal = when {
        ui.failed -> SignalKind.FAULT
        ui.fellBack -> SignalKind.CAUTION
        else -> null
    }
    val known = ui.engines.size
    val ready = ui.engines.count { it.value }
    val localReady = ui.engines.any { it.key.local && it.value }
    val remoteReady = ui.engines.any { !it.key.local && it.value }
    // AUD-003: name every engine that is down, so the Hub says what is not ready, in engine order with short
    // names. The tile shows only "2/4 ready" on one line, so every node keeps the same two-line grid (Chi 21:3xZ);
    // the spoken text says "2 of 4 ready, GGUF, OWUI off" and the Status screen, one tap away, lists each engine.
    val offNames = ui.engines.filterValues { !it }.keys.sortedBy { it.ordinal }.joinToString(", ") { it.short }
    val offLine = if (ready in 1 until known) "$offNames off" else null
    return listOf(
        HubNode(HubTarget.CHAT, "Chat", chatValue, chatRoute, chatSignal),
        HubNode(HubTarget.PROMPTS, "Prompts", count(ui.prompts, "saved", "saved")),
        HubNode(HubTarget.MEMORY, "Memory", count(ui.memories, "entry", "entries")),
        HubNode(
            HubTarget.STATUS, "Status",
            if (known == 0) "Probing" else "$ready/$known ready",
            route = when {
                known == 0 -> SignalRoute.IDLE
                localReady -> SignalRoute.LOCAL
                remoteReady -> SignalRoute.REMOTE
                else -> SignalRoute.IDLE
            },
            signal = if (known > 0 && ready == 0) SignalKind.FAULT else null,
            busy = known == 0,
            spokenValue = if (known == 0) "Probing" else listOfNotNull("$ready of $known ready", offLine).joinToString(", "),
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
    // Which voices can speak (#125), from the neural voice's status: no file reads in composition.
    val ttsProviders by graph.speech.providers.collectAsStateWithLifecycle()
    val streamingReply by graph.chat.streaming.collectAsStateWithLifecycle()
    val sessions by remember { graph.db.sessionDao().observeSummaries().map { it.size } }.collectAsStateWithLifecycle(initialValue = null)
    val prompts by remember { graph.imeDb.dao().searchPrompts("").map { it.size } }.collectAsStateWithLifecycle(initialValue = null)
    val memories by remember { graph.memoryStore.observeActive().map { it.size } }.collectAsStateWithLifecycle(initialValue = null)
    var engines by remember { mutableStateOf<Map<EngineId, Boolean>>(emptyMap()) }
    var litertlmFile by remember { mutableStateOf<String?>(null) }
    var keyboard by remember { mutableStateOf<Boolean?>(null) }
    var online by remember { mutableStateOf(graph.network.isOnline()) }

    // Keyboard and network are re-read every time the screen comes back (enable the IME in system settings,
    // return): cheap calls, so on resume rather than on a timer.
    LifecycleResumeEffect(Unit) {
        online = graph.network.isOnline()
        keyboard = keyboardEnabled(ctx)
        onPauseOrDispose { }
    }
    // The engine probe runs once per visit, and again when the model file or the Gemma state changes (#113).
    LaunchedEffect(gemmaState, settings?.litertlmModelPath, settings?.owuiPaused) {
        val f = graph.activeLitertlmFile()
        litertlmFile = if (f.isFile) f.name else null
        val probed = mapOf(
            EngineId.NANO to graph.nano.available(),
            EngineId.GEMMA to graph.gemma.available(),
            EngineId.GGUF to graph.gguf.available(),
            EngineId.OWUI to (online && graph.owui.available()),
        )
        // A paused Open WebUI is off on purpose: the Hub counts only the engines that may answer.
        engines = if (settings?.owuiPaused == true) probed - EngineId.OWUI else probed
    }

    val (fellBack, failed) = hubOutcome(decision, debugEvents)
    val voice = rememberHubVoice(graph)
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
            // The voice that will speak for a reply that may leave the phone (#125 D3): Chatterbox only when it can, then neural, then system.
            ttsProvider = s?.let { TtsRouting.select(it.ttsProvider, it.privateMode, online, ttsProviders) } ?: TtsProvider.SYSTEM,
            ttsEngine = ttsEngine?.label,
            memoryInChat = s?.memoryInChat ?: true,
            companionName = s?.companionName ?: "",
            telemetry = hubTelemetry(decision, debugEvents, streaming = streamingReply != null),
            voice = voice,
            sharingLog = s?.debugShareOn == true,
        ),
        onOpen = onOpen,
    )
}

@Composable
fun HubContent(ui: HubUi, onOpen: (HubTarget) -> Unit, timeOf: (Long) -> String = rememberTimeFormat(), initialFolder: Int = 0) {
    val cs = MaterialTheme.colorScheme
    val nodes = hubNodes(ui)
    val engine = hubAnsweringEngine(ui.decision, ui.fellBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = InstrumentSpacing.xl)) {
        ScreenHeader("Hub", "Everything in one place. Tap a node to open it.") {
            if (ui.sharingLog) {
                Row(
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .background(cs.primaryContainer)
                        .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm)
                        .clearAndSetSemantics { contentDescription = "Sharing log" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Led(signal = null, route = SignalRoute.REMOTE, size = 8.dp)
                    Spacer(Modifier.width(InstrumentSpacing.sm))
                    Text("Sharing log", style = CodeStyle, color = cs.onPrimaryContainer, maxLines = 1)
                }
                Spacer(Modifier.width(InstrumentSpacing.sm))
            }
            val word = hubRouteWord(ui.routeMode, ui.privateMode)
            HubKitChip(onClick = { onOpen(HubTarget.KIT) })
            Row(
                Modifier
                    .clip(MaterialTheme.shapes.small)
                    .then(
                        when {
                            isColdOccult() -> Modifier.coldOccultChrome(ColdOccultChipShape, selected = false)
                            isAero() -> Modifier.aeroChrome(AeroChipShape)
                            isHellscape() -> Modifier.hellscapeChrome(HellscapeChipShape)
                            else -> Modifier
                        },
                    )
                    .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm)
                    .clearAndSetSemantics { contentDescription = "Default route: $word" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Led(signal = null, route = hubRouteShape(ui.routeMode, ui.privateMode), size = 8.dp)
                Spacer(Modifier.width(InstrumentSpacing.sm))
                Text(word, style = CodeStyle, color = cs.onSurface, maxLines = 1)
            }
        }

        HubStage(
            nodes = nodes,
            core = { coreSize ->
                val mood = moodFor(engine, streaming = ui.telemetry.streaming, fellBack = ui.fellBack, failed = ui.failed)
                val voice = ui.voice
                if (voice != null) DockedVal(diameter = coreSize, voice = voice, mood = mood) else HubCore(
                    diameter = coreSize,
                    name = "Lattice Edge",
                    routeWord = hubRouteWord(ui.routeMode, ui.privateMode),
                    route = hubRouteShape(ui.routeMode, ui.privateMode),
                    model = ui.litertlmFile?.removeSuffix(".litertlm") ?: "No model file",
                    mood = mood,
                    lastTurn = when {
                        ui.decision == null -> ""
                        ui.failed -> "Last reply failed"
                        ui.fellBack -> "Last reply fell back"
                        else -> ""
                    },
                )
            },
            onOpen = onOpen,
            modifier = Modifier.fillMaxWidth().padding(horizontal = InstrumentSpacing.lg),
        )
        ui.voice?.let { HubVoiceStrip(it, Modifier.padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.xs)) }

        Column(Modifier.padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.sm), verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md)) {
            // One folder card instead of three stacked panels: the tabs pick the view, so the page stays short.
            var folder by rememberSaveable { mutableIntStateOf(initialFolder) }
            FolderPanel(
                tabs = HUB_FOLDERS,
                selected = folder,
                onSelect = { folder = it },
                meta = when (folder) {
                    0 -> if (ui.telemetry.streaming) "live" else "idle"
                    1 -> "Router and Status"
                    else -> "from Settings"
                },
            ) {
                when (folder) {
                    0 -> TelemetryBody(ui, timeOf)
                    1 -> {
                        val d = ui.decision
                        SignalReadout(
                            "Last route",
                            when {
                                d == null -> "No reply yet"
                                ui.fellBack -> "${engine?.short ?: "?"} after ${d.order.firstOrNull()?.short ?: "?"} failed · ${timeOf(d.atMillis)}"
                                ui.failed -> "${engine?.short ?: "?"} failed · ${timeOf(d.atMillis)}"
                                else -> "${engine?.short ?: "?"} · ${timeOf(d.atMillis)}"
                            },
                            route = if (d == null) SignalRoute.IDLE else routeOf(engine),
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
                                TtsProvider.NEURAL -> "On-device · neural"
                                TtsProvider.SYSTEM -> ui.ttsEngine?.let { "On-device · $it" } ?: "On-device"
                            },
                            route = if (ui.ttsProvider.remote) SignalRoute.REMOTE else SignalRoute.LOCAL,
                            signal = null,
                        )
                    }
                    else -> {
                        Readout(
                            "Engine",
                            when (ui.routeMode) {
                                RouteMode.AUTO -> "Auto · on-device first"
                                RouteMode.LOCAL -> "On-device only"
                                RouteMode.REMOTE -> "Open WebUI first"
                            },
                        )
                        Readout("Model", ui.litertlmFile ?: "No .litertlm file")
                        Readout("Window", "${hubNumber(HUB_WINDOW_CHARS)} chars")
                        Readout("Memories in chat", if (ui.memoryInChat) "On" else "Off")
                        if (ui.companionName.isNotBlank()) Readout("Companion", ui.companionName)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                PillButton("Open chat", { onOpen(HubTarget.CHAT) }, Modifier.weight(1f), filled = true)
                PillButton("Settings", { onOpen(HubTarget.SETTINGS) }, Modifier.weight(1f))
            }
        }
    }
}

/** The Hub's folder card tabs, in order. */
val HUB_FOLDERS = listOf("Telemetry", "Signals", "Runtime")

@Composable
private fun rememberTimeFormat(): (Long) -> String {
    val f = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    return { at -> f.format(Date(at)) }
}

/** A Readout with the route shape and state mark before the value. */
@Composable
private fun SignalReadout(label: String, value: String, route: SignalRoute?, signal: SignalKind?) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs).clearAndSetSemantics { contentDescription = "$label $value" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, softWrap = false)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Led(signal = signal, route = route, size = 9.dp)
            Spacer(Modifier.width(InstrumentSpacing.sm))
            Text(
                value, style = CodeStyle, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
            )
        }
    }
}

/**
 * The orbital stage. BoxWithConstraints gives the square's side; the core is sized from it (never under
 * 124dp, and it grows with the text inside). The Layout measures the six tiles first and puts them on a
 * circle whose radius keeps every tile inside the square, starting at the top and going clockwise. The
 * measured radii feed the ring drawing, which sits in its own graphics layer so the 56 s / 36 s spins
 * invalidate only that layer. Rings stand still under reduced motion. Spokes are hairlines to each tile.
 */
@Composable
fun HubStage(nodes: List<HubNode>, core: @Composable (coreSize: Dp) -> Unit, onOpen: (HubTarget) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    val reduced = rememberReducedMotion()
    val outerSpin = rememberSpin(enabled = !reduced, periodMs = 56_000, label = "ringOuter")
    val innerSpin = rememberSpin(enabled = !reduced, periodMs = 36_000, reverse = true, label = "ringInner")
    val count = nodes.size
    val outerColor = when {
        cold -> ColdOccultPalette.remote.copy(alpha = 0.30f)
        aero -> AeroPalette.aqua.copy(alpha = 0.32f)
        hellscape -> HellscapePalette.ember.copy(alpha = 0.34f)
        else -> cs.outline.copy(alpha = 0.6f)
    }
    val innerColor = when {
        cold -> ColdOccultPalette.outline.copy(alpha = 0.35f)
        aero -> AeroPalette.violet.copy(alpha = 0.28f)
        hellscape -> HellscapePalette.sulfur.copy(alpha = 0.26f)
        else -> cs.outlineVariant
    }
    val spokeColor = when {
        cold -> ColdOccultPalette.hairline
        hellscape -> HellscapePalette.blood.copy(alpha = 0.28f)
        else -> cs.outlineVariant
    }
    val glow = when {
        cold -> Color.Transparent
        aero -> AeroPalette.aqua.copy(alpha = 0.12f)
        hellscape -> HellscapePalette.ember.copy(alpha = 0.14f)
        else -> Color.Transparent
    }
    // Written in the measure pass, read in the draw pass: the orbit radius and the core's radius in px.
    val ringRadius = remember { mutableFloatStateOf(0f) }
    val coreRadius = remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(modifier.aspectRatio(1f)) {
        val side = minOf(maxWidth, maxHeight)
        val coreSize = maxOf(124.dp, side * CORE_FRACTION)
        Layout(
            content = {
                Box(Modifier.layoutId("core")) { core(coreSize) }
                nodes.forEach { n -> HubNodeTile(n, onOpen, Modifier.layoutId(n.target.name), maxWidth = side * TILE_MAX_FRACTION) }
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer()
                .drawWithCache {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                    val dashed = Stroke(1.5.dp.toPx(), pathEffect = dash)
                    val thin = Stroke(1.5.dp.toPx())
                    val hair = Stroke(1.dp.toPx())
                    val one = 1.dp.toPx()
                    val wash = Brush.radialGradient(listOf(glow, Color.Transparent), center = Offset(cx, cy), radius = size.minDimension / 2f)
                    onDrawBehind {
                        val r = ringRadius.floatValue
                        val rc = coreRadius.floatValue
                        drawRect(wash)
                        for (i in 0 until count) {
                            val a = Math.toRadians(-90.0 + 360.0 * i / count)
                            drawLine(spokeColor, Offset(cx, cy), Offset(cx + r * cos(a).toFloat(), cy + r * sin(a).toFloat()), one)
                        }
                        rotate(outerSpin?.value ?: 0f, Offset(cx, cy)) { drawCircle(outerColor, r, Offset(cx, cy), style = dashed) }
                        rotate(innerSpin?.value ?: 0f, Offset(cx, cy)) { drawCircle(innerColor, (r + rc) / 2f, Offset(cx, cy), style = thin) }
                        drawCircle(cs.outlineVariant, rc + 4.dp.toPx(), Offset(cx, cy), style = hair)
                    }
                },
        ) { measurables, constraints ->
            val sidePx = minOf(constraints.maxWidth, if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.maxWidth)
            val loose = Constraints(maxWidth = sidePx, maxHeight = sidePx)
            val tiles = nodes.map { n -> measurables.first { it.layoutId == n.target.name }.measure(loose) }
            val cx = sidePx / 2
            val cy = sidePx / 2
            val half = sidePx / 2f
            // One orbit for every tile: the largest radius at which each tile, on its own angle, stays inside the
            // square (a tile at 30 degrees can sit further out than its width alone would allow).
            val r = tiles.mapIndexed { i, p ->
                val a = Math.toRadians(-90.0 + 360.0 * i / count)
                val c = abs(cos(a)).toFloat()
                val s = abs(sin(a)).toFloat()
                val byX = if (c < 1e-3f) Float.MAX_VALUE else (half - p.width / 2f) / c
                val byY = if (s < 1e-3f) Float.MAX_VALUE else (half - p.height / 2f) / s
                minOf(byX, byY)
            }.minOrNull()?.coerceAtLeast(0f) ?: 0f
            val centres = tiles.mapIndexed { i, p ->
                val a = Math.toRadians(-90.0 + 360.0 * i / count)
                val nx = (cx + (r * cos(a)).roundToInt() - p.width / 2).coerceIn(0, sidePx - p.width)
                val ny = (cy + (r * sin(a)).roundToInt() - p.height / 2).coerceIn(0, sidePx - p.height)
                IntOffset(nx, ny)
            }
            // The core never runs under a tile: its radius stops a gap short of the nearest tile edge (only small
            // screens and large font scales shrink it, down to a floor).
            val nearest = tiles.indices.minOfOrNull { i ->
                val p = tiles[i]
                val o = centres[i]
                val dx = maxOf(o.x - cx, 0, cx - (o.x + p.width)).toFloat()
                val dy = maxOf(o.y - cy, 0, cy - (o.y + p.height)).toFloat()
                sqrt(dx * dx + dy * dy)
            } ?: half
            val coreMax = (2f * (nearest - CORE_GAP.toPx())).roundToInt().coerceAtLeast(CORE_FLOOR.roundToPx()).coerceAtMost(sidePx)
            val corePlaceable = measurables.first { it.layoutId == "core" }.measure(Constraints(maxWidth = coreMax, maxHeight = coreMax))
            ringRadius.floatValue = maxOf(r, corePlaceable.width / 2f)
            coreRadius.floatValue = corePlaceable.width / 2f
            layout(sidePx, sidePx) {
                corePlaceable.place(cx - corePlaceable.width / 2, cy - corePlaceable.height / 2)
                tiles.forEachIndexed { i, p -> p.place(centres[i]) }
            }
        }
    }
}

/** Core diameter as a share of the stage side (the mock-up's 38cqw). */
private const val CORE_FRACTION = 0.38f

/** Widest a tile may be, as a share of the stage side. Room for a two-word value at the system font size; the core shrinks if a tile comes close (see coreMax). */
private const val TILE_MAX_FRACTION = 0.34f

/** Clear space between the core and the nearest tile, and the smallest the core may shrink to. */
private val CORE_GAP = 6.dp
private val CORE_FLOOR = 96.dp

/** One orbit tile: title over value, with the route shape and state mark. 48dp minimum, press-scaled in Aero. */
@Composable
private fun HubNodeTile(node: HubNode, onOpen: (HubTarget) -> Unit, modifier: Modifier = Modifier, maxWidth: Dp = 132.dp) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    val interaction = remember { MutableInteractionSource() }
    val shape = when {
        cold -> ColdOccultTileShape
        aero -> AeroTileShape
        hellscape -> HellscapeTileShape
        else -> MaterialTheme.shapes.small
    }
    val valueInk = when (node.signal) {
        SignalKind.FAULT -> SignalKind.FAULT.color()
        SignalKind.CAUTION -> SignalKind.CAUTION.color()
        else -> when (node.route) {
            SignalRoute.LOCAL -> SignalKind.LOCAL.color()
            SignalRoute.REMOTE -> SignalKind.REMOTE.color()
            // Aero: counts take the mock-up's violet; HellScape: sulfur; elsewhere neutral.
            null -> when {
                aero -> AeroPalette.violet
                hellscape -> HellscapePalette.sulfur
                else -> cs.onSurfaceVariant
            }
            else -> cs.onSurfaceVariant
        }
    }
    // Framed tiles carry their hue in the edge too (the mock-up's accent / positive / reserved borders).
    val edge = when {
        cold -> when {
            node.signal == SignalKind.FAULT -> ColdOccultPalette.fault
            node.signal == SignalKind.CAUTION -> ColdOccultPalette.caution
            node.route == SignalRoute.LOCAL -> ColdOccultPalette.local
            node.route == SignalRoute.REMOTE -> ColdOccultPalette.remote
            else -> ColdOccultPalette.outline
        }
        node.signal == SignalKind.FAULT || node.signal == SignalKind.CAUTION -> valueInk.copy(alpha = 0.55f)
        node.route == SignalRoute.IDLE -> if (hellscape) HellscapePalette.borderMetal else AeroPalette.borderMetal
        else -> valueInk.copy(alpha = 0.45f)
    }
    Column(
        modifier
            .sizeIn(minWidth = 88.dp, minHeight = InstrumentSpacing.minTouchTarget, maxWidth = maxOf(maxWidth, 88.dp))
            .then(
                when {
                    aero -> Modifier.aeroPressScale(interaction)
                    hellscape -> Modifier.hellscapePressScale(interaction)
                    else -> Modifier
                },
            )
            .pressFeedback(interaction)
            .then(
                when {
                    cold -> Modifier.coldOccultChrome(shape, selected = false, edgeOverride = edge)
                    aero -> Modifier.aeroChrome(shape, border = edge)
                    hellscape -> Modifier.hellscapeChrome(shape, border = edge)
                    else -> Modifier.clip(shape).background(cs.surfaceContainerHigh).border(InstrumentSize.hairline, cs.outlineVariant, shape)
                },
            )
            .clickable(interaction, null, role = Role.Button, onClickLabel = "Open ${node.title}") { onOpen(node.target) }
            .padding(horizontal = InstrumentSpacing.sm, vertical = InstrumentSpacing.xs)
            .clearAndSetSemantics { contentDescription = node.spoken },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            if (cold) node.title.uppercase() else node.title,
            style = if (cold) ColdOccultLabelStyle.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold, color = cs.onSurface, maxLines = 1,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (node.route != null || node.signal != null) {
                // Tiles are a raised fill, where `outline` falls under 3:1: the idle ring takes on-surface-variant.
                Led(signal = node.signal, route = node.route, busy = node.busy, size = 8.dp, idleColor = cs.onSurfaceVariant)
                Spacer(Modifier.width(InstrumentSpacing.xs))
            }
            // At most two lines (Chat's "3 sessions · Gemma" may wrap once in a narrow tile); Status is one line.
            Text(node.value, style = CodeStyle, color = valueInk, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

/**
 * The dark-glass sphere at the centre: a turning wireframe globe, the name, and the default route with its
 * shape. The mood ring round its rim sweeps the colours of the last turn's state (calm, on-device flow, cloud
 * link, caution after a fall-back, fault after a failure; see [moodFor]); it stands still under reduced motion.
 * The ring is ambient colour: the Chat node carries the state's mark, and the core's spoken text names it.
 * The model file is spoken, and shown in the Runtime panel. Above 115% font scale the globe steps aside so the
 * words keep the room inside the circle.
 */
/** How much of the HellScape core's fill is left: almost clear, so the tesseract inside reads through it. */
private const val HEX_GLASS_ALPHA = 0.22f

@Composable
private fun HubCore(diameter: Dp, name: String, routeWord: String, route: SignalRoute, model: String, mood: InstrumentMood, lastTurn: String) {
    val cs = MaterialTheme.colorScheme
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    // HellScape: the core is Hex's see-through home. It reports where it is so the tesseract starts each
    // Hub visit inside it, and the core's own fill drops to a faint glass so Hex shows through.
    val anchor = LocalHexAnchor.current
    if (hellscape) {
        DisposableEffect(anchor) {
            anchor.arrive()
            onDispose { anchor.leave() }
        }
    }
    Column(
        Modifier
            // Never under the stage's share, and it grows with the text at large font scales (a circle that fits).
            .sizeIn(minWidth = diameter, minHeight = diameter)
            .then(
                if (hellscape) {
                    Modifier.onGloballyPositioned { c ->
                        val r = c.size.width / 2f
                        anchor.center = c.positionInRoot() + Offset(r, c.size.height / 2f)
                        anchor.radius = r
                    }
                } else {
                    Modifier
                },
            )
            .moodRing(mood, CircleShape, active = true, strokeWidth = 2.5.dp)
            .clip(CircleShape)
            .drawWithCache {
                val fill = when {
                    cold -> Brush.radialGradient(
                        0f to ColdOccultPalette.panel, 0.55f to ColdOccultPalette.panelBottom, 1f to ColdOccultPalette.void,
                        center = Offset(size.width * 0.38f, size.height * 0.28f), radius = size.width * 0.9f,
                    )
                    aero -> Brush.radialGradient(
                        0f to Color(0xFF243957), 0.6f to Color(0xFF131D2E), 1f to Color(0xFF0B111A),
                        center = Offset(size.width * 0.38f, size.height * 0.28f), radius = size.width * 0.9f,
                    )
                    hellscape -> Brush.radialGradient(
                        0f to HellscapePalette.coreTop, 0.6f to HellscapePalette.coreMid, 1f to HellscapePalette.scorch,
                        center = Offset(size.width * 0.38f, size.height * 0.28f), radius = size.width * 0.9f,
                    )
                    else -> Brush.linearGradient(listOf(cs.surfaceContainerHigh, cs.surfaceContainer))
                }
                val glass = Brush.radialGradient(
                    0f to if (cold) ColdOccultPalette.frost.copy(alpha = 0.07f)
                    else Color.White.copy(alpha = if (aero || hellscape) 0.14f else 0.06f),
                    1f to Color.Transparent,
                    center = Offset(size.width * 0.36f, size.height * 0.22f), radius = size.width * 0.32f,
                )
                onDrawBehind {
                    drawCircle(fill, alpha = if (hellscape) HEX_GLASS_ALPHA else 1f)
                    drawCircle(glass)
                    when {
                        cold -> {
                            // Glow is reserved for the active core (and the primary action).
                            drawCircle(ColdOccultPalette.ember.copy(alpha = 0.12f), radius = size.minDimension / 2f - 3.dp.toPx(), style = Stroke(5.dp.toPx()))
                            drawCircle(ColdOccultPalette.ember.copy(alpha = 0.50f), radius = size.minDimension / 2f - 5.dp.toPx(), style = Stroke(1.dp.toPx()))
                        }
                        aero -> drawCircle(Color.White.copy(alpha = 0.15f), radius = size.minDimension / 2f - 4.dp.toPx(), style = Stroke(2.dp.toPx()))
                        hellscape -> drawCircle(HellscapePalette.emberLight.copy(alpha = 0.22f), radius = size.minDimension / 2f - 4.dp.toPx(), style = Stroke(2.dp.toPx()))
                    }
                }
            }
            .padding(InstrumentSpacing.md)
            .clearAndSetSemantics { contentDescription = listOf(name, routeWord, "Model $model", lastTurn).filter { it.isNotBlank() }.joinToString(". ") },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // HellScape shows Hex itself through the core, so the wire globe steps aside there.
        if (!hellscape && LocalDensity.current.fontScale <= 1.15f) {
            // The globe takes only the height the text leaves (weighted, not filled), so when the orbit shrinks
            // the core on a narrow screen the globe shrinks first and the name and route never clip.
            WireGlobe(Modifier.weight(1f, fill = false).sizeIn(maxWidth = diameter * 0.36f, maxHeight = diameter * 0.36f).aspectRatio(1f))
            Spacer(Modifier.height(InstrumentSpacing.xxs))
        }
        Text(
            name.uppercase(), style = CodeStyle.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp),
            color = cs.onSurface, maxLines = 2, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(InstrumentSpacing.xxs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Led(signal = null, route = route, size = 8.dp)
            Spacer(Modifier.width(InstrumentSpacing.xs))
            Text(
                routeWord, style = MaterialTheme.typography.labelSmall,
                color = if (route == SignalRoute.REMOTE) SignalKind.REMOTE.color() else SignalKind.LOCAL.color(),
                maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The mock-up's core canvas: a wireframe globe (5 latitude rings of 8 points, joined along rings and
 * meridians) turning about its vertical axis with a little perspective, stroked aqua to violet. The points are
 * worked out once; each frame only projects them, in this box's own layer. Still (turned a little) under
 * reduced motion.
 */
@Composable
private fun WireGlobe(modifier: Modifier) {
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    val cs = MaterialTheme.colorScheme
    val spin = rememberSpin(enabled = true, periodMs = 4_800, label = "globe")
    val from = when {
        cold -> ColdOccultPalette.frost
        aero -> AeroPalette.aqua
        hellscape -> HellscapePalette.ember
        else -> cs.primary
    }
    val to = when {
        cold -> ColdOccultPalette.remote
        aero -> AeroPalette.violet
        hellscape -> HellscapePalette.sulfur
        else -> cs.tertiary
    }
    Box(
        modifier
            .graphicsLayer()
            .drawWithCache {
                val stroke = Stroke(1.1.dp.toPx())
                val brush = Brush.linearGradient(listOf(from, to), start = Offset.Zero, end = Offset(size.width, size.height))
                val px = FloatArray(GLOBE_POINTS.size / 3)
                val py = FloatArray(GLOBE_POINTS.size / 3)
                val path = Path()
                val r = size.minDimension * 0.38f
                val cx = size.width / 2f
                val cy = size.height / 2f
                onDrawBehind {
                    val angle = Math.toRadians((spin?.value ?: 20f).toDouble())
                    val ca = cos(angle).toFloat()
                    val sa = sin(angle).toFloat()
                    for (i in px.indices) {
                        val x = GLOBE_POINTS[i * 3]
                        val y = GLOBE_POINTS[i * 3 + 1]
                        val z = GLOBE_POINTS[i * 3 + 2]
                        val rx = x * ca - z * sa
                        val rz = x * sa + z * ca
                        val k = 1.55f / (2.35f - rz)
                        px[i] = cx + rx * r * k
                        py[i] = cy + y * r * k
                    }
                    path.reset()
                    for (ring in 0..GLOBE_RINGS) {
                        val base = ring * GLOBE_SEG
                        for (j in 0 until GLOBE_SEG) {
                            val a = base + j
                            val b = base + (j + 1) % GLOBE_SEG
                            path.moveTo(px[a], py[a]); path.lineTo(px[b], py[b])
                            if (ring < GLOBE_RINGS) {
                                val c = (ring + 1) * GLOBE_SEG + j
                                path.moveTo(px[a], py[a]); path.lineTo(px[c], py[c])
                            }
                        }
                    }
                    drawPath(path, brush, style = stroke)
                }
            },
    )
}

private const val GLOBE_RINGS = 4
private const val GLOBE_SEG = 8

/** Unit-sphere points, ring by ring from the south pole, as x, y, z triples (an array: no iterator per frame). */
private val GLOBE_POINTS: FloatArray = FloatArray((GLOBE_RINGS + 1) * GLOBE_SEG * 3).also { out ->
    var n = 0
    for (i in 0..GLOBE_RINGS) {
        val lat = PI * i / GLOBE_RINGS - PI / 2
        for (j in 0 until GLOBE_SEG) {
            val lon = 2 * PI * j / GLOBE_SEG
            out[n++] = (cos(lat) * cos(lon)).toFloat()
            out[n++] = sin(lat).toFloat()
            out[n++] = (cos(lat) * sin(lon)).toFloat()
        }
    }
}

/** A chip in the Hub header that opens the Hub UI kit: the tabs, the accordion and the expandable section. */
@Composable
private fun HubKitChip(onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .clip(MaterialTheme.shapes.small)
            .then(
                when {
                    isColdOccult() -> Modifier.coldOccultChrome(ColdOccultChipShape, selected = false)
                    isAero() -> Modifier.aeroChrome(AeroChipShape)
                    isHellscape() -> Modifier.hellscapeChrome(HellscapeChipShape)
                    else -> Modifier
                },
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = InstrumentSpacing.md, vertical = InstrumentSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (isColdOccult()) "KIT" else "Kit", style = if (isColdOccult()) ColdOccultLabelStyle else CodeStyle, color = cs.onSurface, maxLines = 1)
    }
}
