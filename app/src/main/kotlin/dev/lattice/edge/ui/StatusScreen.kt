package dev.lattice.edge.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
imporoidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.SecretKey
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.overlay.AvatarAtlasStore
import dev.lattice.edge.overlay.AvatarOverlay
import dev.lattice.edge.overlay.ScreenGuard
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.service.AssistantService
import dev.lattice.edge.tts.ChatterboxStatus
import dev.lattice.edge.tts.NeuralStatus
import dev.lattice.edge.tts.RemoteSpeechOutcome
import dev.lattice.edge.tts.TtsProvider
import dev.lattice.edge.tts.TtsRouting
import dev.lattice.edge.ui.components.EngineSigil
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.Readout
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.Halo
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.SignalKind
import java.text.SimpleDateFormat
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun StatusScreen(graph: AppGraph, onOpenSettings: () -> Unit = {}) {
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

    // The companion ("Val" until renamed) everywhere: the avatar overlay.
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    val atlasStore = remember { AvatarAtlasStore(ctx) }
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    var hasAtlas by remember { mutableStateOf(atlasStore.hasAtlas) }
    var atlasNote by remember { mutableStateOf<String?>(null) }
    var phoneGranted by remember { mutableStateOf(ScreenGuard.phoneStateGranted(ctx)) }
    var guardOn by remember { mutableStateOf(ScreenGuard.accessibilityOn(ctx)) }
    val phonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        phoneGranted = ok
        AssistantService.refreshOverlay(ctx)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        // Back from a system settings screen: pick up new grants.
        canOverlay = Settings.canDrawOverlays(ctx)
        phoneGranted = ScreenGuard.phoneStateGranted(ctx)
        guardOn = ScreenGuard.accessibilityOn(ctx)
        AssistantService.refreshOverlay(ctx)
    }
    var hasLayout by remember { mutableStateOf(atlasStore.hasLayout) }
    val atlasPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val note = withContext(Dispatchers.IO) { atlasStore.import(uri) ?: atlasStore.describe() }
            hasAtlas = atlasStore.hasAtlas
            if (hasAtlas) graph.settings.setAvatarMode(AvatarMode.SPRITE)
            atlasNote = note
            AssistantService.refreshOverlay(ctx)
        }
    }
    // A layout file (docs/atlas/avatar-atlas.v1.schema.json) maps a sheet of any grid onto the poses.
    val layoutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val note = withContext(Dispatchers.IO) { atlasStore.importLayout(uri) ?: atlasStore.describe() }
            hasLayout = atlasStore.hasLayout
            atlasNote = note
            AssistantService.refreshOverlay(ctx)
        }
    }

    // Chatterbox voice backend (#114). Probed only while it is the chosen voice; the client's
    // own gate answers private mode and offline without a request.
    // Null until the store has answered, so its first real value is not taken for a change.
    val savedSecrets by graph.secrets.saved.collectAsStateWithLifecycle(initialValue = null as Set<SecretKey>?)
    // Network state, re-read every few seconds while Status is shown (it has no change callback here).
    val online by produceState(initialValue = graph.network.isOnline()) {
        while (true) {
            delay(NETWORK_POLL_MS)
            value = graph.network.isOnline()
        }
    }
    var voiceHealth by remember { mutableStateOf<ChatterboxStatus?>(null) }
    // How Chatterbox did on the last chunk it was tried for (first audio, or why it fell back).
    val lastVoiceReply by graph.speech.lastRemote.collectAsStateWithLifecycle()
    // The Android TTS engine of the on-device voice (#127); binding it once fills this in. Status
    // binds it only while the on-device voice is the chosen provider, so opening Status does not
    // start a TTS service otherwise; until something binds it the readout says "Not started".
    val ttsEngine by graph.speech.system.active.collectAsStateWithLifecycle()
    // The neural voice (#125): its state and the providers it allows (no file reads in composition);
    // re-read from models/tts/ off the main thread on open and on Refresh.
    val neuralStatus by graph.speech.neuralStatus.collectAsStateWithLifecycle()
    val ttsProviders by graph.speech.providers.collectAsStateWithLifecycle()
    LaunchedEffect(refresh) { graph.speech.refreshNeural() }
    // The voice that will speak (#125 D3): the system voice also when the neural one is not available.
    val spokenBy = settings?.let { TtsRouting.select(it.ttsProvider, it.privateMode, online, ttsProviders) }
    val systemVoiceChosen = spokenBy == TtsProvider.SYSTEM
    LaunchedEffect(refresh, systemVoiceChosen) { if (systemVoiceChosen) graph.speech.system.engines() }
    // Routing never returns Chatterbox since #125 D3, so Status no longer probes it or shows its panel.
    val chatterboxChosen = spokenBy == TtsProvider.CHATTERBOX
    // The network and saved secrets the last probe ran with; a change makes the cached result stale.
    val probedWith = remember { arrayOfNulls<Any>(2) }
    LaunchedEffect(refresh, chatterboxChosen, settings?.privateMode, settings?.chatterboxBaseUrl, settings?.chatterboxHealthPath, online, savedSecrets) {
        voiceHealth = null
        // Wait for the saved secrets; the effect runs again once they arrive.
        val secretsNow = savedSecrets ?: return@LaunchedEffect
        if (probedWith[0] != null && (probedWith[0] != online || probedWith[1] != secretsNow)) {
            graph.chatterbox.invalidateHealth()
        }
        probedWith[0] = online
        probedWith[1] = secretsNow
        if (chatterboxChosen) voiceHealth = ChatterboxStatus.of(graph.chatterbox.health())
    }

    var litertlmFile by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh, gemmaState, settings?.litertlmModelPath) {
        val f = graph.activeLitertlmFile()
        litertlmFile = if (f.isFile) f.name else null
    }

    // The active .litertlm path changes which file GEMMA checks, so it re-runs this too (#113).
    LaunchedEffect(refresh, settings?.litertlmModelPath) {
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
        litertlmFile = litertlmFile,
        appVersion = appVersion,
        debugEvents = debugEvents,
        onCopyDebug = {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("Lattice Edge debug events", "Lattice Edge $appVersion\n" + DebugLog.asText(debugEvents)))
        },
        onClearDebug = { graph.debugLog.clear() },
        online = online,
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
        onRefresh = { graph.owui.invalidateHealth(); graph.chatterbox.invalidateHealth(); refresh++ },
        voice = settings?.let { s ->
            VoiceBackendUi(
                endpoint = s.chatterboxBaseUrl,
                cfTokenSaved = savedSecrets.orEmpty().containsAll(listOf(SecretKey.CF_CLIENT_ID, SecretKey.CF_CLIENT_SECRET)),
                apiKeySaved = SecretKey.CHATTERBOX_API_KEY in savedSecrets.orEmpty(),
                chosen = chatterboxChosen,
                health = voiceHealth,
                lastReply = lastVoiceReply,
                onDeviceEngine = ttsEngine?.let { e ->
                    if (e.fellBack) "${e.label} (saved engine not installed, using default)" else e.label
                },
                neural = neuralStatus,
                neuralSpeaks = spokenBy == TtsProvider.NEURAL,
                neuralChosen = s.ttsProvider == TtsProvider.NEURAL,
                onConfigure = onOpenSettings,
            )
        },
        avatar = settings?.let { s ->
            AvatarOverlayUi(
                on = s.avatarOverlay,
                granted = canOverlay,
                serviceRunning = running,
                hasAtlas = hasAtlas,
                hasLayout = hasLayout,
                note = atlasNote,
                phoneGranted = phoneGranted,
                guardOn = guardOn,
                name = s.companionName,
                sizeDp = s.avatarSizeDp,
                avatarMode = s.avatarMode,
                onName = { v -> scope.launch { graph.settings.setCompanionName(v) } },
                onSize = { v -> scope.launch { graph.settings.setAvatarSizeDp(v) } },
                onAvatarMode = { m -> scope.launch { graph.settings.setAvatarMode(m) } },
                onToggle = { on ->
                    // The Hide/Show <name> notification needs this on Android 13+; ask once, with the toggle.
                    if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    // Save first, then start the service or the grant screen, in that order.
                    scope.launch {
                        graph.settings.setAvatarOverlay(on)
                        if (on && !running) {
                            graph.settings.setServiceEnabled(true)
                            runCatching { AssistantService.start(ctx) }
                        }
                        if (on && !canOverlay) runCatching { ctx.startActivity(AvatarOverlay.permissionIntent(ctx)) }
                    }
                },
                onPhone = { phonePermission.launch(Manifest.permission.READ_PHONE_STATE) },
                onGuard = { runCatching { ctx.startActivity(AvatarOverlay.accessibilityIntent()) } },
                onGrant = { runCatching { ctx.startActivity(AvatarOverlay.permissionIntent(ctx)) } },
                onImport = { atlasPicker.launch(arrayOf("image/png", "image/jpeg", "image/webp")) },
                onImportLayout = { layoutPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                onReset = {
                    atlasStore.clear(); hasAtlas = false; hasLayout = false; atlasNote = "Back to Lattice HexCore."
                    scope.launch { graph.settings.setAvatarMode(AvatarMode.HEXCORE) }
                    AssistantService.refreshOverlay(ctx)
                },
            )
        },
    )
}

