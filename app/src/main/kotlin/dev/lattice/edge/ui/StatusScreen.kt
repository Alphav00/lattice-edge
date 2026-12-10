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
import androidx.compose.ui.Alignment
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
                onName = { v -> scope.launch { graph.settings.setCompanionName(v) } },
                onSize = { v -> scope.launch { graph.settings.setAvatarSizeDp(v) } },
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
                    atlasStore.clear(); hasAtlas = false; hasLayout = false; atlasNote = "Back to the built-in avatar."
                    AssistantService.refreshOverlay(ctx)
                },
            )
        },
    )
}

/**
 * The Status "Voice backend" panel (#114). [health] null = still checking, or not probed because
 * Chatterbox is not the chosen voice ([chosen] false).
 */
data class VoiceBackendUi(
    val endpoint: String,
    val cfTokenSaved: Boolean,
    val apiKeySaved: Boolean,
    val chosen: Boolean,
    val health: ChatterboxStatus?,
    /**
     * How Chatterbox did on the last chunk it was tried for (for a reply of several chunks, its last
     * chunk); null: none since the app started.
     */
    val lastReply: RemoteSpeechOutcome? = null,
    val onConfigure: () -> Unit = {},
    /** The on-device voice's Android TTS engine (#127), with a note when it fell back; null = not bound yet. */
    val onDeviceEngine: String? = null,
    /** The neural voice's state (#125); null = not shown (snapshot tests). */
    val neural: NeuralStatus? = null,
    /** True when routing picks the neural voice for the next reply (#125 D3). */
    val neuralSpeaks: Boolean = false,
    /** True when the user's chosen voice is the neural one (it may still fall back to the system voice). */
    val neuralChosen: Boolean = false,
)

