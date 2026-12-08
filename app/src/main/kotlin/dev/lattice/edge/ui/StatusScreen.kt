package dev.lattice.edge.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.service.AssistantService
import dev.lattice.edge.ui.components.EngineSigil
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.Readout
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.Halo
import dev.lattice.edge.ui.theme.bevel
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun StatusScreen(graph: AppGraph) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by AssistantService.running.collectAsStateWithLifecycle()
    val decision by graph.router.lastDecision.collectAsStateWithLifecycle()
    val gemmaState by graph.gemma.state.collectAsStateWithLifecycle()
    val ggufState by graph.gguf.state.collectAsStateWithLifecycle()
    val debugEvents by graph.debugLog.events.collectAsStateWithLifecycle()
    var refresh by remember { mutableIntStateOf(0) }
    var engines by remember { mutableStateOf<Map<EngineId, Boolean>>(emptyMap()) }

    // Installed version, e.g. "1.0.3 (build 224)"; the build number is the CI run number.
    val appVersion = remember {
        runCatching {
            val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            "${info.versionName} (build ${info.longVersionCode})"
        }.getOrDefault("unknown")
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(refresh) {
        engines = mapOf(
            EngineId.NANO to graph.nano.available(),
            EngineId.GEMMA to graph.gemma.available(),
            EngineId.GGUF to graph.gguf.available(),
            EngineId.OWUI to (graph.network.isOnline() && graph.owui.available()),
        )
    }

    StatusContent(
        running = running,
        engines = engines,
        gemmaState = gemmaState,
        ggufState = ggufState,
        appVersion = appVersion,
        debugEvents = debugEvents,
        onCopyDebug = {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("Lattice Edge debug events", "Lattice Edge $appVersion\n" + DebugLog.asText(debugEvents)))
        },
        onClearDebug = { graph.debugLog.clear() },
        online = graph.network.isOnline(),
        decision = decision,
        onService = { on ->
            scope.launch { graph.settings.setServiceEnabled(on) }
            if (on) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                runCatching { AssistantService.start(ctx) }
            } else {
                AssistantService.stop(ctx)
            }
        },
        onRefresh = { graph.owui.invalidateHealth(); refresh++ },
    )
}