/** Detail section of the Status screen that an overview tile scrolls to. */
internal enum class StatusSection { ENGINES, VOICE, NETWORK, ROUTE }

/**
 * A section's label: records its top in the scrolled column into [sectionY] (a tile tap scrolls
 * there), is a TalkBack heading, and can take focus through [focus] after the scroll.
 */
private fun Modifier.statusSection(
    s: StatusSection,
    sectionY: MutableMap<StatusSection, Int>,
    focus: FocusRequester,
): Modifier = this
    .onGloballyPositioned { sectionY[s] = it.positionInParent().y.roundToInt() }
    .semantics { heading() }
    .focusRequester(focus)
    .focusable()

/**
 * One overview tile: a title, one state word, one detail line, and the status light's [route] shape,
 * [signal] mark and [busy] pulse. Built only from values the screen already has.
 */
internal data class OverviewTile(
    val section: StatusSection,
    val title: String,
    val state: String,
    val detail: String,
    val route: SignalRoute?,
    val signal: SignalKind?,
    val busy: Boolean = false,
) {
    /** What TalkBack reads for the whole tile. */
    val spoken: String get() = "$title: $state. $detail"
}

/** Engines the Status screen always probes; GGUF shows only when it is in the map. */
private val PROBED_ENGINES = listOf(EngineId.NANO, EngineId.GEMMA, EngineId.OWUI)

