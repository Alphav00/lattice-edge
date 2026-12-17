package dev.lattice.edge.ui
import dev.lattice.edge.ui.theme.ColdOccultSlider
import dev.lattice.edge.ui.theme.isColdOccult

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.app.ActivityManager
import android.os.Build
import android.os.Debug
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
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
import dev.lattice.edge.avatar.CompanionSounds
import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.avatar.RoamTrail
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.defense.StrikeLog
import dev.lattice.edge.defense.StrikeRow
import dev.lattice.edge.debug.JournalStore
import dev.lattice.edge.engine.RamReadout
import dev.lattice.edge.engine.RamRow
import dev.lattice.edge.hex.ConstantCheck
import dev.lattice.edge.hex.ConstantStatus
import dev.lattice.edge.hex.SystemConstants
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
import dev.lattice.edge.ui.components.HubTabRow
import dev.lattice.edge.ui.components.HubTabSpec
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.Readout
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.CodeStyle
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
    // The most recent strike, from the Debug log. The row shows the threat label and the time only.
    val lastStrike = remember(debugEvents) {
        debugEvents.firstOrNull { it.kind == "defense" && StrikeLog.word(it.detail) != null }
    }
    var journalOn by remember { mutableStateOf(graph.journal.enabled) }
    var journalSummary by remember { mutableStateOf("") }
    // Read off the main thread, and again after each reply, so the line stays current.
    LaunchedEffect(debugEvents.firstOrNull()?.atMillis, journalOn) {
        journalSummary = withContext(Dispatchers.IO) { runCatching { graph.journal.summary() }.getOrDefault("") }
    }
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
    val memorySearchStatus by graph.memorySearch.status.collectAsStateWithLifecycle()
    // RAM for the Debug tab: read off the main thread when the screen opens and on Refresh.
    val ram by produceState(initialValue = emptyList<RamRow>(), refresh) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val info = ActivityManager.MemoryInfo()
                ctx.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
                RamReadout.rows(info.totalMem, info.availMem, info.threshold, appBytes = Debug.getPss() * 1024L)
            }.getOrDefault(emptyList())
        }
    }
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
        owuiPaused = settings?.owuiPaused == true,
        gemmaState = gemmaState,
        ggufState = ggufState,
        litertlmFile = litertlmFile,
        appVersion = appVersion,
        debugEvents = debugEvents,
        lastStrike = lastStrike,
        onCopyDebug = {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("Lattice Edge debug events", "Lattice Edge $appVersion\n" + DebugLog.asText(debugEvents)))
        },
        onClearDebug = { graph.debugLog.clear() },
        journalOn = journalOn,
        journalSummary = journalSummary,
        onJournalOn = { on -> graph.journal.enabled = on; journalOn = on },
        onClearJournal = { graph.journal.clear(); journalSummary = JournalStore.NOTHING_SAVED },
        ram = ram,
        memorySearch = memorySearchStatus,
        debugExtra = { BackgroundModelPanel(graph) },
        constants = remember(settings?.fallbackWaitSeconds, settings?.avatarSizeDp) {
            systemConstantChecks(settings?.fallbackWaitSeconds, settings?.avatarSizeDp, settings?.companionSounds)
        },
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
                avatarMode = s.avatarMode,
                onName = { v -> scope.launch { graph.settings.setCompanionName(v) } },
                onSize = { v -> scope.launch { graph.settings.setAvatarSizeDp(v) } },
                onAvatarMode = { m -> scope.launch { graph.settings.setAvatarMode(m) } },
                roam = s.avatarRoam,
                roamTrail = RoamTrail.decode(s.avatarRoamTrail).points.size,
                onRoam = { v -> scope.launch { graph.settings.setAvatarRoam(v) } },
                onForgetTrail = { scope.launch { graph.settings.clearAvatarRoamTrail() } },
                sounds = s.companionSounds,
                onSounds = { v -> scope.launch { graph.settings.setCompanionSounds(v) } },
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
        ui.health == null -> SignalKind.CAUTION
        ui.health.ok -> SignalKind.LOCAL
        voiceSignal(ui.health) == SignalKind.CAUTION -> SignalKind.CAUTION
        else -> SignalKind.FAULT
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
        // F-08: a missing credential is only a warning when this backend is the chosen voice.
        @Composable
        fun credential(label: String, saved: Boolean) = Readout(
            label,
            when { saved -> "Saved"; ui.chosen -> "Missing"; else -> "Not set" },
            valueColor = when { saved -> SignalKind.LOCAL.ink(); ui.chosen -> SignalKind.CAUTION.ink(); else -> cs.onSurfaceVariant },
        )
        credential("CF Service Token", ui.cfTokenSaved)
        credential("API Key", ui.apiKeySaved)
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
                is RemoteSpeechOutcome.FirstAudio -> SignalKind.LOCAL.ink()
                is RemoteSpeechOutcome.FellBack -> SignalKind.FAULT.ink()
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
    val avatarMode: AvatarMode = AvatarMode.DEFAULT,
    val onAvatarMode: (AvatarMode) -> Unit = {},
    /** "Roam on screen": the bubble wanders inside the safe area by itself. Off by default. */
    val roam: Boolean = false,
    /** How many remembered targets the trail holds; zero hides the Forget trail pill. */
    val roamTrail: Int = 0,
    val onRoam: (Boolean) -> Unit = {},
    val onForgetTrail: () -> Unit = {},
    /** "Companion sounds": short earcons on pose changes, taps, and panel open. Off by default. */
    val sounds: Boolean = CompanionSounds.DEFAULT_ENABLED,
    val onSounds: (Boolean) -> Unit = {},
)

