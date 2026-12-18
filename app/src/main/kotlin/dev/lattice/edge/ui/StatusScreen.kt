package dev.lattice.edge.ui
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.ColdOccultSlider
import dev.lattice.edge.ui.theme.isColdOccult

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.StatFs
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.lattice.edge.ui.components.CardHeading
import dev.lattice.edge.ui.components.CollapsibleCard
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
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
import dev.lattice.edge.ui.components.shownTime
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.components.title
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
    // Bumped each time Status comes back to the front, and by "Check again": every reading below re-runs on it.
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    var engines by remember { mutableStateOf<Map<EngineId, Boolean>>(emptyMap()) }

    // Installed version, e.g. "1.0.3 (build 224)"; the build number is the CI run number.
    val appVersion = remember {
        runCatching {
            val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            "${info.versionName} (build ${info.longVersionCode})"
        }.getOrDefault("unknown")
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }

    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    val memorySearchStatus by graph.memorySearch.status.collectAsStateWithLifecycle()
    // This phone: RAM, battery, heat and storage, read off the main thread on open, on return and on Check again.
    val ram by produceState(initialValue = emptyList<RamRow>(), refresh) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val info = ActivityManager.MemoryInfo()
                ctx.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
                RamReadout.rows(info.totalMem, info.availMem, info.threshold, appBytes = Debug.getPss() * 1024L)
            }.getOrDefault(emptyList())
        }
    }
    val phone by produceState<PhoneHealth?>(initialValue = null, refresh) {
        value = withContext(Dispatchers.IO) { readPhoneHealth(ctx) }
    }
    // Network state, re-read every few seconds while Status is shown (it has no change callback here).
    // H4: only while Status is started; a backgrounded app stops polling.
    val statusLifecycle = LocalLifecycleOwner.current.lifecycle
    val online by produceState(initialValue = graph.network.isOnline(), statusLifecycle) {
        statusLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = graph.network.isOnline()
                delay(NETWORK_POLL_MS)
            }
        }
    }

    var litertlmFile by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh, gemmaState, settings?.litertlmModelPath) {
        val f = graph.activeLitertlmFile()
        litertlmFile = if (f.isFile) f.name else null
    }

    // Only the engines on this phone (Status v5): the home server is not part of the phone's health.
    LaunchedEffect(refresh, settings?.litertlmModelPath) {
        engines = mapOf(
            EngineId.NANO to graph.nano.available(),
            EngineId.GEMMA to graph.gemma.available(),
            EngineId.GGUF to graph.gguf.available(),
        )
    }

    // What needs the user: each problem comes with the one action that fixes it.
    val keyboardOn by produceState<Boolean?>(initialValue = null, refresh) { value = keyboardEnabled(ctx) }
    val needs = statusNeeds(
        localModelReady = if (engines.isEmpty()) null else engines.values.any { it },
        micAllowed = remember(refresh) { hasMic(ctx) },
        keyboardOn = keyboardOn,
        assistantRunning = running,
        notificationsAllowed = remember(refresh) {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        },
    )

    StatusContent(
        running = running,
        engines = engines,
        gemmaState = gemmaState,
        online = online,
        decision = decision,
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
        phone = phone,
        memorySearch = memorySearchStatus,
        needs = needs,
        onFix = { kind ->
            when (kind) {
                NeedKind.MODEL -> onOpenSettings()
                NeedKind.MIC -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
                NeedKind.KEYBOARD -> runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                NeedKind.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        },
        onManageModels = onOpenSettings,
        debugExtra = { BackgroundModelPanel(graph); RecordRequestsPanel(graph); StrictModePanel() },
        constants = remember(settings?.fallbackWaitSeconds, settings?.avatarSizeDp, settings?.companionSounds) {
            systemConstantChecks(settings?.fallbackWaitSeconds, settings?.avatarSizeDp, settings?.companionSounds)
        },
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
        onRefresh = { refresh++ },
    )
}

/** Battery, heat and storage of this phone; any reading the phone does not give is null. */
data class PhoneHealth(
    val batteryPercent: Int?,
    val charging: Boolean,
    /** PowerManager.THERMAL_STATUS_*; null when unknown. */
    val thermalStatus: Int?,
    val storageFreeBytes: Long?,
    val storageTotalBytes: Long?,
)

