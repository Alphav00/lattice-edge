package dev.lattice.edge.ui
import dev.lattice.edge.ui.components.ControlShape
import dev.lattice.edge.ui.theme.ColdOccultChipShape
import dev.lattice.edge.ui.theme.ColdOccultLabelStyle
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.coldOccultChrome
import dev.lattice.edge.ui.theme.coldOccultScene
import dev.lattice.edge.ui.theme.coldOccultWindowChrome
import dev.lattice.edge.ui.theme.isColdOccult

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import dev.lattice.edge.harness.ui.SelfTestSuiteScreen
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.data.StarterPromptPackSeeder
import dev.lattice.edge.BuildConfig
import dev.lattice.edge.agent.AgentScreen
import dev.lattice.edge.hash.sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.launch
import java.util.UUID
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.decide.DecideScreen
import dev.lattice.edge.ui.memory.MemoryProposal
import dev.lattice.edge.ui.memory.MemoryStoreScreen
import dev.lattice.edge.ui.theme.AeroPalette
import dev.lattice.edge.ui.theme.AeroTileShape
import dev.lattice.edge.ui.theme.HellscapeGlimmer
import dev.lattice.edge.ui.theme.HellscapePalette
import dev.lattice.edge.ui.theme.HellscapeTileShape
import dev.lattice.edge.ui.theme.InfernalTesseractOverlay
import dev.lattice.edge.ui.theme.LocalHexAnchor
import dev.lattice.edge.ui.theme.HexAnchor
import dev.lattice.edge.ui.theme.LocalAeroDrift
import dev.lattice.edge.ui.theme.PrismaticGlimmer
import dev.lattice.edge.ui.theme.isPrism
import dev.lattice.edge.ui.theme.aeroChrome
import dev.lattice.edge.ui.theme.aeroScene
import dev.lattice.edge.ui.theme.aeroWindowChrome
import dev.lattice.edge.ui.theme.hellscapeChrome
import dev.lattice.edge.ui.theme.hellscapeScene
import dev.lattice.edge.ui.theme.hellscapeWindowChrome
import dev.lattice.edge.ui.theme.isAero
import dev.lattice.edge.ui.theme.isHellscape
import dev.lattice.edge.ui.theme.rememberSpin
import androidx.compose.ui.text.style.TextOverflow
import dev.lattice.edge.ui.theme.pressFeedback
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.InstrumentSize

/**
 * Dock order. Hub is home (tab 0, the Y2K scene hub); the rest keep their old relative order.
 * Horus is debug-gated, not stripped (#458 F1): its CockpitScreen code still compiles into the
 * release APK; only its dock tab and route are hidden behind BuildConfig.DEBUG.
 */
internal fun visibleDockTabs(isDebug: Boolean): List<String> =
    if (isDebug) listOf("Hub", "Chat", "Prompts", "Settings", "Status", "Tests")
    else listOf("Hub", "Chat", "Prompts", "Settings", "Status")

internal fun clampDockTab(index: Int, isDebug: Boolean): Int {
    val max = visibleDockTabs(isDebug).lastIndex
    return if (index in 0..max) index else TAB_HUB
}

private val tabs = visibleDockTabs(BuildConfig.DEBUG)
internal const val TAB_HUB = 0
internal const val TAB_CHAT = 1
internal const val TAB_PROMPTS = 2
internal const val TAB_SETTINGS = 3
internal const val TAB_STATUS = 4
internal const val TAB_TESTS = 5

/**
 * Settings > Keyboard's own small stack: the root screen (mockup artboard 1) and its three sub-screens.
 * [Chip] carries the chip's name ("Tighten", "Polish", "Deconstruct").
 */
sealed interface KeyboardRoute {
    data object Root : KeyboardRoute
    data class Chip(val name: String) : KeyboardRoute
    data object Tones : KeyboardRoute
    data object Prompt : KeyboardRoute
}

