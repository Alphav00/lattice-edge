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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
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
import dev.lattice.edge.tts.RemoteSpeechOutcome
import dev.lattice.edge.tts.TtsProvider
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
import java.text.DateFormat
import java.util.Date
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
    val systemVoiceChosen = settings?.ttsProvider == TtsProvider.SYSTEM
    LaunchedEffect(refresh, systemVoiceChosen) { if (systemVoiceChosen) graph.speech.system.engines() }
    val chatterboxChosen = settings?.ttsProvider == TtsProvider.CHATTERBOX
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
)

@Composable
private fun VoiceBackendPanel(ui: VoiceBackendUi) {
    val cs = MaterialTheme.colorScheme
    val halo = when {
        !ui.chosen -> null
        ui.health == null -> Halo.AMBER
        ui.health.ok -> Halo.EMERALD
        else -> Halo.CORAL
    }
    Panel(accent = halo) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Chatterbox TTS", style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
            if (halo != null) {
                // Chatterbox is remote: idle ring while checking, ring when online, ring + square when down.
                Led(
                    signal = if (ui.health != null && !ui.health.ok) dev.lattice.edge.ui.theme.SignalKind.FAULT else null,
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        // Chatterbox is named in the header only when it is the chosen voice and its state is known.
        val voiceHeader = voice?.takeIf { it.chosen }?.health
        ScreenHeader("Status", ChatterboxStatus.headerSubtitle(online, voiceHeader)) {
            PillButton("Refresh", onRefresh)
        }

        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Panel(accent = if (running) Halo.EMERALD else Halo.AMBER) {
                ToggleRow(
                    "Always-on assistant",
                    if (running) "Running. Reply from the notification." else "Standby. Turn on to keep the LiteRT-LM model warm.",
                    running, onService,
                )
            }
            if (avatar != null) {
                Spacer(Modifier.height(10.dp))
                AvatarOverlayPanel(avatar)
            }
        }

        GroupLabel("Engines")
        // Two columns: the LiteRT-LM tile carries the active file name, which needs the width.
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            EngineTile(EngineId.NANO, engines[EngineId.NANO], Modifier.weight(1f))
            EngineTile(
                EngineId.GEMMA, engines[EngineId.GEMMA], Modifier.weight(1f),
                title = LITERTLM_TILE,
                subtitle = litertlmFile ?: "on-device",
                readyText = litertlmReadyText(gemmaState),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            EngineTile(EngineId.OWUI, engines[EngineId.OWUI], Modifier.weight(1f))
            if (EngineId.GGUF in engines) EngineTile(EngineId.GGUF, engines[EngineId.GGUF], Modifier.weight(1f))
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
            Readout("Network", if (online) "online" else "offline", valueColor = if (online) Halo.EMERALD.ink() else Halo.AMBER.ink())
        }

        if (voice != null) {
            GroupLabel("Voice backend")
            Column(Modifier.padding(horizontal = 16.dp)) { VoiceBackendPanel(voice) }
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
                RouteTrace(decision, engines, litertlmFile)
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

/** Tile title of the LiteRT-LM engine (EngineId.GEMMA), as in the Status mockup (#113). */
private const val LITERTLM_TILE = "LITERT-LM"

/** How often Status re-reads the network state. */
private const val NETWORK_POLL_MS = 3_000L

/** "Ready on GPU" -> "Ready (GPU)"; "Ready on CPU (fallback ...)" -> "Ready (CPU)"; otherwise "Ready". */
internal fun litertlmReadyText(gemmaState: String): String {
    if (!gemmaState.startsWith("Ready on ")) return "Ready"
    val backend = gemmaState.removePrefix("Ready on ").substringBefore(' ').trim()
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
            Led(
                signal = if (ok == false) dev.lattice.edge.ui.theme.SignalKind.FAULT else null,
                route = when { ok == null -> dev.lattice.edge.ui.components.SignalRoute.IDLE; engine.local -> dev.lattice.edge.ui.components.SignalRoute.LOCAL; else -> dev.lattice.edge.ui.components.SignalRoute.REMOTE },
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