/**
 * Engines tile: how many known engines are ready. Local route when an on-device engine is ready,
 * remote when only Open WebUI is, idle with a fault mark when every known engine is offline. Busy
 * while any probed engine is still checking (missing from [engines]).
 */
internal fun enginesOverview(engines: Map<EngineId, Boolean>): OverviewTile {
    val known = engines.size
    val ready = engines.count { it.value }
    val checking = PROBED_ENGINES.count { it !in engines }
    val localReady = engines.any { it.key.local && it.value }
    val remoteReady = engines.any { !it.key.local && it.value }
    val allOffline = known > 0 && ready == 0 && checking == 0
    return OverviewTile(
        section = StatusSection.ENGINES,
        title = "Engines",
        state = when {
            localReady -> "On-device"
            remoteReady -> "Remote only"
            allOffline -> "Offline"
            else -> "Checking"
        },
        detail = when {
            known == 0 -> "Probing engines"
            checking > 0 -> "$ready of $known ready, $checking checking"
            else -> "$ready of $known ready"
        },
        route = when {
            localReady -> SignalRoute.LOCAL
            remoteReady -> SignalRoute.REMOTE
            else -> SignalRoute.IDLE
        },
        signal = if (allOffline) SignalKind.FAULT else null,
        busy = checking > 0,
    )
}