/** Saves the route as one string, so the open sub-screen survives a rotation. */
private val KeyboardRouteSaver = Saver<KeyboardRoute?, String>(
    save = { route ->
        when (route) {
            null -> ""
            KeyboardRoute.Root -> "root"
            is KeyboardRoute.Chip -> "chip:" + route.name
            KeyboardRoute.Tones -> "tones"
            KeyboardRoute.Prompt -> "prompt"
        }
    },
    restore = { saved ->
        when {
            saved == "root" -> KeyboardRoute.Root
            saved.startsWith("chip:") -> KeyboardRoute.Chip(saved.removePrefix("chip:"))
            saved == "tones" -> KeyboardRoute.Tones
            saved == "prompt" -> KeyboardRoute.Prompt
            else -> null
        }
    },
)

@Composable
fun AppRoot(
    graph: AppGraph,
    incomingSavePromptText: String? = null,
    onConsumeIncomingSavePrompt: () -> Unit = {},
    editPromptId: String? = null,
    editMacroId: String? = null,
    onConsumeEditRequest: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(TAB_HUB) }
    var prefillPrompt by rememberSaveable { mutableStateOf<String?>(null) }
    // Memory Store (issue #124 item 4): full screen over the tabs, opened from Settings or the Hub's Memory node.
    var memoryOpen by rememberSaveable { mutableStateOf(false) }
    // Connections (user-added MCP servers): full screen over the tabs, opened from Settings.
    var connectionsOpen by rememberSaveable { mutableStateOf(false) }
    /** Settings > Keyboard (mockup artboards 1-4): the root screen and its three sub-screens. Null = closed. */
    var keyboardRoute by rememberSaveable(stateSaver = KeyboardRouteSaver) { mutableStateOf<KeyboardRoute?>(null) }
    // Hub UI kit (issue #173): the tabs, the accordion and the expandable section, opened from Settings > System > Developer.
    var kitOpen by rememberSaveable { mutableStateOf(false) }
    // Hex Lab: Hex's colours and motion, the app's edge shape and glow; opened by tapping Hex in the Hub core.
    var hexLabOpen by rememberSaveable { mutableStateOf(false) }
    // Runner: start, answer and stop one run by hand, opened from its Hub node.
    var runnerOpen by rememberSaveable { mutableStateOf(false) }
    // Agent: the three demo chains, opened from its Hub node.
    var agentOpen by rememberSaveable { mutableStateOf(false) }
    // The decision helper's own screen, full screen over the tabs; opened from Settings or a Decide chat.
    var decideOpen by rememberSaveable { mutableStateOf(false) }
    val decisionState by graph.decisions.state.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val appSettings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    // #458 F3: "Later" snoozes the walkthrough in saveable UI state only (never written to
    // SharedPreferences). Saveable state can survive config changes and saved-state restoration;
    // a fresh launch discards it and re-prompts until a local chat model exists.
    var modelSetupSnoozed by rememberSaveable { mutableStateOf(false) }
    var hasLocalModel by remember { mutableStateOf<Boolean?>(null) }
    // Chat-model presence depends only on on-disk files; decision-model installs are not a key.
    LaunchedEffect(appSettings?.litertlmModelPath, appSettings?.ggufModelPath) {
        if (appSettings == null) return@LaunchedEffect
        val litertOk = withContext(Dispatchers.IO) { runCatching { graph.activeLitertlmFile().isFile }.getOrDefault(false) }
        val ggufPath = appSettings?.ggufModelPath.orEmpty()
        val ggufOk = withContext(Dispatchers.IO) { ggufPath.isNotBlank() && File(ggufPath).isFile }
        // #458 F2: chat-model presence is file presence only; decision-model installs do not count.
        hasLocalModel = hasLocalChatModel(litertOk, ggufOk)
    }
    // A Propose memory tap in Chat: Memory opens on the prefilled editor, then this is cleared.
    var proposal by remember { mutableStateOf<MemoryProposal?>(null) }
    val pending by graph.broker.pending.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                StarterPromptPackSeeder.seedIfNeeded(graph.imeDb.dao(), ctx.applicationContext)
            }
        }
    }
    LaunchedEffect(editPromptId, editMacroId) {
        if (editPromptId != null || editMacroId != null) {
            tab = TAB_PROMPTS
            memoryOpen = false
            connectionsOpen = false
        }
    }

    // Opening the Decide screen puts its slider back at 70%; rotation does not (this is not in the screen itself).
    val openDecide = { graph.decisions.openScreen(); decideOpen = true }
    if (decideOpen) {
        // Every way out drops the photo from memory; the draft stays saved.
        val leave = { graph.decisions.closeScreen(); decideOpen = false }
        AppFrame(tab, { tab = it; leave() }, hex = false) {
            DecideScreen(
                service = graph.decisions,
                installed = decisionState.installedMb != null,
                onClose = leave,
                onOpenSettings = { leave(); tab = TAB_SETTINGS },
            )
        }
    } else if (runnerOpen) {
        BackHandler { runnerOpen = false }
        AppFrame(tab, { tab = it; runnerOpen = false }, hex = false) {
            RunnerScreen(graph.gemma, onClose = { runnerOpen = false }, onResetModel = { graph.gemma.release() }, hasLiveModel = graph.gemma.isLoaded || graph.gguf.isLoaded)
        }
    } else if (agentOpen) {
        BackHandler { agentOpen = false }
        AppFrame(tab, { tab = it; agentOpen = false }, hex = false) {
            val agentVm by produceState<dev.lattice.edge.agent.AgentViewModel?>(initialValue = null) {
                value = withContext(Dispatchers.IO) { graph.agentViewModel }
            }
            if (agentVm == null) {
                androidx.compose.material3.CircularProgressIndicator()
            } else {
                AgentScreen(agentVm!!, onBack = { agentOpen = false })
            }
        }
    } else if (hexLabOpen) {
        BackHandler { hexLabOpen = false }
        AppFrame(tab, { tab = it; hexLabOpen = false }, hex = false) {
            HexLabScreen(graph, onClose = { hexLabOpen = false })
        }
    } else if (kitOpen) {
        // AUD-005: AppFrame applies safeDrawingPadding, so the header and Close clear the status bar;
        // Back closes the kit instead of finishing the activity.
        BackHandler { kitOpen = false }
        AppFrame(tab, { tab = it; kitOpen = false }, hex = false) {
            HubShowcaseScreen(onClose = { kitOpen = false })
        }
    } else if (keyboardRoute != null) {
        val route = keyboardRoute
        // Back pops a sub-screen to the Keyboard root first, and the root closes Settings > Keyboard.
        BackHandler { keyboardRoute = if (route is KeyboardRoute.Root) null else KeyboardRoute.Root }
        AppFrame(tab, { tab = it; keyboardRoute = null }, hex = false) {
            when (route) {
                KeyboardRoute.Root -> KeyboardSettingsScreen(
                    graph,
                    onClose = { keyboardRoute = null },
                    onOpenChip = { keyboardRoute = KeyboardRoute.Chip(it) },
                    onOpenTones = { keyboardRoute = KeyboardRoute.Tones },
                    onOpenPrompt = { keyboardRoute = KeyboardRoute.Prompt },
                )
                is KeyboardRoute.Chip -> KeyboardChipScreen(graph, route.name, onClose = { keyboardRoute = KeyboardRoute.Root })
                KeyboardRoute.Tones -> KeyboardTonesScreen(graph, onClose = { keyboardRoute = KeyboardRoute.Root })
                KeyboardRoute.Prompt -> KeyboardPromptScreen(graph, onClose = { keyboardRoute = KeyboardRoute.Root })
                null -> Unit
            }
        }
    } else if (connectionsOpen) {
        BackHandler { connectionsOpen = false }
        AppFrame(tab, { tab = it; connectionsOpen = false }, hex = false) {
            ConnectionsScreen(graph, onClose = { connectionsOpen = false })
        }
    } else if (memoryOpen) {
        // The screen's own BackHandler (an open editor) is composed later, so it still wins first.
        BackHandler { memoryOpen = false }
        AppFrame(tab, { tab = it; memoryOpen = false }, hex = false) {
            MemoryStoreScreen(
                graph.memoryStore,
                onClose = { memoryOpen = false },
                reactions = graph.reactions,
                scratchPad = graph.scratchPad,
                wiki = graph.wiki,
                proposal = proposal,
                onProposalOpened = { proposal = null },
                suggestions = graph.memorySuggestions,
            )
        }
    } else {
        // Back from any other tab goes to the Hub; Back on the Hub leaves the app. A screen's own BackHandler (composed later) still wins first.
        BackHandler(enabled = tab != TAB_HUB) { tab = TAB_HUB }
        val safeTab = clampDockTab(tab, BuildConfig.DEBUG)
        AppFrame(safeTab, { tab = clampDockTab(it, BuildConfig.DEBUG) }) {
            when (safeTab) {
                TAB_HUB -> HubScreen(graph) { target ->
                    when (target) {
                        HubTarget.CHAT -> tab = TAB_CHAT
                        HubTarget.PROMPTS -> tab = TAB_PROMPTS
                        HubTarget.MEMORY -> memoryOpen = true
                        HubTarget.HEX_LAB -> hexLabOpen = true
                        HubTarget.RUNNER -> runnerOpen = true
                        HubTarget.AGENT -> agentOpen = true
                        HubTarget.STATUS -> tab = TAB_STATUS
                        // Keyboard setup lives in Settings (enable the IME, per-app rules).
                        HubTarget.SETTINGS, HubTarget.KEYBOARD -> tab = TAB_SETTINGS
                    }
                }
                TAB_CHAT -> ChatScreen(
                    graph = graph,
                    prefillInput = prefillPrompt,
                    onConsumedPrefill = { prefillPrompt = null },
                    onProposeMemory = { p ->
                        proposal = p
                        memoryOpen = true
                    },
                    onOpenDecide = openDecide,
                )
                TAB_PROMPTS -> PromptLibraryScreen(
                    graph = graph,
                    onUsePrompt = { prompt ->
                        prefillPrompt = prompt.body
                        tab = TAB_CHAT
                    },
                    editPromptId = editPromptId,
                    editMacroId = editMacroId,
                    onConsumeEditRequest = onConsumeEditRequest,
                )
                TAB_SETTINGS -> SettingsScreen(graph, onOpenMemory = { memoryOpen = true }, onOpenDecide = openDecide, onOpenConnections = { connectionsOpen = true }, onOpenKit = { kitOpen = true }, onOpenHexLab = { hexLabOpen = true }, onOpenKeyboard = { keyboardRoute = KeyboardRoute.Root })
                // Release builds are gated, not stripped: CockpitScreen still compiles into the release APK (#458 F1).
                TAB_TESTS -> if (BuildConfig.DEBUG) SelfTestSuiteScreen(hasLiveModel = graph.gemma.isLoaded || graph.gguf.isLoaded) else StatusScreen(graph, onOpenSettings = { tab = TAB_SETTINGS })
                else -> StatusScreen(graph, onOpenSettings = { tab = TAB_SETTINGS })
            }
        }
    }

    // First-run walkthrough: shown until a local chat model exists; no permanent opt-out (#458 F2/F3).
    if (pending == null && hasLocalModel != null &&
        shouldShowModelSetupDialog(
            hasModel = hasLocalModel == true,
            snoozed = modelSetupSnoozed,
            onSettingsTab = tab == TAB_SETTINGS,
        )
    ) {
        ModelSetupDialog(
            onOpenSettings = {
                // Navigation, not dismissal: no persisted flag. The walkthrough returns if the
                // user leaves Settings without installing a model.
                tab = TAB_SETTINGS
            },
            onDismiss = {
                // "Later" snoozes in saveable UI state; a fresh launch re-prompts while no model exists.
                modelSetupSnoozed = true
            },
        )
    }

    // In-app confirmation for any tool with side effects (set_timer, open_url, remember, MCP write tools).
    pending?.let { req ->
        val writeHeading = req.heading
        AlertDialog(
            shape = RectangleShape,
            onDismissRequest = { graph.broker.answer(req.id, false) },
            title = { Text(writeHeading ?: "Allow ${req.tool}?") },
            text = {
                if (writeHeading == null) Text(req.summary)
                else WriteToolConfirmContent(req.targetLabel, req.argumentsText, req.summary)
            },
            confirmButton = {
                androidx.compose.foundation.layout.Row {
                    TextButton(onClick = { dev.lattice.edge.tools.AlwaysAllow.add(req.tool); graph.broker.answer(req.id, true) }) { Text("Allow always") }
                    TextButton(onClick = { graph.broker.answer(req.id, true) }) { Text(if (writeHeading == null) "Allow" else "Run once") }
                }
            },
            dismissButton = { TextButton(onClick = { graph.broker.answer(req.id, false) }) { Text(if (writeHeading == null) "Deny" else "Cancel") } },
        )
    }

    // Incoming PROCESS_TEXT / SEND intent -> save directly to shared ImeDatabase Prompt Library.
    incomingSavePromptText?.let { textToSave ->
        SavePromptDialog(
            initialBody = textToSave,
            onDismiss = onConsumeIncomingSavePrompt,
            onSave = { title, body, tags ->
                val now = System.currentTimeMillis()
                scope.launch(Dispatchers.IO) {
                    graph.imeDb.dao().upsertPrompt(
                        SavedPromptEntity(
                            id = UUID.randomUUID().toString(),
                            title = title,
                            body = body,
                            tags = tags,
                            createdAt = now,
                            updatedAt = now,
                            sourceHash = sha256(body),
                        ),
                    )
                }
                onConsumeIncomingSavePrompt()
                tab = TAB_PROMPTS
            },
        )
    }
}