/** Reads [PhoneHealth]: the sticky battery broadcast (no receiver kept), the thermal status and the app's storage volume. */
internal fun readPhoneHealth(ctx: Context): PhoneHealth {
    val battery = runCatching { ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    val stat = runCatching { StatFs(ctx.filesDir.absolutePath) }.getOrNull()
    return PhoneHealth(
        batteryPercent = if (level >= 0 && scale > 0) (level * 100 / scale) else null,
        charging = plugged,
        thermalStatus = runCatching { ctx.getSystemService(PowerManager::class.java)?.currentThermalStatus }.getOrNull(),
        storageFreeBytes = stat?.availableBytes,
        storageTotalBytes = stat?.totalBytes,
    )
}

/** "82%", "82% · charging". */
internal fun batteryText(percent: Int, charging: Boolean): String = "$percent%" + if (charging) " · charging" else ""

/** The phone's heat in a word, with a mark when it slows replies: Normal, Warm (caution), Hot (fault). */
internal fun thermalText(status: Int): Pair<String, SignalKind?> = when {
    status <= PowerManager.THERMAL_STATUS_LIGHT -> "Normal" to null
    status == PowerManager.THERMAL_STATUS_MODERATE -> "Warm" to SignalKind.CAUTION
    else -> "Hot: replies slow down" to SignalKind.FAULT
}

/** "12.4 GB free of 128 GB"; one decimal under 100 GB, whole numbers above. */
internal fun storageText(freeBytes: Long, totalBytes: Long): String {
    fun gb(b: Long): String {
        val tenths = (b / 100_000_000.0).roundToInt()
        return if (tenths >= 1000) "${(tenths + 5) / 10} GB" else "${tenths / 10}.${tenths % 10} GB"
    }
    return "${gb(freeBytes)} free of ${gb(totalBytes)}"
}

/** What a "Needs you" row can fix, and the words on its button. */
enum class NeedKind(val fix: String) {
    MODEL("Open Models"),
    MIC("Allow"),
    KEYBOARD("Turn on"),
    NOTIFICATIONS("Allow"),
}

/** One problem on Status: what is wrong, what it stops, and the [kind] whose button fixes it. */
data class StatusNeed(val kind: NeedKind, val title: String, val detail: String)

/**
 * The "Needs you" list, most blocking first. A value still being read (null) never raises a problem,
 * so the card does not flash a false alarm while Status opens.
 */
internal fun statusNeeds(
    localModelReady: Boolean?,
    micAllowed: Boolean,
    keyboardOn: Boolean?,
    assistantRunning: Boolean,
    notificationsAllowed: Boolean,
): List<StatusNeed> = buildList {
    if (localModelReady == false) add(StatusNeed(NeedKind.MODEL, "No model on this phone is ready", "Pick or download one so replies stay on this phone."))
    if (!micAllowed) add(StatusNeed(NeedKind.MIC, "Microphone is off", "Hex can't hear you in the Hub or from the bubble."))
    if (assistantRunning && !notificationsAllowed) add(StatusNeed(NeedKind.NOTIFICATIONS, "Notifications are off", "The always-on assistant answers from its notification."))
    if (keyboardOn == false) add(StatusNeed(NeedKind.KEYBOARD, "Lattice keyboard is off", "Turn it on in Android's keyboard list to rewrite text in any app."))
}

/** The line under the Status title: how many things need the user, then the network. */
internal fun statusSummary(needs: Int, online: Boolean): String =
    (if (needs == 0) "All good" else if (needs == 1) "1 thing needs you" else "$needs things need you") +
        " · " + if (online) "Online" else "Offline"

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

/**
 * Status (wireframes v5, Chi 2026-12-18): what this phone needs and how it is doing, not a copy of the
 * Hub. Top to bottom: the always-on assistant (Chi kept it on top), Needs you, This phone, Models on
 * this phone, and the event log folded shut. Engines, voice, network and route live on the Hub.
 */
@Composable
fun StatusContent(
    running: Boolean,
    engines: Map<EngineId, Boolean>,
    gemmaState: String,
    online: Boolean,
    /** The router's last choice, one line in the Models card. */
    decision: RouteDecision?,
    onService: (Boolean) -> Unit,
    /** Check again: re-reads the models and the phone. */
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
    /** Active .litertlm file name (#113), shown in full in the Models card (PH-05: never cut). */
    litertlmFile: String? = null,
    /** The problems the user can fix, most blocking first; empty = all good. */
    needs: List<StatusNeed> = emptyList(),
    onFix: (NeedKind) -> Unit = {},
    /** Battery, heat and storage; null while reading. */
    phone: PhoneHealth? = null,
    /** RAM figures for This phone; null or empty hides them. */
    ram: List<RamRow>? = null,
    /** One line on memory search, under the RAM rows. */
    memorySearch: String? = null,
    onManageModels: () -> Unit = {},
    /** Opens the event log on first show (the snapshot tests use it). */
    logOpen: Boolean = false,
    /** The Hex system constants against their baseline, in the event log; null hides the panel (snapshot tests). */
    constants: List<ConstantCheck>? = null,
    /** Extra panels at the end of the event log (the background model); empty in snapshot tests. */
    debugExtra: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    // One audit-row formatter for every debug row, not one per row per recomposition.
    val auditFormat = remember { auditTimeFormat() }

    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = InstrumentSpacing.xl)) {
        ScreenHeader("Status", statusSummary(needs.size, online))
        Column(
            Modifier.padding(horizontal = InstrumentSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
        ) {
            // Chi 14:13Z: the always-on assistant stays at the top of Status.
            Panel(accent = if (running) SignalKind.LOCAL else SignalKind.CAUTION) {
                ToggleRow(
                    "Always-on assistant",
                    if (running) "Running. Reply from the notification." else "Standby. Turn on to keep LiteRT-LM warm.",
                    running, onService,
                )
                Spacer(Modifier.height(InstrumentSpacing.sm))
                val strikeText = remember(lastStrike) { StrikeRow.text(lastStrike) }
                Readout(
                    "Last strike",
                    strikeText,
                    valueColor = if (strikeText == StrikeRow.NONE) cs.onSurfaceVariant else SignalKind.CAUTION.ink(),
                )
                Text("Kind only: no text and no app name.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }

            NeedsPanel(needs, onFix)
            PhonePanel(phone, ram, memorySearch, appVersion)
            ModelsPanel(engines, gemmaState, ggufState, litertlmFile, decision, onRefresh, onManageModels)

            CollapsibleCard(
                title = "Event log",
                summary = if (debugEvents.isEmpty()) "No events yet" else "${debugEvents.size} events, newest first",
                initiallyOpen = logOpen,
            ) {
                StatusDebugPane(debugEvents, onCopyDebug, onClearDebug, journalOn, journalSummary, onJournalOn, onClearJournal, auditFormat, cs, constants, debugExtra)
            }
        }
    }
}

/**
 * Needs you: each problem with its fix button, or one calm line when nothing needs the user. The
 * title carries the state ("Nothing needs you" when all is well, ST-03); the count stays in the
 * screen subtitle only (ST-04).
 */
@Composable
private fun NeedsPanel(needs: List<StatusNeed>, onFix: (NeedKind) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Panel(accent = if (needs.isEmpty()) SignalKind.LOCAL else SignalKind.CAUTION) {
        CardHeading(if (needs.isEmpty()) "Nothing needs you" else "Needs you", Modifier.semantics { heading() })
        if (needs.isEmpty()) {
            Row(Modifier.padding(top = InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                Led(signal = null, route = SignalRoute.LOCAL, size = 8.dp)
                Spacer(Modifier.width(InstrumentSpacing.sm))
                Text("Model, microphone, keyboard and notifications are fine.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            }
        }
        needs.forEach { n ->
            Row(
                Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Led(signal = SignalKind.CAUTION, route = null, size = 8.dp)
                Spacer(Modifier.width(InstrumentSpacing.sm))
                Column(Modifier.weight(1f)) {
                    Text(n.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                    Text(n.detail, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Spacer(Modifier.width(InstrumentSpacing.sm))
                PillButton(n.kind.fix, { onFix(n.kind) }, filled = true)
            }
        }
    }
}

/** This phone: memory, battery, heat and storage. Smooth-frame counts are not shown: the app does not measure them yet. */
@Composable
private fun PhonePanel(phone: PhoneHealth?, ram: List<RamRow>?, memorySearch: String?, appVersion: String?) {
    val cs = MaterialTheme.colorScheme
    Panel {
        CardHeading("This phone", Modifier.semantics { heading() })
        Spacer(Modifier.height(InstrumentSpacing.xs))
        if (phone == null && ram.isNullOrEmpty()) {
            Text("Reading…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        phone?.batteryPercent?.let { Readout("Battery", batteryText(it, phone.charging)) }
        phone?.thermalStatus?.let { t ->
            val (word, mark) = thermalText(t)
            Readout("Heat", word, valueColor = mark?.ink() ?: cs.onSurface)
        }
        val free = phone?.storageFreeBytes
        val total = phone?.storageTotalBytes
        if (free != null && total != null && total > 0) Readout("Storage", storageText(free, total))
        ram.orEmpty().forEach { Readout(it.label, it.value) }
        if (memorySearch != null) {
            Text("Memory search: $memorySearch", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xs))
        }
        if (appVersion != null) Readout("App version", appVersion)
    }
}

/**
 * Models on this phone: one row per engine with its light and state word, the model file in full on
 * its own line (it wraps rather than being cut), the router's last choice, then Check again and Manage.
 */
@Composable
private fun ModelsPanel(
    engines: Map<EngineId, Boolean>,
    gemmaState: String,
    ggufState: String?,
    litertlmFile: String?,
    decision: RouteDecision?,
    onRefresh: () -> Unit,
    onManageModels: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Panel {
        CardHeading("Models on this phone", Modifier.semantics { heading() })
        ModelRow(EngineId.GEMMA, engines[EngineId.GEMMA], readyText = litertlmReadyText(gemmaState), file = litertlmFile ?: "No model file", problem = gemmaState.takeIf { litertlmFile != null && engines[EngineId.GEMMA] == false })
        ModelRow(EngineId.NANO, engines[EngineId.NANO], file = "Built into Android (AICore)")
        if (EngineId.GGUF in engines) ModelRow(EngineId.GGUF, engines[EngineId.GGUF], file = null, problem = ggufState?.takeUnless { it.startsWith("Ready") })
        val route = lastRouteOverview(decision) { "" }
        Readout("Last route", if (decision == null) route.state else "${route.state} · ${shownTime(decision.atMillis)}", Modifier.padding(top = InstrumentSpacing.sm))
        Row(
            Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
        ) {
            PillButton("Check again", onRefresh, Modifier.weight(1f))
            PillButton("Manage", onManageModels, Modifier.weight(1f), filled = true)
        }
    }
}

/** One engine: light, name and state word in a row; the file (or where it lives) under it in full; a problem line when there is one. */
@Composable
private fun ModelRow(engine: EngineId, ok: Boolean?, file: String?, readyText: String = "Ready", problem: String? = null) {
    val cs = MaterialTheme.colorScheme
    val state = when (ok) { null -> "Checking"; true -> readyText; false -> "Offline" }
    val ink = when (ok) { null -> SignalKind.CAUTION.ink(); true -> SignalKind.LOCAL.ink(); false -> SignalKind.FAULT.ink() }
    Column(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Led(
                signal = if (ok == false) SignalKind.FAULT else null,
                route = if (ok == true) SignalRoute.LOCAL else SignalRoute.IDLE,
                busy = ok == null, size = 8.dp,
            )
            Spacer(Modifier.width(InstrumentSpacing.sm))
            Text(engine.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
            Text(state, style = CodeStyle, color = ink)
        }
        if (file != null) Text(file, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = InstrumentSpacing.lg))
        if (problem != null) Text(problem, style = MaterialTheme.typography.bodySmall, color = SignalKind.FAULT.ink(), modifier = Modifier.padding(start = InstrumentSpacing.lg))
    }
}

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
    debugExtra: @Composable () -> Unit = {},
) {
    // Debug panel (#61): loads, first-token and total times, fallbacks, errors, and how the
    // app's process ended last time. Timings and error text only; no prompt or reply text.
    Column {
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
        debugExtra()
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

/** Last route tile: the first engine the router chose and when; "No reply yet" before any message (same words as the Hub, ST-15). */
internal fun lastRouteOverview(decision: RouteDecision?, timeOf: (Long) -> String): OverviewTile {
    val first = decision?.order?.firstOrNull()
    return if (decision == null || first == null) {
        OverviewTile(StatusSection.ROUTE, "Last route", "No reply yet", "Send a message in Chat", SignalRoute.IDLE, null)
    } else {
        OverviewTile(StatusSection.ROUTE, "Last route", first.title, "At ${timeOf(decision.atMillis)}", routeOf(first), null)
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

/** How often Status re-reads the network state. */
private const val NETWORK_POLL_MS = 3_000L

/** "Ready on GPU" -> "Ready (GPU)"; "Ready on GPU + MTP" -> "Ready (GPU + MTP)"; "Ready on CPU (fallback from GPU)" -> "Ready (CPU)"; otherwise "Ready". */
internal fun litertlmReadyText(gemmaState: String): String {
    if (!gemmaState.startsWith("Ready on ")) return "Ready"
    val backend = gemmaState.removePrefix("Ready on ").substringBefore('(').trim()
    return if (backend.isEmpty()) "Ready" else "Ready ($backend)"
}

/**
 * Status > Debug > Record full requests (#357): the last 5 requests and replies per engine, kept in the
 * app's private files for phone tests; off deletes them.
 */
@Composable
private fun RecordRequestsPanel(graph: dev.lattice.edge.AppGraph) {
    val cs = MaterialTheme.colorScheme
    var on by remember { mutableStateOf(graph.requestRecorder.enabled) }
    Panel(Modifier.padding(top = dev.lattice.edge.ui.theme.InstrumentSpacing.sm)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Record full requests", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = { v -> graph.setRecordRequests(v); on = v })
        }
        Text(
            "Keeps the last 5 requests and replies per engine: system prompt, history, memory and screen blocks, tools, settings and the reply. Stays on this phone in the app's private files, never shared or uploaded. Read with adb: run-as dev.lattice.edge cat files/debug-requests/gemma.jsonl. Turning it off deletes them.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = dev.lattice.edge.ui.theme.InstrumentSpacing.xs),
        )
    }
}

/**
 * Status > Debug (hardening H1-H3): start-up time, and in debug builds what StrictMode caught on the main thread
 * and in leak checks, grouped by the app's own line. Refresh re-reads the counts; Reset starts a new count.
 */
@Composable
private fun StrictModePanel() {
    val cs = MaterialTheme.colorScheme
    var tick by remember { mutableStateOf(0) }
    val sites = remember(tick) { dev.lattice.edge.debug.StrictModeWatch.top() }
    val total = remember(tick) { dev.lattice.edge.debug.StrictModeWatch.total() }
    Panel(Modifier.padding(top = dev.lattice.edge.ui.theme.InstrumentSpacing.sm)) {
        Text("Start-up and main thread", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
        val graphMs = dev.lattice.edge.debug.StrictModeWatch.graphMs
        val startMs = dev.lattice.edge.debug.StrictModeWatch.startMs
        Text(
            if (graphMs != null && startMs != null) "App graph $graphMs ms; process start to app ready $startMs ms." else "Start-up not measured yet.",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
        )
        if (!dev.lattice.edge.debug.StrictModeWatch.installed) {
            Text("StrictMode runs in debug builds only.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        } else {
            Text("$total StrictMode hit(s) since start or reset.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            for (site in sites) {
                Text("${site.count} x ${site.kind}: ${site.where}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(dev.lattice.edge.ui.theme.InstrumentSpacing.sm)) {
                PillButton("Refresh", { tick++ })
                PillButton("Reset", { dev.lattice.edge.debug.StrictModeWatch.reset(); tick++ })
            }
        }
    }
}