/**
 * Voice tile: Chatterbox health when it is the chosen voice (ring; fault mark when not online; idle
 * ring pulsing while checking), otherwise the on-device voice and its Android TTS engine (dot).
 * [voice] null = settings not read yet.
 */
internal fun voiceOverview(voice: VoiceBackendUi?): OverviewTile {
    fun tile(state: String, detail: String, route: SignalRoute?, signal: SignalKind? = null, busy: Boolean = false) =
        OverviewTile(StatusSection.VOICE, "Voice backend", state, detail, route, signal, busy)
    if (voice == null) return tile("Not loaded", "Reading voice settings", SignalRoute.IDLE)
    if (!voice.chosen && voice.neuralSpeaks) {
        // #125: the neural voice is picked; its state is the detail (busy while it loads).
        val n = voice.neural
        return tile(TtsProvider.NEURAL.label, n?.let(::neuralReadout) ?: "Not loaded", SignalRoute.LOCAL, busy = n is NeuralStatus.Loading)
    }
    if (!voice.chosen) {
        // A failed neural voice is shown with the caution mark, but only while it is the chosen voice:
        // the system voice then speaks in its place. With the system voice chosen it is not a fault.
        val failed = (voice.neural as? NeuralStatus.Failed)?.takeIf { voice.neuralChosen }
        return tile(
            "On-device", failed?.let { "Neural voice failed, system voice speaks" } ?: (voice.onDeviceEngine ?: "Engine not started"),
            SignalRoute.LOCAL, if (failed != null) SignalKind.CAUTION else null,
        )
    }
    val health = voice.health
    return when {
        health == null -> tile("Checking", "Chatterbox", SignalRoute.IDLE, busy = true)
        health.ok -> tile(health.label, "Chatterbox", SignalRoute.REMOTE)
        else -> tile(health.label, "Chatterbox", SignalRoute.REMOTE, voiceSignal(health))
    }
}

/** One line for the neural voice's state (#125), for the Status panel and tile. */
internal fun neuralReadout(n: NeuralStatus): String = when (n) {
    NeuralStatus.Missing -> "No model (import one in Settings)"
    is NeuralStatus.NotLoaded -> "${n.model.label}, loads on first use"
    is NeuralStatus.Loading -> "Loading ${n.load.label}"
    is NeuralStatus.Ready -> n.load.label
    is NeuralStatus.Failed -> "Failed: ${n.reason}"
}

/**
 * Mark of a Chatterbox state: none when online; caution when the user's own choice or setup keeps it
 * off (Private Mode, not configured); fault when it is down, refuses access or errors.
 */
internal fun voiceSignal(health: ChatterboxStatus): SignalKind? = when (health) {
    ChatterboxStatus.ONLINE -> null
    ChatterboxStatus.BLOCKED_PRIVATE, ChatterboxStatus.NOT_CONFIGURED -> SignalKind.CAUTION
    ChatterboxStatus.OFFLINE, ChatterboxStatus.TIMEOUT, ChatterboxStatus.ACCESS_DENIED,
    ChatterboxStatus.UNAUTHORIZED, ChatterboxStatus.ERROR -> SignalKind.FAULT
}

/** Network tile: online, or offline with the caution mark. No route shape: the network is not an engine. */
internal fun networkOverview(online: Boolean): OverviewTile = OverviewTile(
    section = StatusSection.NETWORK,
    title = "Network",
    state = if (online) "Online" else "Offline",
    detail = if (online) "Remote engines can be tried" else "On-device engines only",
    route = null,
    signal = if (online) null else SignalKind.CAUTION,
)

/** Last route tile: the first engine the router chose and when; "None yet" before any message. */
internal fun lastRouteOverview(decision: RouteDecision?, timeOf: (Long) -> String): OverviewTile {
    val first = decision?.order?.firstOrNull()
    return if (decision == null || first == null) {
        OverviewTile(StatusSection.ROUTE, "Last route", "None yet", "Send a message in Chat", SignalRoute.IDLE, null)
    } else {
        OverviewTile(StatusSection.ROUTE, "Last route", first.label, "At ${timeOf(decision.atMillis)}", routeOf(first), null)
    }
}