/**
 * Screen frame: content above the dock. In Aero 2000 the frame paints the scene's radial wash; in Aero 2000
 * and Instrument Dark (the Prism themes) it paints the prismatic glimmer: one along the screen's top edge (inside the status-bar inset, over nothing) and one on
 * the dock's top edge, so neither lies over content. Both share one slow drift.
 */
@Composable
fun AppFrame(
    tab: Int,
    onTab: (Int) -> Unit,
    /** Hex flies only on the Hub (Chi 2026-12-18: not behind other screens); full-screen pages pass false. */
    hex: Boolean = tab == TAB_HUB,
    content: @Composable () -> Unit,
) {
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    val prism = isPrism()
    val drift = rememberSpin(enabled = prism || hellscape, periodMs = 14_000, label = "glimmer")
    // One shimmer clock for the frame: the glimmers drift and every themed panel's edge sheen runs on it.
    // Hex's home: the Hub's core writes it, the Hex tesseract starts each Hub visit there.
    val hexAnchor = remember { HexAnchor() }
    CompositionLocalProvider(LocalAeroDrift provides drift, LocalHexAnchor provides hexAnchor) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(
                Modifier.fillMaxSize().then(
                    when {
                        cold -> Modifier.coldOccultScene()
                        aero -> Modifier.aeroScene()
                        hellscape -> Modifier.hellscapeScene()
                        else -> Modifier
                    },
                ),
            ) {
                // Background layer, every theme, Hub only (Chi 2026-12-18 14:15Z): Hex drifts behind the Hub's content,
                // so it never covers text or controls, and no other screen shows him behind its cards.
                // Chi 2026-12-19 (asked many times): no Hex flying behind the Hub. Only the core's own orb stays.
                if (hex && FLYING_HEX_BEHIND_HUB) InfernalTesseractOverlay()
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Box(Modifier.weight(1f)) { content() }
                    Box {
                        Dock(tab, onTab)
                        when {
                            hellscape -> HellscapeGlimmer(top = false, drift = drift)
                            prism -> PrismaticGlimmer(top = false, drift = drift)
                        }
                    }
                }
                when {
                    hellscape -> HellscapeGlimmer(top = true, drift = drift)
                    prism -> PrismaticGlimmer(top = true, drift = drift)
                }
            }
        }
    }
}

