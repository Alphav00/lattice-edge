package dev.lattice.edge.ui

import android.Manifest
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.lattice.edge.ui.theme.InstrumentSpacing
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
import dev.lattice.edge.avatar.AvatarMode
import dev.lattice.edge.avatar.CompanionName
import dev.lattice.edge.avatar.CompanionSounds
import dev.lattice.edge.avatar.EdgeDock
import dev.lattice.edge.avatar.RoamTrail
import dev.lattice.edge.data.SecretKey
import dev.lattice.edge.debug.DebugEvent
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.debug.JournalStore
import dev.lattice.edge.defense.StrikeLog
import dev.lattice.edge.defense.StrikeRow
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
import dev.lattice.edge.ui.components.CollapsibleCard
import dev.lattice.edge.ui.components.EngineSigil
import dev.lattice.edge.ui.components.HubTabRow
import dev.lattice.edge.ui.components.HubTabSpec
import dev.lattice.edge.ui.components.Led
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.Readout
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.SignalRoute
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.components.ink
import dev.lattice.edge.ui.components.routeOf
import dev.lattice.edge.ui.components.short
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.ColdOccultSlider
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.isColdOccult
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The companion's settings ("<name> everywhere": overlay, name, look, size, roam, sounds). They live
 * in Settings > Voice (Chi 2026-12-17: "Companion shouldn't be in status, it should be in settings");
 * Status keeps only live state. Moved here unchanged from StatusScreen.kt.
 */

/** Live state and actions of the companion panel; null until settings have loaded. */
@Composable
internal fun rememberCompanionUi(graph: AppGraph): AvatarOverlayUi? {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by AssistantService.running.collectAsStateWithLifecycle()
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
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

    return settings?.let { s ->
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
        }
}

/** Settings > Voice > Companion: the companion panel, or a note while it cannot load. */
@Composable
fun CompanionSection(graph: AppGraph) = CompanionCard(rememberCompanionUi(graph))

/** The companion's card: closed it reads "<name>, on screen" or "off"; open it is the full panel. */
@Composable
fun CompanionCard(ui: AvatarOverlayUi?) {
    CollapsibleCard("Companion", ui?.let { "${it.name}, ${if (it.on) "on screen" else "off"}" } ?: "Not available") {
        if (ui == null) CompanionUnavailable() else AvatarOverlayPanel(ui)
    }
}

/** Shown in place of the panel when there is no companion state (it is not wired in here). */
@Composable
internal fun CompanionUnavailable() {
    Panel {
        Text(COMPANION_EMPTY_TITLE, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Text(
            COMPANION_EMPTY_DETAIL,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = InstrumentSpacing.xs),
        )
    }
}

internal const val COMPANION_EMPTY_TITLE = "Companion not available"
internal const val COMPANION_EMPTY_DETAIL = "The companion's settings are not available right now."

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
internal fun AvatarOverlayPanel(ui: AvatarOverlayUi) {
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
        Row(Modifier.padding(top = InstrumentSpacing.sm), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            if (!ui.granted) PillButton("Grant", ui.onGrant, filled = true)
            PillButton(if (ui.hasAtlas) "Replace sprite" else "Import sprite", ui.onImport)
            if (ui.hasAtlas || ui.hasLayout) PillButton("Use built-in", ui.onReset)
        }
        Row(Modifier.padding(top = InstrumentSpacing.sm), horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            PillButton(if (ui.hasLayout) "Replace layout" else "Import layout", ui.onImportLayout)
        }
        Text(
            ui.note ?: "Sprite: a 1152 x 2304 sheet, eight rows of 192 x 288 frames (idle, talk, wave, tuning, done, error, standby, thinking). Any other grid needs a layout file (.json).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = InstrumentSpacing.sm),
        )
        if (ui.on) {
            GuardRow(
                "Hide during calls · Automatic",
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
            Row(Modifier.padding(top = InstrumentSpacing.sm)) {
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
    Column(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm)) {
        Text("Avatar style", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.padding(top = InstrumentSpacing.xs))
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
    Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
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
        Spacer(Modifier.width(InstrumentSpacing.sm))
        PillButton("Save", save, enabled = changed)
    }
}

/** Bubble size slider, MIN_BUBBLE_DP..MAX_BUBBLE_DP in BUBBLE_STEP_DP steps; saved when the drag ends. */
@Composable
private fun BubbleSizeRow(sizeDp: Int, onSize: (Int) -> Unit) {
    var value by remember(sizeDp) { mutableStateOf(sizeDp.toFloat()) }
    val shown = EdgeDock.bubbleDp(value.roundToInt())
    Column(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm)) {
        // A size word, not an Android unit (MM2-26).
        val third = (EdgeDock.MAX_BUBBLE_DP - EdgeDock.MIN_BUBBLE_DP) / 3
        val word = when {
            shown <= EdgeDock.MIN_BUBBLE_DP + third -> "Small"
            shown >= EdgeDock.MAX_BUBBLE_DP - third -> "Large"
            else -> "Medium"
        }
        Text("Bubble size: $word", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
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
    Row(Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) PillButton(action.first, action.second)
    }
}

