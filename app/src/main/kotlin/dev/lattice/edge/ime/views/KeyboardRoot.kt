package dev.lattice.edge.ime.views

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.ime.DrawerView
import dev.lattice.edge.ime.ImeState
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.ui.theme.ChipShape

/** Callbacks from views. Key events go to the service; views never see the editor connection. */
interface KeyboardActions {
    fun onChar(c: String)
    fun onBackspace()
    fun onEnter()
    fun onSwitchIme()
    val showSwitchKey: Boolean
    fun onRefine(a: RefineAction)
    fun drawer(): DrawerActions
}

/** Max drawer height so the host field stays visible (spec 3.0, K13). */
val DRAWER_MAX = 300.dp

@Composable
fun KeyboardRoot(state: ImeState, actions: KeyboardActions) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(cs.surfaceContainerLowest).navigationBarsPadding().padding(bottom = 4.dp),
    ) {
        if (!state.sensitive) {
            // Drag pill: drag up / tap opens the single drawer; drag down closes it.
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
                Text(it, color = cs.error, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
            }
            if (state.undo != null) {
                Row(Modifier.padding(horizontal = 8.dp)) { Pill("Undo", false) { actions.drawer().undo() } }
            }
            PillRow(state, actions)
        } else {
            Row(Modifier.fillMaxWidth().padding(6.dp), horizontalArrangement = Arrangement.Center) {
                Text("🔒 Private field: plain keyboard, no AI", color = cs.onSurfaceVariant, fontSize = 12.sp,
                    modifier = Modifier.semantics { contentDescription = "Sensitive lock" })
            }
        }
        if (!(state.drawerOpen && state.view == DrawerView.LIBRARY)) Qwerty(state, actions)
    }
}

@Composable
private fun PillRow(state: ImeState, actions: KeyboardActions) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (state.cloudUsed) "☁" else "🛡", modifier = Modifier.padding(end = 6.dp).semantics { contentDescription = if (state.cloudUsed) "Cloud used" else "Local only" })
        Pill("Tighten", false) { actions.onRefine(RefineAction.TIGHTEN) }
        Pill("Polish", false) { actions.onRefine(RefineAction.POLISH) }
        Pill("Deconstruct", false) { actions.onRefine(RefineAction.DECONSTRUCT) }
        Pill("Library", state.drawerOpen && state.view == DrawerView.LIBRARY) { actions.drawer().show(DrawerView.LIBRARY) }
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

private val LETTERS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
private val SYMBOLS = listOf("1234567890", "@#\$%&-+()", "*\"':;!?")

@Composable
fun Qwerty(state: ImeState, actions: KeyboardActions, onKey: ((String) -> Unit)? = null, onBack: (() -> Unit)? = null) {
    val rows = if (state.symbols) SYMBOLS else LETTERS
    val type: (String) -> Unit = onKey ?: actions::onChar
    val back: () -> Unit = onBack ?: actions::onBackspace
    Column(Modifier.fillMaxWidth().padding(horizontal = 3.dp)) {
        rows.forEachIndexed { i, row ->
            Row(Modifier.fillMaxWidth()) {
                if (i == 2) Key(if (state.symbols) "" else if (state.shift) "⇧" else "⇪", 1.4f) { state.shift = !state.shift }
                row.forEach { ch ->
                    val s = if (state.shift && !state.symbols) ch.uppercase() else ch.toString()
                    Key(s, 1f) { type(s); if (state.shift) state.shift = false }
                }
                if (i == 2) Key("⌫", 1.4f) { back() }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Key(if (state.symbols) "ABC" else "?123", 1.5f) { state.symbols = !state.symbols }
            if (actions.showSwitchKey && onKey == null) Key("🌐", 1f) { actions.onSwitchIme() }
            Key(",", 1f) { type(",") }
            Key("space", 4f) { type(" ") }
            Key(".", 1f) { type(".") }
            if (onKey == null) Key("⏎", 1.5f) { actions.onEnter() }
        }
    }
}

@Composable
private fun RowScope.Key(label: String, weight: Float, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.weight(weight).padding(2.dp).height(44.dp).clip(ChipShape).background(cs.surfaceContainerHigh)
            .clickable(enabled = label.isNotEmpty(), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = cs.onSurface, fontSize = 17.sp, textAlign = TextAlign.Center) }
}

@Composable
fun Gap() = Spacer(Modifier.height(4.dp))
