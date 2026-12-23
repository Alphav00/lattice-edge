package dev.lattice.edge.ime.views
import androidx.compose.material3.LocalTextStyle
import dev.lattice.edge.ui.theme.ColdOccultChipShape
import dev.lattice.edge.ui.theme.ColdOccultLabelStyle
import dev.lattice.edge.ui.theme.ColdOccultPalette
import dev.lattice.edge.ui.theme.InstrumentSpacing
import dev.lattice.edge.ui.theme.isColdOccult

import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.minimumInteractiveComponentSize
import dev.lattice.edge.ui.components.horizontalScrollFade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.ime.CustomMacro
import dev.lattice.edge.ime.DrawerMetrics
import dev.lattice.edge.ime.DrawerView
import dev.lattice.edge.ime.ImeState
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.ime.Tone
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ui.theme.HellscapeChipShape
import dev.lattice.edge.ui.theme.isHellscape
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Callbacks from views. Views never touch the platform editor connection directly. */
interface KeyboardActions {
    fun onSwitchIme()
    val showSwitchKey: Boolean
    fun onRefine(a: RefineAction)
    fun drawer(): DrawerActions

    /**
     * Custom macro rows for grid slot routing. Kept apart from [drawer] so the closed pad can compose
     * without building the drawer's actions; the default is an empty flow.
     */
    fun customMacros(): Flow<List<CustomMacroEntity>> = emptyFlow()

    /** crunch-v9 suggestion strip: a reply chip was tapped (goes into the field) / the action pill was tapped. */
    fun onReplyChip(text: String) {}
    fun onReplyAction() {}
    fun onReplyRefresh() {}
}

/**
 * Max drawer height so the host field stays visible (spec 3.0, K13): the height of the whole Macros
 * tab with two-line tiles and the footer row ([DrawerMetrics.MACRO_DRAWER]), less on short screens.
 */
val DRAWER_MAX = DrawerMetrics.MACRO_DRAWER.dp

/** Short `;code` + compact label for each of the 12 row-major built-in macros. */
fun Macro.gridMeta(): Pair<String, String> = when (this) {
    Macro.DECONSTRUCT -> ";dec" to "Deconstruct"
    Macro.AUDIT -> ";aud" to "Audit"
    Macro.EXTRACT -> ";ext" to "Extract"
    Macro.COMPRESS -> ";cmp" to "Compress"
    Macro.TABLE -> ";tbl" to "Table"
    Macro.YAML_SPEC -> ";yml" to "YAML"
    Macro.DIFF_PATCH -> ";dif" to "Diff"
    Macro.RUNBOOK -> ";run" to "Runbook"
    Macro.BUFFER_ONLY -> ";buf" to "Buffer"
    Macro.VERIFY_COVE -> ";cov" to "CoVe"
    Macro.SYNTHESIZE -> ";syn" to "Synthesize"
    Macro.THINK_THEN_LOCK -> ";thk" to "Think/Lock"
}

@Composable
fun KeyboardRoot(state: ImeState, actions: KeyboardActions) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(cs.surfaceContainerLowest).navigationBarsPadding().padding(bottom = 6.dp),
    ) {
        if (!state.sensitive) {
            // Drag pill: drag up / tap opens the drawer; drag down closes it.
            Box(
                Modifier.fillMaxWidth().height(18.dp)
                    .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy < -8) state.drawerOpen = true else if (dy > 8) state.drawerOpen = false } }
                    .clickable { state.drawerOpen = !state.drawerOpen }
                    .semantics { contentDescription = "Drawer handle" },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.width(40.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(cs.outline)) }

            if (state.drawerOpen) {
                val screenHeightDp = LocalConfiguration.current.screenHeightDp
                Box(Modifier.fillMaxWidth().heightIn(max = DrawerMetrics.maxHeightDp(screenHeightDp, undoShown = state.undo != null, messageShown = state.message != null).dp)) { Drawer(state, actions.drawer()) }
            }

            state.message?.let {
                Text(
                    it,
                    color = if (state.messageOk) cs.onSurfaceVariant else cs.error,
                    fontSize = 12.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }

            if (state.undo != null) {
                Row(Modifier.padding(horizontal = 8.dp)) { Pill("Undo", false) { actions.drawer().undo() } }
            }

            if (!state.drawerOpen && (state.stripReady || state.replyChips.isNotEmpty() || state.replyAction != null)) ReplyStripRow(state, actions)
            RefineHud(state, actions)
            if (state.drawerOpen) {
                // The pad's Run and Clear, in a row that is always there while the drawer is open, so nothing
                // moves when the macro count changes. Run sits at the left, where the closed pad's Run (n) is;
                // Clear is at the far right. Run shows on every tab: in landscape the Macros tab's own Run is
                // below the fold of a short drawer, so it can't be the only one there.
                val n = state.macros.size + state.customMacroIds.size
                Row(Modifier.fillMaxWidth().height(DrawerMetrics.ACTION_ROW.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill(if (n > 0) "Run ($n)" else "Run", n > 0, enabled = n > 0) {
                        actions.drawer().runSpec(PromptBuilder.Spec(macros = state.macros), "MACRO", toBuffer = Macro.BUFFER_ONLY in state.macros)
                    }
                    Spacer(Modifier.weight(1f))
                    Pill(if (n > 0) "Clear ($n)" else "Clear", false, enabled = n > 0) {
                        state.macros = emptySet()
                        state.customMacroIds = emptySet()
                    }
                }
            }
            // The Macros tab shows the same twelve macros, Run, Diff and Buffer, so the pad hides while the
            // drawer is open (issue 93). Macro selection lives in ImeState, so it returns unchanged.
            if (!state.drawerOpen) MacroPadGrid(state, actions)
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "🔒 Private field: AI disabled",
                    color = cs.onSurfaceVariant,
                    fontSize = 12.sp,
                    modifier = Modifier.semantics { contentDescription = "Sensitive lock" },
                )
                Pill("🌐 Switch IME", false) { actions.onSwitchIme() }
            }
        }
    }
}

