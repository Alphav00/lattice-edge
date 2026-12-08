package dev.lattice.edge.ime.views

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.ime.DrawerView
import dev.lattice.edge.ime.ImeState
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.ui.theme.ChipShape
import dev.lattice.edge.ui.theme.CodeStyle

/** Callbacks from views. Views never touch the platform editor connection directly. */
interface KeyboardActions {
    fun onSwitchIme()
    val showSwitchKey: Boolean
    fun onRefine(a: RefineAction)
    fun drawer(): DrawerActions
}

/** Max drawer height so the host field stays visible (spec 3.0, K13). */
val DRAWER_MAX = 300.dp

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
                Box(Modifier.fillMaxWidth().heightIn(max = DRAWER_MAX)) { Drawer(state, actions.drawer()) }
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

            RefineHud(state, actions)
            MacroPadGrid(state, actions)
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
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (state.cloudUsed) "☁" else "🛡",
            modifier = Modifier.padding(end = 6.dp).semantics { contentDescription = if (state.cloudUsed) "Cloud used" else "Local only" },
        )
        Pill("Tighten", false) { actions.onRefine(RefineAction.TIGHTEN) }
        Pill("Polish", false) { actions.onRefine(RefineAction.POLISH) }
        Pill("Deconstruct", false) { actions.onRefine(RefineAction.DECONSTRUCT) }
        Pill("Library", state.drawerOpen && state.view == DrawerView.LIBRARY) { actions.drawer().show(DrawerView.LIBRARY) }
        if (actions.showSwitchKey) {
            Pill("🌐", false) { actions.onSwitchIme() }
        } else {
            Pill("Switch", false) { actions.onSwitchIme() }
        }
        if (state.streaming) {
            Spacer(Modifier.width(6.dp))
            Text("Refining", color = cs.primary, fontSize = 11.sp)
        }
    }
}

@Composable
private fun MacroPadGrid(state: ImeState, actions: KeyboardActions) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Macro.entries.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { m ->
                    val on = m in state.macros
                    val (code, label) = m.gridMeta()
                    Column(
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(ChipShape)
                            .background(if (on) cs.primary else cs.surfaceContainerHigh)
                            .border(1.dp, if (on) cs.primary else cs.outlineVariant, ChipShape)
                            .clickable { state.macros = PromptBuilder.toggle(state.macros, m) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            code,
                            style = CodeStyle,
                            color = if (on) cs.onPrimary else cs.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        Text(
                            label,
                            color = if (on) cs.onPrimary else cs.onSurface,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                val spec = PromptBuilder.Spec(macros = state.macros)
                Pill("Run (${state.macros.size})", state.macros.isNotEmpty()) {
                    actions.drawer().runSpec(spec, "MACRO", toBuffer = Macro.BUFFER_ONLY in state.macros)
                }
                if (state.macros.isNotEmpty()) {
                    Pill("Clear", false) { state.macros = emptySet() }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Pill("Diff", state.drawerOpen && state.view == DrawerView.DIFF) { actions.drawer().show(DrawerView.DIFF) }
                Pill("Buffer", state.drawerOpen && state.view == DrawerView.BUFFER) { actions.drawer().show(DrawerView.BUFFER) }
            }
        }
    }
}

@Composable
fun Pill(label: String, on: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Text(
        label,
        color = if (on) cs.onPrimary else cs.onSurface,
        fontSize = 13.sp,
        modifier = Modifier.padding(2.dp).clip(RoundedCornerShape(50))
            .background(if (on) cs.primary else cs.surfaceContainer)
            .border(1.dp, cs.outlineVariant, RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
fun Gap() = Spacer(Modifier.height(4.dp))