/**
 * Audit tag of a debug event kind: `[ERROR]` with the fault mark for errors, crashes, ANRs, failed
 * starts, signals, excessive resources and low memory; `[FALLBACK]` with the caution mark; `[OK]`
 * with no mark for everything else.
 */
internal fun debugTag(kind: String): Pair<String, SignalKind?> = when {
    kind == "fallback" -> "[FALLBACK]" to SignalKind.CAUTION
    kind == "error" || kind.startsWith("crash") || kind == "anr" || kind == "init_failure" ||
        kind == "signaled" || kind == "excessive_resources" || kind == "low_memory" -> "[ERROR]" to SignalKind.FAULT
    else -> "[OK]" to null
}

/** Audit row time format, "HH:mm:ss" in [zone]. Not thread-safe: one per screen, used on the main thread. */
internal fun auditTimeFormat(zone: TimeZone = TimeZone.getDefault()): SimpleDateFormat =
    SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = zone }

/** Audit row time: "HH:mm:ss" in [zone]. */
internal fun auditTime(atMillis: Long, zone: TimeZone = TimeZone.getDefault()): String =
    auditTimeFormat(zone).format(Date(atMillis))

/** Audit row body after the tag: kind, engine, duration and detail, e.g. "fallback  GEMMA  20013 ms  no reply". */
internal fun auditDetail(e: DebugEvent): String = buildList<String> {
    add(e.kind)
    e.engine?.let { add(it) }
    e.durationMs?.let { add("$it ms") }
    if (e.detail.isNotEmpty()) add(e.detail)
}.joinToString("  ")

/** One debug event as an audit row: time and tag on the first line, what happened under it. */
@Composable
private fun AuditRow(e: DebugEvent, timeFormat: DateFormat) {
    val cs = MaterialTheme.colorScheme
    val (tag, signal) = debugTag(e.kind)
    val tagInk = when (signal) {
        SignalKind.FAULT -> Halo.CORAL.ink()
        SignalKind.CAUTION -> Halo.AMBER.ink()
        else -> cs.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(timeFormat.format(Date(e.atMillis)), style = CodeStyle, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (signal != null) {
                Led(signal = signal, route = null, size = 8.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(tag, style = CodeStyle, color = tagInk)
        }
        Text(auditDetail(e), style = CodeStyle, color = cs.onSurface, modifier = Modifier.padding(top = 2.dp))
    }
}

/**
 * Overview tile: a Kit panel, at least 48dp tall, one TalkBack node that reads its summary. [onTap]
 * null (its section is not shown) = not clickable, so TalkBack does not offer an action that does nothing.
 */
@Composable
private fun OverviewTileView(t: OverviewTile, onTap: (() -> Unit)?, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val stateInk = when (t.signal) {
        SignalKind.FAULT -> Halo.CORAL.ink()
        SignalKind.CAUTION -> Halo.AMBER.ink()
        else -> cs.onSurface
    }
    Panel(
        modifier
            .heightIn(min = InstrumentSpacing.minTouchTarget)
            .clip(MaterialTheme.shapes.large)
            .then(if (onTap != null) Modifier.clickable(onClickLabel = "Show details", role = Role.Button, onClick = onTap) else Modifier)
            // Must stay after clickable: it clears the child Text nodes and keeps the click action and role.
            .clearAndSetSemantics { contentDescription = t.spoken },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                t.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Led(signal = t.signal, route = t.route, busy = t.busy, size = 9.dp)
        }
        Spacer(Modifier.height(InstrumentSpacing.sm))
        Text(t.state, style = CodeStyle, color = stateInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            t.detail, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * Bottom action bar, always shown: `surfaceContainerHigh` with a top hairline and a grab handle (look
 * only, it does not drag). Refresh re-probes the engines and the voice backend; Copy log copies the
 * debug events.
 */
@Composable
private fun StatusActionBar(onRefresh: () -> Unit, onCopyLog: () -> Unit, canCopy: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    // No inset padding: AppFrame's safeDrawingPadding already consumed the insets and the Dock sits
    // below this screen, so the bar only needs to stay compact above it.
    Box(modifier.fillMaxWidth().background(cs.surfaceContainerHigh)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(cs.outlineVariant))
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 4.dp)
                .size(width = 32.dp, height = 4.dp)
                .clip(CircleShape)
                .background(cs.outline),
        )
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PillButton("Refresh", onRefresh, Modifier.weight(1f), filled = true)
            // The tonal fill matches the bar, so a hairline marks the button's edge.
            PillButton(
                "Copy log", onCopyLog,
                Modifier.weight(1f).border(1.dp, cs.outlineVariant, MaterialTheme.shapes.small),
                enabled = canCopy,
            )
        }
    }
}