@Composable
private fun AvatarOverlayPanel(ui: AvatarOverlayUi) {
    val ready = ui.on && ui.granted && ui.serviceRunning
    Panel(accent = if (ready) SignalKind.LOCAL else SignalKind.CAUTION) {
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
        AvatarModeRow(ui.avatarMode, ui.hasAtlas, ui.onAvatarMode)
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
        ToggleRow(
            "Roam on screen",
            when {
                !ui.on -> "Off. Turn on \"${ui.name} everywhere\" first."
                !ui.roam -> "Off. ${ui.name} stays docked to one edge."
                else -> "On. ${ui.name} wanders inside the safe area and rests between moves."
            },
            ui.roam, ui.onRoam,
        )
        if (ui.roam && ui.roamTrail > 0) {
            Row(Modifier.padding(top = 8.dp)) {
                PillButton("Forget trail", ui.onForgetTrail)
            }
        }
        ToggleRow(
            "Companion sounds",
            when {
                !ui.on -> "Off. Turn on \"${ui.name} everywhere\" first."
                !ui.sounds -> "Off. ${ui.name} stays silent."
                else -> "On. Soft earcons on poses, bubble taps, and panel open."
            },
            ui.sounds, ui.onSounds,
        )
    }
}

/** Selectable avatar style: procedural Lattice HexCore (pHi), classic Orb, or custom 8-row sprite sheet. */
@Composable
private fun AvatarModeRow(mode: AvatarMode, hasAtlas: Boolean, onSelect: (AvatarMode) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text("Avatar style", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.padding(top = 4.dp))
        PillSegments(
            options = AvatarMode.entries,
            selected = mode,
            label = { m ->
                when (m) {
                    AvatarMode.HEXCORE -> "HexCore"
                    AvatarMode.ORB -> "Orb"
                    AvatarMode.SPRITE -> if (hasAtlas) "Sprite" else "Sprite (none)"
                }
            },
            onSelect = onSelect,
            modifier = Modifier.fillMaxWidth(),
        )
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
        if (isColdOccult()) {
            ColdOccultSlider(
                value = value,
                onValueChange = { value = it },
                onValueChangeFinished = { val d = EdgeDock.bubbleDp(value.roundToInt()); if (d != sizeDp) onSize(d) },
                valueRange = EdgeDock.MIN_BUBBLE_DP.toFloat()..EdgeDock.MAX_BUBBLE_DP.toFloat(),
                steps = (EdgeDock.MAX_BUBBLE_DP - EdgeDock.MIN_BUBBLE_DP) / EdgeDock.BUBBLE_STEP_DP - 1,
            )
        } else {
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
    /** The newest strike event; the row shows its threat label, never text or an app name. */
    lastStrike: DebugEvent? = null,
    onCopyDebug: () -> Unit = {},
    onClearDebug: () -> Unit = {},
    journalOn: Boolean = true,
    journalSummary: String = "",
    onJournalOn: (Boolean) -> Unit = {},
    onClearJournal: () -> Unit = {},
    avatar: AvatarOverlayUi? = null,
    /** Active .litertlm file name (#113), shown on the LiteRT-LM tile and in the last route. */
    litertlmFile: String? = null,
    /** Chatterbox voice backend panel (#114); null hides it (snapshot tests). */
    voice: VoiceBackendUi? = null,
    /** The tab shown first; the snapshot tests use it to open the pane they cover. */
    initialTab: StatusTab = StatusTab.ENGINES,
    /** Settings > Models > Open WebUI > Paused: its tile reads "Paused" instead of "Offline". */
    owuiPaused: Boolean = false,
    /** The Hex system constants against their baseline, on the Debug tab; null hides the panel (snapshot tests). */
    constants: List<ConstantCheck>? = null,
    /** RAM figures for the Debug tab; null hides the panel (snapshot tests). */
    ram: List<RamRow>? = null,
    /** One line on memory search, shown in the RAM panel. */
    memorySearch: String? = null,
    /** Extra panels at the end of the Debug tab (the background model); empty in snapshot tests. */
    debugExtra: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    var barHeightPx by remember { mutableIntStateOf(0) }
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    // One audit-row formatter for every debug row, not one per row per recomposition.
    val auditFormat = remember { auditTimeFormat() }
    val tiles = listOf(
        enginesOverview(engines),
        voiceOverview(voice),
        networkOverview(online),
        lastRouteOverview(decision) { at -> timeFormat.format(Date(at)) },
    )
    // The Voice tab is not offered while [voice] is null; if it was open, Engines shows instead.
    val tab = rememberSaveable { mutableStateOf(initialTab.key) }
    val offered = StatusTab.offered(hasVoice = voice != null)
    val selected = StatusTab.resolve(tab.value, hasVoice = voice != null)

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
                Panel(accent = if (running) SignalKind.LOCAL else SignalKind.CAUTION) {
                    ToggleRow(
                        "Always-on assistant",
                        if (running) "Running. Reply from the notification." else "Standby. Turn on to keep the LiteRT-LM model warm.",
                        running, onService,
                    )
                    Spacer(Modifier.height(10.dp))
                    val strikeText = remember(lastStrike) { StrikeRow.text(lastStrike) }
                    Readout(
                        "Last strike",
                        strikeText,
                        valueColor = if (strikeText == StrikeRow.NONE) MaterialTheme.colorScheme.onSurfaceVariant else SignalKind.CAUTION.ink(),
                    )
                    Text(
                        "Kind only: no text and no app name.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // The tab strip: one tab per detail pane, with the same summary a tile used to carry.
            HubTabRow(
                tabs = offered.map { t -> HubTabSpec(t.key, t.label, t.badge(tiles, voice != null)) },
                selectedKey = selected.key,
                onSelect = { tab.value = it },
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            when (selected) {
                StatusTab.ENGINES -> StatusEnginesPane(engines, gemmaState, ggufState, appVersion, litertlmFile, owuiPaused)
                StatusTab.VOICE -> StatusVoicePane(voice)
                StatusTab.NETWORK -> StatusNetworkPane(online)
                StatusTab.ROUTE -> StatusRoutePane(decision, engines, litertlmFile, cs)
                StatusTab.COMPANION -> StatusCompanionPane(avatar)
                StatusTab.DEBUG -> StatusDebugPane(debugEvents, onCopyDebug, onClearDebug, journalOn, journalSummary, onJournalOn, onClearJournal, auditFormat, cs, constants, ram, memorySearch, debugExtra)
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

/** The tabs of the Status screen: one pane per kind of state, so nothing is one long scroll. */
enum class StatusTab(val key: String, val label: String) {
    ENGINES("engines", "Engines"),
    VOICE("voice", "Voice"),
    NETWORK("network", "Network"),
    ROUTE("route", "Route"),
    COMPANION("companion", "Companion"),
    DEBUG("debug", "Debug");

    /** The one-word state the tab shows under its label, taken from the overview tiles. */
    internal fun badge(tiles: List<OverviewTile>, hasVoice: Boolean): String? {
        if (this == VOICE && !hasVoice) return null
        val section = when (this) {
            ENGINES -> StatusSection.ENGINES
            VOICE -> StatusSection.VOICE
            NETWORK -> StatusSection.NETWORK
            ROUTE -> StatusSection.ROUTE
            else -> return null
        }
        return tiles.firstOrNull { it.section == section }?.state
    }

    companion object {
        /** The tabs the strip offers, in order. Voice is left out while there is no voice backend. */
        fun offered(hasVoice: Boolean): List<StatusTab> = entries.filter { it != VOICE || hasVoice }

        /** The open tab for a saved [key]: an unknown key, or a tab that is not offered, opens Engines. */
        fun resolve(key: String?, hasVoice: Boolean): StatusTab =
            offered(hasVoice).firstOrNull { it.key == key } ?: ENGINES
    }
}

@Composable
private fun StatusEnginesPane(
    engines: Map<EngineId, Boolean>,
    gemmaState: String,
    ggufState: String?,
    appVersion: String?,
    litertlmFile: String?,
    owuiPaused: Boolean = false,
) {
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
        EngineTile(EngineId.OWUI, engines[EngineId.OWUI], Modifier.weight(1f).fillMaxHeight(), paused = owuiPaused)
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
}

@Composable
private fun StatusVoicePane(voice: VoiceBackendUi?) {
    if (voice == null) return
    Column(Modifier.padding(horizontal = 16.dp)) { VoiceBackendPanel(voice) }
}

@Composable
private fun StatusNetworkPane(online: Boolean) {
    Column(Modifier.padding(horizontal = 22.dp)) {
        Readout("Network", if (online) "online" else "offline", valueColor = if (online) SignalKind.LOCAL.ink() else SignalKind.CAUTION.ink())
    }
}

@Composable
private fun StatusRoutePane(
    decision: RouteDecision?,
    engines: Map<EngineId, Boolean>,
    litertlmFile: String?,
    cs: ColorScheme,
) {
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
}

@Composable
private fun StatusCompanionPane(avatar: AvatarOverlayUi?) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        if (avatar == null) {
            // No companion state to show (it is not wired in here): say so, not an empty pane.
            Panel {
                Text(
                    COMPANION_EMPTY_TITLE,
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    COMPANION_EMPTY_DETAIL,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        } else {
            AvatarOverlayPanel(avatar)
        }
    }
}

internal const val COMPANION_EMPTY_TITLE = "Companion not available"
internal const val COMPANION_EMPTY_DETAIL = "The companion's settings are not available right now."

@Composable
private fun StatusDebugPane(
    debugEvents: List<DebugEvent>,
    onCopyDebug: () -> Unit,
    onClearDebug: () -> Unit,
    journalOn: Boolean,
    journalSummary: String,
    onJournalOn: (Boolean) -> Unit,
    onClearJournal: () -> Unit,
    auditFormat: DateFormat,
    cs: ColorScheme,
    constants: List<ConstantCheck>? = null,
    ram: List<RamRow>? = null,
    memorySearch: String? = null,
    debugExtra: @Composable () -> Unit = {},
) {
    // Debug panel (#61): loads, first-token and total times, fallbacks, errors, and how the
    // app's process ended last time. Timings and error text only; no prompt or reply text.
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
        // The journal keeps the same events for days, in a folder `adb pull` can copy (scripts/pull-journal.ps1).
        Panel(Modifier.padding(top = 8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Keep a journal for backup", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
                Switch(checked = journalOn, onCheckedChange = onJournalOn)
            }
            Text(
                "Timings, engine names, counts, error text, and memory, battery and heat after each reply. Chat, memory and screen text are never logged, but an engine's error text can rarely echo a fragment of input. Stays on this phone until you copy it with the PC script. Kept 14 days, at most 8 MB. $journalSummary".trim(),
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
            PillButton("Clear journal", onClearJournal, enabled = journalSummary.isNotEmpty() && journalSummary != JournalStore.NOTHING_SAVED)
        }
        if (constants != null) SystemConstantsPanel(constants, cs)
        if (ram != null) RamPanel(ram, memorySearch, cs)
        debugExtra()
    }
}

/**
 * RAM on this phone and how large one more model could be, by the rule the engines obey
 * ([RamReadout]); plus one line on memory search. Read when the screen opens and on Refresh.
 */
@Composable
private fun RamPanel(ram: List<RamRow>, memorySearch: String?, cs: ColorScheme) {
    Panel(Modifier.padding(top = 8.dp)) {
        Text("RAM and memory search", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.semantics { heading() })
        Text(
            "Sizes are estimates: a model takes its file size times 1.25, plus 256 MB, plus 64 KB for each token of context window.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
        )
        if (ram.isEmpty()) {
            Text("RAM figures are not available on this phone.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        ram.forEach { Readout(it.label, it.value) }
        if (memorySearch != null) {
            Text("Memory search: $memorySearch", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/**
 * The Hex system constants: every cap and default with the value in force on this phone. A row that
 * is not a plain match says why in words under it, so the state never rests on colour alone.
 */
@Composable
private fun SystemConstantsPanel(constants: List<ConstantCheck>, cs: ColorScheme) {
    Panel(Modifier.padding(top = 8.dp)) {
        Text("System constants", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.semantics { heading() })
        Text(
            SystemConstants.summary(constants),
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
        )
        constants.forEach { c ->
            Readout(c.constant.label, c.valueText)
            if (c.status != ConstantStatus.MATCH) {
                Text(c.stateText, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
            }
        }
    }
}

/** Detail section of the Status screen that an overview summary belongs to; a tab's badge reads it. */
internal enum class StatusSection { ENGINES, VOICE, NETWORK, ROUTE }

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
    if (!voice.chosen) return tile("On-device", voice.onDeviceEngine ?: "Engine not started", SignalRoute.LOCAL)
    val health = voice.health
    return when {
        health == null -> tile("Checking", "Chatterbox", SignalRoute.IDLE, busy = true)
        health.ok -> tile(health.label, "Chatterbox", SignalRoute.REMOTE)
        else -> tile(health.label, "Chatterbox", SignalRoute.REMOTE, voiceSignal(health))
    }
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
        SignalKind.FAULT -> SignalKind.FAULT.ink()
        SignalKind.CAUTION -> SignalKind.CAUTION.ink()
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
private const val LITERTLM_TILE = "LiteRT-LM"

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
    /** Turned off on purpose (Open WebUI paused): a calm "Paused", not a fault. */
    paused: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val halo = when {
        paused -> SignalKind.CAUTION
        ok == null -> SignalKind.CAUTION
        ok == false -> SignalKind.FAULT
        else -> if (engine.local) SignalKind.LOCAL else SignalKind.REMOTE
    }
    val state = when { paused -> "Paused"; ok == null -> "Checking"; ok -> readyText; else -> "Offline" }
    Panel(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EngineSigil(engine, if (ok == true) halo.ink() else cs.onSurfaceVariant, 14.dp)
            Spacer(Modifier.weight(1f))
            Led(
                signal = if (ok == false && !paused) SignalKind.FAULT else null,
                route = when { paused || ok == null -> SignalRoute.IDLE; engine.local -> SignalRoute.LOCAL; else -> SignalRoute.REMOTE },
                busy = ok == null && !paused, size = 9.dp,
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
    Panel(accent = SignalKind.REMOTE) {
        Text(d.reason, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
        Text(
            "At " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(d.atMillis)) + if (d.needsTools) ", tools needed" else "",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        d.order.forEachIndexed { i, e ->
            val halo = if (e.local) SignalKind.LOCAL else SignalKind.REMOTE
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
                        Text("offline", style = CodeStyle, color = SignalKind.FAULT.ink())
                    }
                }
            }
        }
    }
}