@Composable
private fun VoiceBackendPanel(ui: VoiceBackendUi) {
    val cs = MaterialTheme.colorScheme
    if (!ui.chosen) {
        // #125 D3: Chatterbox is not a speech voice, so only the on-device voice is shown.
        Panel {
            Text("On-device voice", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
            Spacer(Modifier.height(10.dp))
            Readout("Speaking with", if (ui.neuralSpeaks) TtsProvider.NEURAL.label else "System voice")
            val neural = ui.neural
            if (neural != null) {
                Readout(
                    "Neural voice", neuralReadout(neural),
                    valueColor = when (neural) {
                        is NeuralStatus.Ready -> Halo.EMERALD.ink()
                        is NeuralStatus.Failed -> Halo.CORAL.ink()
                        is NeuralStatus.Loading -> Halo.AMBER.ink()
                        NeuralStatus.Missing, is NeuralStatus.NotLoaded -> cs.onSurfaceVariant
                    },
                )
            }
            Readout("On-device engine", ui.onDeviceEngine ?: "Not started")
            Spacer(Modifier.height(10.dp))
            PillButton("Configure in Settings", ui.onConfigure)
        }
        return
    }
    val halo = when {
        !ui.chosen -> null
        ui.health == null -> Halo.AMBER
        ui.health.ok -> Halo.EMERALD
        voiceSignal(ui.health) == SignalKind.CAUTION -> Halo.AMBER
        else -> Halo.CORAL
    }
    Panel(accent = halo) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Chatterbox TTS", style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
            if (halo != null) {
                // Chatterbox is remote: idle ring while checking, ring when online, ring + square when down.
                Led(
                    // Caution for Private Mode / not configured, fault when down (see voiceSignal).
                    signal = ui.health?.let { voiceSignal(it) },
                    route = if (ui.health == null) dev.lattice.edge.ui.components.SignalRoute.IDLE else dev.lattice.edge.ui.components.SignalRoute.REMOTE,
                    busy = ui.health == null, size = 9.dp,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when { ui.health == null -> "CHECKING"; ui.health.ok -> "ONLINE"; else -> ui.health.label.uppercase() },
                    style = CodeStyle, color = halo.ink(),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Readout("Endpoint", ui.endpoint)
        Readout(
            "CF Service Token", if (ui.cfTokenSaved) "Saved" else "Missing",
            valueColor = if (ui.cfTokenSaved) Halo.EMERALD.ink() else Halo.AMBER.ink(),
        )
        Readout(
            "API Key", if (ui.apiKeySaved) "Saved" else "Missing",
            valueColor = if (ui.apiKeySaved) Halo.EMERALD.ink() else Halo.AMBER.ink(),
        )
        Readout(
            "Health",
            when {
                !ui.chosen -> "Not in use (on-device voice)"
                ui.health == null -> "Checking"
                else -> ui.health.statusLabel
            },
            valueColor = halo?.ink() ?: cs.onSurfaceVariant,
        )
        // The readout is one line; the full sentence (reason, piece, timing) wraps below it.
        val last = ui.lastReply
        Readout(
            "Last reply",
            when (last) {
                null -> "None yet"
                is RemoteSpeechOutcome.FirstAudio -> last.provider.label
                is RemoteSpeechOutcome.FellBack -> "Fell back"
            },
            valueColor = when (last) {
                null -> cs.onSurfaceVariant
                is RemoteSpeechOutcome.FirstAudio -> Halo.EMERALD.ink()
                is RemoteSpeechOutcome.FellBack -> Halo.CORAL.ink()
            },
        )
        if (last != null) {
            Text(last.summary(), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        }
        Readout("On-device engine", ui.onDeviceEngine ?: "Not started")
        Spacer(Modifier.height(10.dp))
        PillButton("Configure in Settings", ui.onConfigure)
    }
}

/** State and actions of the "<name> everywhere" panel; null hides the panel (snapshot tests). */
data class AvatarOverlayUi(
    val on: Boolean,
    val granted: Boolean,
    val serviceRunning: Boolean,
    val hasAtlas: Boolean,
    val note: String?,
    val phoneGranted: Boolean,
    val guardOn: Boolean,
    val onToggle: (Boolean) -> Unit,
    val onPhone: () -> Unit,
    val onGuard: () -> Unit,
    val onGrant: () -> Unit,
    val onImport: () -> Unit,
    val onReset: () -> Unit,
    val hasLayout: Boolean = false,
    val onImportLayout: () -> Unit = {},
    /** The companion's name (#108), normalized; [onName] saves raw text (blank = back to the default). */
    val name: String = CompanionName.DEFAULT,
    val onName: (String) -> Unit = {},
    /** Bubble diameter in dp; [onSize] saves it and the overlay resizes live. */
    val sizeDp: Int = EdgeDock.BUBBLE_DP,
    val onSize: (Int) -> Unit = {},
)

@Composable
private fun AvatarOverlayPanel(ui: AvatarOverlayUi) {
    val ready = ui.on && ui.granted && ui.serviceRunning
    Panel(accent = if (ready) Halo.EMERALD else Halo.AMBER) {
        ToggleRow(
            "${ui.name} everywhere",
            when {
                !ui.on -> "Off. ${ui.name} stays out of other apps."
                !ui.granted -> "Needs \"Display over other apps\". Tap Grant."
                !ui.serviceRunning -> "Turn on the always-on assistant to show ${ui.name}."
                else -> "On. Tap ${ui.name} to ask, drag to move, long-press to open the app."
            },
            ui.on, ui.onToggle,
        )
        CompanionNameRow(ui.name, ui.onName)
        BubbleSizeRow(ui.sizeDp, ui.onSize)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!ui.granted) PillButton("Grant", ui.onGrant, filled = true)
            PillButton(if (ui.hasAtlas) "Replace sprite" else "Import sprite", ui.onImport)
            if (ui.hasAtlas || ui.hasLayout) PillButton("Use built-in", ui.onReset)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(if (ui.hasLayout) "Replace layout" else "Import layout", ui.onImportLayout)
        }
        Text(
            ui.note ?: "Sprite: a 1152 x 2304 sheet, eight rows of 192 x 288 frames (idle, talk, wave, tuning, done, error, standby, thinking). Any other grid needs a layout file (.json).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (ui.on) {
            GuardRow(
                "Hide during calls",
                if (ui.phoneGranted) "On. Uses phone state." else "Works for most calls without it. Allow phone state to catch every call.",
                if (ui.phoneGranted) null else "Allow" to ui.onPhone,
            )
            GuardRow(
                "Hide on password fields and full-screen video",
                if (ui.guardOn) "On (Lattice screen guard)." else "Turn on \"Lattice screen guard\" in Accessibility. It only checks for password fields and full-screen apps. If Android greys it out: App info > ⋮ > Allow restricted settings.",
                if (ui.guardOn) null else "Open" to ui.onGuard,
            )
        }
    }
}

/** "Name your companion" (#108): typed freely, saved normalized on Save or Done; blank brings back the default. */
@Composable
private fun CompanionNameRow(name: String, onName: (String) -> Unit) {
    var draft by remember(name) { mutableStateOf(name) }
    val changed = CompanionName.normalize(draft) != name
    val focus = LocalFocusManager.current
    val save = {
        if (changed) onName(draft)
        focus.clearFocus()
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = draft,
            // A little slack over MAX_LENGTH so pasted names with spaces still trim down to it.
            onValueChange = { draft = it.take(CompanionName.MAX_LENGTH * 2) },
            singleLine = true,
            label = { Text("Name your companion") },
            placeholder = { Text(CompanionName.DEFAULT) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        PillButton("Save", save, enabled = changed)
    }
}

/** Bubble size slider, MIN_BUBBLE_DP..MAX_BUBBLE_DP in BUBBLE_STEP_DP steps; saved when the drag ends. */
@Composable
private fun BubbleSizeRow(sizeDp: Int, onSize: (Int) -> Unit) {
    var value by remember(sizeDp) { mutableStateOf(sizeDp.toFloat()) }
    val shown = EdgeDock.bubbleDp(value.roundToInt())
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text("Bubble size: $shown dp", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Slider(
            value = value,
            onValueChange = { value = it },
            // Read the state here, not [shown]: a tap can finish before the next recomposition.
            onValueChangeFinished = { val d = EdgeDock.bubbleDp(value.roundToInt()); if (d != sizeDp) onSize(d) },
            valueRange = EdgeDock.MIN_BUBBLE_DP.toFloat()..EdgeDock.MAX_BUBBLE_DP.toFloat(),
            steps = (EdgeDock.MAX_BUBBLE_DP - EdgeDock.MIN_BUBBLE_DP) / EdgeDock.BUBBLE_STEP_DP - 1,
        )
    }
}

@Composable
private fun GuardRow(title: String, detail: String, action: Pair<String, () -> Unit>?) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) PillButton(action.first, action.second)
    }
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
    avatar: AvatarOverlayUi? = null,
    /** Active .litertlm file name (#113), shown on the LiteRT-LM tile and in the last route. */
    litertlmFile: String? = null,
    /** Chatterbox voice backend panel (#114); null hides it (snapshot tests). */
    voice: VoiceBackendUi? = null,
) {
    val cs = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    // Top of each detail section in the scrolled column, recorded on layout; a tile tap scrolls there.
    val sectionY = remember { mutableMapOf<StatusSection, Int>() }
    val density = LocalDensity.current
    var barHeightPx by remember { mutableIntStateOf(0) }
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    // One audit-row formatter for every debug row, not one per row per recomposition.
    val auditFormat = remember { auditTimeFormat() }
    val reducedMotion = rememberReducedMotion()
    // Each section label takes focus after a tile tap, so TalkBack lands on the section it scrolled to.
    val sectionFocus = remember { StatusSection.entries.associateWith { FocusRequester() } }
    val tiles = listOf(
        enginesOverview(engines),
        voiceOverview(voice),
        networkOverview(online),
        lastRouteOverview(decision) { at -> timeFormat.format(Date(at)) },
    )
    // The Voice section is not composed while [voice] is null: forget its old y and make its tile inert.
    if (voice == null) sectionY.remove(StatusSection.VOICE)
    val hasSection: (StatusSection) -> Boolean = { s -> s != StatusSection.VOICE || voice != null }
    val onTile: (StatusSection) -> Unit = { s ->
        sectionY[s]?.let { y ->
            scope.launch {
                if (reducedMotion) scroll.scrollTo(y) else scroll.animateScrollTo(y)
                runCatching { sectionFocus.getValue(s).requestFocus() }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(bottom = with(density) { barHeightPx.toDp() } + 24.dp),
        ) {
            // Chatterbox is named in the header only when it is the chosen voice and its state is known.
            // Refresh lives in the bottom action bar, which is always shown.
            val voiceHeader = voice?.takeIf { it.chosen }?.health
            ScreenHeader("Status", ChatterboxStatus.headerSubtitle(online, voiceHeader))

            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Panel(accent = if (running) Halo.EMERALD else Halo.AMBER) {
                    ToggleRow(
                        "Always-on assistant",
                        if (running) "Running. Reply from the notification." else "Standby. Turn on to keep the LiteRT-LM model warm.",
                        running, onService,
                    )
                }
            }

            // Overview: four tiles, each a summary of a detail section below; a tap scrolls to it.
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                tiles.chunked(2).forEach { pair ->
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEach { t ->
                            OverviewTileView(
                                t,
                                if (hasSection(t.section)) ({ onTile(t.section) }) else null,
                                Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    }
                }
            }

            GroupLabel("Engines", Modifier.statusSection(StatusSection.ENGINES, sectionY, sectionFocus.getValue(StatusSection.ENGINES)))
            // Two columns: the LiteRT-LM tile carries the active file name, which needs the width.
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EngineTile(EngineId.NANO, engines[EngineId.NANO], Modifier.weight(1f).fillMaxHeight())
                EngineTile(
                    EngineId.GEMMA, engines[EngineId.GEMMA], Modifier.weight(1f).fillMaxHeight(),
                    title = LITERTLM_TILE,
                    subtitle = litertlmFile ?: "on-device",
                    readyText = litertlmReadyText(gemmaState),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EngineTile(EngineId.OWUI, engines[EngineId.OWUI], Modifier.weight(1f).fillMaxHeight())
                if (EngineId.GGUF in engines) EngineTile(EngineId.GGUF, engines[EngineId.GGUF], Modifier.weight(1f).fillMaxHeight())
                else Spacer(Modifier.weight(1f))
            }
            Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) {
                if (appVersion != null) {
                    Readout("App version", appVersion)
                }
                Readout("LiteRT-LM engine", gemmaState)
                if (ggufState != null) {
                    Readout("GGUF engine", ggufState)
                }
            }

            GroupLabel("Network", Modifier.statusSection(StatusSection.NETWORK, sectionY, sectionFocus.getValue(StatusSection.NETWORK)))
            Column(Modifier.padding(horizontal = 22.dp)) {
                Readout("Network", if (online) "online" else "offline", valueColor = if (online) Halo.EMERALD.ink() else Halo.AMBER.ink())
            }

            if (voice != null) {
                GroupLabel("Voice backend", Modifier.statusSection(StatusSection.VOICE, sectionY, sectionFocus.getValue(StatusSection.VOICE)))
                Column(Modifier.padding(horizontal = 16.dp)) { VoiceBackendPanel(voice) }
            }

            GroupLabel("Last route", Modifier.statusSection(StatusSection.ROUTE, sectionY, sectionFocus.getValue(StatusSection.ROUTE)))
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
                    RouteTrace(decision, engines, litertlmFile)
                }
            }

            if (avatar != null) {
                GroupLabel("Companion")
                Column(Modifier.padding(horizontal = 16.dp)) { AvatarOverlayPanel(avatar) }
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
                            if (debugEvents.isEmpty()) "No events yet"
                            else "Last ${debugEvents.size} of ${DebugLog.DEFAULT_CAPACITY}, newest first",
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
                    debugEvents.forEach { e -> AuditRow(e, auditFormat) }
                }
            }
        }

        StatusActionBar(
            onRefresh = onRefresh,
            onCopyLog = onCopyDebug,
            canCopy = debugEvents.isNotEmpty(),
            modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { barHeightPx = it.height },
        )
    }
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