@Composable
private fun RefineHud(state: ImeState, actions: KeyboardActions) {
    val cs = MaterialTheme.colorScheme
    // AUD-011: the strip fades where more chips lie beyond the edge, and the way to letters
    // (switching to another keyboard; this one has no letter keys) comes first, so it is never clipped.
    val scroll = rememberScrollState()
    Row(
        Modifier.fillMaxWidth().horizontalScrollFade(scroll).horizontalScroll(scroll).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Pill(if (actions.showSwitchKey) "🌐 ABC" else "ABC", false) { actions.onSwitchIme() }
        // Every keyboard run stays on the phone: the chip says "Private" when the app's Private setting is on, else "Local".
        val engineLabel = if (state.privateMode) "Private" else "Local"
        Text(
            "🛡",
            modifier = Modifier.padding(end = 2.dp).semantics {
                contentDescription = if (state.privateMode) "Private mode is on: on-device only" else "Local only"
            },
        )
        Pill(engineLabel, true, modifier = Modifier.semantics { stateDescription = "Engine: $engineLabel" }) { }
        Pill("Tighten", false) { actions.onRefine(RefineAction.TIGHTEN) }
        Pill("Polish", false) { actions.onRefine(RefineAction.POLISH) }
        Pill("Deconstruct", false) { actions.onRefine(RefineAction.DECONSTRUCT) }
        val toneLabel = "Tone: ${state.tone.name.lowercase().replaceFirstChar { it.uppercase() }}"
        Pill(toneLabel, state.tone != Tone.NEUTRAL) {
            val entries = state.visibleTones.ifEmpty { Tone.entries }
            state.tone = entries[(entries.indexOf(state.tone) + 1) % entries.size]
            actions.drawer().runSpec(
                PromptBuilder.Spec(
                    tone = state.tone,
                    length = state.length,
                    structuredJson = state.structuredJson,
                ),
                "TONE_LENGTH",
            )
        }
        Pill("JSON", state.structuredJson) {
            state.structuredJson = !state.structuredJson
        }
        Pill("Library", state.drawerOpen && state.view == DrawerView.LIBRARY) { actions.drawer().show(DrawerView.LIBRARY) }
        if (state.streaming) {
            Spacer(Modifier.width(6.dp))
            Text("Refining", color = cs.primary, fontSize = 11.sp)
        }
    }
}

/** Number of keys on the macro pad: one per built-in Macro, in 4 rows of 3. */
const val MACRO_PAD_SLOTS = 12
private const val MACRO_PAD_COLUMNS = 3

/** Slot index (0..11) of the pad key at [row], [col]. */
fun macroPadSlotIndex(row: Int, col: Int): Int = row * MACRO_PAD_COLUMNS + col

/** Custom macros routed to a pad key, keyed by slot. Rows with no slot, or one outside 0..11, are left out. */
fun macroPadSlots(macros: List<CustomMacroEntity>): Map<Int, CustomMacroEntity> =
    macros.mapNotNull { m -> m.gridSlot?.takeIf { it in 0 until MACRO_PAD_SLOTS }?.let { it to m } }.toMap()