/** Stateless status screen. [engines] missing a key = still checking. */
@Composable
fun StatusContent(
    running: Boolean,
    engines: Map<EngineId, Boolean>,
    gemmaState: String,
    online: Boolean,
    decision: RouteDecision?,
    onService: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    ggufState: String? = null,
    appVersion: String? = null,
    debugEvents: List<DebugEvent> = emptyList(),
    onCopyDebug: () -> Unit = {},
    onClearDebug: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        ScreenHeader("Status", if (online) "Online" else "Offline, on-device engines only") {
            PillButton("Refresh", onRefresh)
        }

        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Panel(accent = if (running) Halo.EMERALD else Halo.AMBER) {
                ToggleRow(
                    "Always-on assistant",
                    if (running) "Running. Reply from the notification." else "Standby. Turn on to keep Gemma warm.",
                    running, onService,
                )
            }
        }

        GroupLabel("Engines")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(EngineId.NANO, EngineId.GEMMA, EngineId.OWUI).forEach { e -> EngineTile(e, engines[e], Modifier.weight(1f)) }
        }
        if (EngineId.GGUF in engines) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                EngineTile(EngineId.GGUF, engines[EngineId.GGUF], Modifier.fillMaxWidth())
            }
        }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) {
            if (appVersion != null) {
                Readout("App version", appVersion)
            }
            Readout("Gemma engine", gemmaState)
            if (ggufState != null) {
                Readout("GGUF engine", ggufState)
            }
            Readout("Network", if (online) "online" else "offline", valueColor = if (online) Halo.EMERALD.ink() else Halo.AMBER.ink())
        }

        GroupLabel("Last route")
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (decision == null) {
                Panel {
                    Text("No messages routed yet", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                    Text(
                        "Send a message in Chat. The engines the router tried, in order, and why, will show here.",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else {
                RouteTrace(decision, engines)
            }
        }

        // Debug panel (#61): loads, first-token and total times, fallbacks, errors, and how the
        // app's process ended last time. Timings and error text only; no prompt or reply text.
        GroupLabel("Debug")
        Column(Modifier.padding(horizontal = 16.dp)) {
            Panel {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (debugEvents.isEmpty()) "No events yet" else "Last ${debugEvents.size} events, newest first",
                        style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f),
                    )
                    PillButton("Copy", onCopyDebug, enabled = debugEvents.isNotEmpty())
                    PillButton("Clear", onClearDebug, enabled = debugEvents.isNotEmpty())
                }
                if (debugEvents.isEmpty()) {
                    Text(
                        "Engine loads, reply timings, fallbacks, errors and crashes will be listed here.",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                    )
                }
                debugEvents.forEach { e ->
                    val bad = e.kind == "error" || e.kind == "fallback" || e.kind == "anr" || e.kind == "low_memory" ||
                        e.kind == "signaled" || e.kind.startsWith("crash") || e.kind == "init_failure" || e.kind == "excessive_resources"
                    Text(
                        DebugLog.line(e),
                        style = CodeStyle,
                        color = if (bad) Halo.AMBER.ink() else cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

/** One engine as a tall tile: sigil, short name, LED and state word. */
@Composable
private fun EngineTile(engine: EngineId, ok: Boolean?, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val halo = when (ok) { null -> Halo.AMBER; false -> Halo.CORAL; true -> if (engine.local) Halo.EMERALD else Halo.CYAN }
    val state = when (ok) { null -> "Checking"; true -> "Ready"; false -> "Offline" }
    Column(
        modifier
            .clip(RectangleShape)
            .background(panelColor())
            .border(1.dp, cs.outlineVariant.copy(alpha = 0.7f), RectangleShape)
            .bevel()
            .padding(horizontal = 14.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EngineSigil(engine, if (ok == true) halo.ink() else cs.onSurfaceVariant, 14.dp)
            Spacer(Modifier.weight(1f))
            Led(halo, busy = ok == null, size = 9.dp)
        }
        Spacer(Modifier.height(18.dp))
        Text(engine.short, style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
        Text(if (engine.local) "on-device" else "home server", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Text(state, style = CodeStyle, color = halo.ink())
    }
}

/** The router's try order as a real sequence: numbered stops on a rail, first stop highlighted. */
@Composable
private fun RouteTrace(d: RouteDecision, engines: Map<EngineId, Boolean>) {
    val cs = MaterialTheme.colorScheme
    Panel(accent = Halo.CYAN) {
        Text(d.reason, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        Text(
            "At " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(d.atMillis)) + if (d.needsTools) ", tools needed" else "",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        d.order.forEachIndexed { i, e ->
            val halo = if (e.local) Halo.EMERALD else Halo.CYAN
            Row(verticalAlignment = Alignment.Top) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(26.dp).clip(RectangleShape)
                            .background(if (i == 0) cs.primaryContainer else cs.surfaceContainerHigh).bevel(),
                        contentAlignment = Alignment.Center,
                    ) { Text("${i + 1}", style = CodeStyle, color = if (i == 0) cs.onPrimaryContainer else cs.onSurfaceVariant) }
                    if (i < d.order.lastIndex) Box(Modifier.padding(vertical = 3.dp).width(2.dp).height(18.dp).background(cs.outlineVariant))
                }
                Spacer(Modifier.width(12.dp))
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    EngineSigil(e, halo.ink(), 10.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(e.label, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                    if (engines[e] == false) {
                        Spacer(Modifier.width(8.dp))
                        Text("offline", style = CodeStyle, color = Halo.CORAL.ink())
                    }
                }
            }
        }
    }
}