/** Dock bar height: one 48dp touch row and nothing else (was 72dp, then 56-60dp). */
private val DockHeight = InstrumentSpacing.minTouchTarget

/** Air above and below a dock tab's visible box: (48 - 32) / 2, so the box is the label plus 8dp. */
private val DockTabInset = (InstrumentSpacing.minTouchTarget - InstrumentSize.dockTab) / 2

/** Below this tab width (six tabs on a ~360dp phone) Cold Occult's tracked caps drop their tracking. */
private val DockNarrowSlot = InstrumentSpacing.xxl * 2

@Composable
private fun Dock(tab: Int, onTab: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val reduced = rememberReducedMotion()
    val aero = isAero()
    val hellscape = isHellscape()
    val cold = isColdOccult()
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .then(
                when {
                    cold -> Modifier
                        .coldOccultWindowChrome(ColdOccultPalette.panel, ColdOccultPalette.void)
                        .border(1.dp, ColdOccultPalette.hairline, RectangleShape)
                        .padding(horizontal = InstrumentSpacing.sm)
                        .height(DockHeight)
                    aero -> Modifier
                        .aeroWindowChrome(AeroPalette.dockTop, AeroPalette.dockBottom)
                        .border(1.dp, AeroPalette.borderMetal, RectangleShape)
                        .padding(horizontal = InstrumentSpacing.sm)
                        .height(DockHeight)
                    hellscape -> Modifier
                        .hellscapeWindowChrome(HellscapePalette.dockTop, HellscapePalette.dockBottom)
                        .border(1.dp, HellscapePalette.borderMetal, RectangleShape)
                        .padding(horizontal = InstrumentSpacing.sm)
                        .height(DockHeight)
                    else -> Modifier
                        .background(cs.surfaceContainerLow)
                        .border(InstrumentSize.hairline, cs.outlineVariant, RectangleShape)
                        .padding(horizontal = InstrumentSpacing.sm)
                        .height(DockHeight)
                },
            ),
    ) {
        val slot = maxWidth / tabs.size
        // The highlight slides to the chosen tab with the token's spring; it jumps under reduced motion.
        val x by animateDpAsState(slot * tab, if (reduced) snap() else tween(260, easing = DockEasing), label = "dock")
        // One highlight for every theme, in the theme's own control shape; the other tabs are plain labels.
        Box(
            Modifier.offset(x = x).width(slot).fillMaxHeight()
                .padding(horizontal = InstrumentSpacing.xxs, vertical = DockTabInset)
                .then(
                    when {
                        cold -> Modifier.coldOccultChrome(ControlShape, selected = true)
                        aero -> Modifier.aeroChrome(AeroTileShape, selected = true)
                        hellscape -> Modifier.hellscapeChrome(ControlShape, selected = true)
                        else -> Modifier.clip(ControlShape).background(cs.secondaryContainer)
                    },
                ),
        )
        Row(Modifier.fillMaxSize().selectableGroup()) {
            tabs.forEachIndexed { i, label ->
                val on = i == tab
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        // The whole 48dp slot is the touch target; only the 32dp box inside it is drawn.
                        .selectable(on, interaction, null, role = Role.Tab) { onTab(i) }
                        .pressFeedback(interaction)
                        .padding(horizontal = InstrumentSpacing.xxs, vertical = DockTabInset),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (cold) label.uppercase() else label,
                        // Six tabs: labelMedium on one line; a label that does not fit ends in an ellipsis.
                        // Cold Occult mono caps: tracking drops to 0 on narrow phones (slot < 64dp) so "SETTINGS" fits at 360dp.
                        style = if (cold) ColdOccultLabelStyle.copy(letterSpacing = if (slot < DockNarrowSlot) 0.sp else 0.4.sp) else MaterialTheme.typography.labelMedium,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        color = when {
                            cold -> if (on) ColdOccultPalette.goldPale else cs.onSurfaceVariant
                            on -> if (hellscape || aero) cs.onSurface else cs.onSecondaryContainer
                            else -> cs.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Easing of the dock highlight's slide: a fast start that settles gently. */
private val DockEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Off: the tesseract no longer flies behind the Hub (Hex Lab keeps its own preview). */
private const val FLYING_HEX_BEHIND_HUB = false