@Composable
private fun MacroPadGrid(state: ImeState, actions: KeyboardActions) {
    val customEntities by remember(actions) { actions.customMacros() }.collectAsState(initial = emptyList())
    val slottedByIndex = remember(customEntities) {
        macroPadSlots(customEntities)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Macro.entries.chunked(MACRO_PAD_COLUMNS).forEachIndexed { rowIdx, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEachIndexed { colIdx, m ->
                    val slot = macroPadSlotIndex(rowIdx, colIdx)
                    val routed = slottedByIndex[slot]
                    if (routed != null) {
                        val on = routed.id in state.customMacroIds
                        Pill(
                            label = "S${slot + 1} · ${routed.name}",
                            on = on,
                            modifier = Modifier.weight(1f).height(InstrumentSpacing.minTouchTarget),
                            onClick = {
                                state.customMacroIds = if (on) state.customMacroIds - routed.id else state.customMacroIds + routed.id
                            },
                        )
                    } else {
                        MacroButton(
                            macro = m,
                            active = state.macros,
                            onToggle = { state.macros = PromptBuilder.toggle(state.macros, m) },
                            modifier = Modifier.weight(1f).height(InstrumentSpacing.minTouchTarget),
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                val activeCustom = remember(customEntities, state.customMacroIds) {
                    customEntities.filter { it.id in state.customMacroIds }
                        .sortedWith(compareBy({ it.gridOrder }, { it.id }))
                        .map { CustomMacro(it.id, it.name, it.fragment, it.gridOrder) }
                }
                val spec = PromptBuilder.Spec(macros = state.macros, custom = activeCustom)
                val activeCount = state.macros.size + activeCustom.size
                Pill("Run ($activeCount)", activeCount > 0) {
                    actions.drawer().runSpec(spec, "MACRO", toBuffer = Macro.BUFFER_ONLY in state.macros)
                }
                if (activeCount > 0) {
                    Pill("Clear", false) {
                        state.macros = emptySet()
                        state.customMacroIds = emptySet()
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Pill("Show diff", state.drawerOpen && state.view == DrawerView.DIFF) { actions.drawer().show(DrawerView.DIFF) }
                Pill("Show buffer", state.drawerOpen && state.view == DrawerView.BUFFER) { actions.drawer().show(DrawerView.BUFFER) }
            }
        }
    }
}

/** The fully rounded shape of keyboard pills and drawer buttons. */
private val PillShape = RoundedCornerShape(50)

@Composable
fun Pill(label: String, on: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val shape = when {
        cold -> ColdOccultChipShape
        isHellscape() -> HellscapeChipShape
        else -> PillShape
    }
    // F-05: 48 dp touch target around the 30 dp pill.
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .alpha(if (enabled) 1f else 0.4f)
            .padding(DrawerMetrics.PILL_MARGIN.dp)
            .clip(shape)
            .then(
                if (cold) {
                    Modifier
                        .background(if (on) ColdOccultPalette.wine else ColdOccultPalette.raised, shape)
                        .border(1.dp, if (on) ColdOccultPalette.ember else ColdOccultPalette.outline, shape)
                } else {
                    Modifier
                        .background(if (on) cs.primary else cs.surfaceContainer)
                        .border(1.dp, cs.outlineVariant, shape)
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = DrawerMetrics.PILL_VPAD.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (cold) label.uppercase() else label,
            style = if (cold) ColdOccultLabelStyle else LocalTextStyle.current,
            color = when {
                cold -> if (on) ColdOccultPalette.goldPale else cs.onSurface
                on -> cs.onPrimary
                else -> cs.onSurface
            },
            fontSize = if (cold) 11.sp else 13.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Wide footer button of the drawer: [primary] is the filled one. Equal widths come from the caller's weight. */
@Composable
fun ActionButton(label: String, primary: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val cold = isColdOccult()
    val shape = when {
        cold -> ColdOccultChipShape
        isHellscape() -> MaterialTheme.shapes.small
        else -> PillShape
    }
    Box(
        modifier.heightIn(min = maxOf(DrawerMetrics.BUTTON, 48).dp).clip(shape)
            .then(
                if (cold) {
                    Modifier
                        .background(if (primary) ColdOccultPalette.wine else ColdOccultPalette.raised, shape)
                        .border(1.dp, if (primary) ColdOccultPalette.ember else ColdOccultPalette.outline, shape)
                } else {
                    Modifier
                        .background(if (primary) cs.primary else cs.surfaceContainer)
                        .border(1.dp, cs.outlineVariant, shape)
                },
            )
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (cold) label.uppercase() else label,
            style = if (cold) ColdOccultLabelStyle else LocalTextStyle.current,
            color = when {
                cold -> if (primary) ColdOccultPalette.goldPale else cs.onSurface
                primary -> cs.onPrimary
                else -> cs.onSurface
            },
            fontSize = if (cold) 12.sp else 14.sp,
            lineHeight = if (cold) 16.sp else 20.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun Gap() = Spacer(Modifier.height(InstrumentSpacing.xs))

/** crunch-v9: reply chips from the chat in front, then one action pill. Theme pills, so every theme and dark mode hold. */
@Composable
private fun ReplyStripRow(state: ImeState, actions: KeyboardActions) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 2.dp)
            .semantics { contentDescription = "Reply suggestions" },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val refresh = when { state.stripBusy -> "Thinking…"; state.replyChips.isEmpty() -> "✨ Suggest"; else -> "↻" }
        Pill(refresh, false, enabled = !state.stripBusy) { actions.onReplyRefresh() }
        for (chip in state.replyChips) Pill(chip, false) { actions.onReplyChip(chip) }
        state.replyAction?.let { label -> ActionButton(label, primary = true, onClick = { actions.onReplyAction() }) }
    }
}