/** Tile title of the LiteRT-LM engine (EngineId.GEMMA), as in the Status mockup (#113). */
private const val LITERTLM_TILE = "LITERT-LM"

/** How often Status re-reads the network state. */
private const val NETWORK_POLL_MS = 3_000L

/** "Ready on GPU" -> "Ready (GPU)"; "Ready on GPU + MTP" -> "Ready (GPU + MTP)"; "Ready on CPU (fallback from GPU)" -> "Ready (CPU)"; otherwise "Ready". */
internal fun litertlmReadyText(gemmaState: String): String {
    if (!gemmaState.startsWith("Ready on ")) return "Ready"
    val backend = gemmaState.removePrefix("Ready on ").substringBefore('(').trim()
    return if (backend.isEmpty()) "Ready" else "Ready ($backend)"
}

/** One engine as a tall tile: sigil, short name, LED and state word. */
@Composable
private fun EngineTile(
    engine: EngineId,
    ok: Boolean?,
    modifier: Modifier = Modifier,
    title: String = engine.short,
    subtitle: String = if (engine.local) "on-device" else "home server",
    readyText: String = "Ready",
) {
    val cs = MaterialTheme.colorScheme
    val halo = when (ok) { null -> Halo.AMBER; false -> Halo.CORAL; true -> if (engine.local) Halo.EMERALD else Halo.CYAN }
    val state = when (ok) { null -> "Checking"; true -> readyText; false -> "Offline" }
    Panel(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EngineSigil(engine, if (ok == true) halo.ink() else cs.onSurfaceVariant, 14.dp)
            Spacer(Modifier.weight(1f))
            Led(
                signal = if (ok == false) SignalKind.FAULT else null,
                route = when { ok == null -> SignalRoute.IDLE; engine.local -> SignalRoute.LOCAL; else -> SignalRoute.REMOTE },
                busy = ok == null, size = 9.dp,
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        Text(state, style = CodeStyle, color = halo.ink())
    }
}

/** The router's try order as a real sequence: numbered stops on a rail, first stop highlighted. */
@Composable
private fun RouteTrace(d: RouteDecision, engines: Map<EngineId, Boolean>, litertlmFile: String?) {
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
                        Modifier.size(26.dp).clip(MaterialTheme.shapes.small)
                            .background(if (i == 0) cs.primaryContainer else cs.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) { Text("${i + 1}", style = CodeStyle, color = if (i == 0) cs.onPrimaryContainer else cs.onSurfaceVariant) }
                    if (i < d.order.lastIndex) Box(Modifier.padding(vertical = 3.dp).width(2.dp).height(18.dp).background(cs.outlineVariant))
                }
                Spacer(Modifier.width(12.dp))
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    EngineSigil(e, halo.ink(), 10.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (e == EngineId.GEMMA && litertlmFile != null) "$LITERTLM_TILE ($litertlmFile)" else e.label,
                        style = MaterialTheme.typography.titleSmall, color = cs.onSurface,
                    )
                    if (engines[e] == false) {
                        Spacer(Modifier.width(8.dp))
                        Text("offline", style = CodeStyle, color = Halo.CORAL.ink())
                    }
                }
            }
        }
    }
}
